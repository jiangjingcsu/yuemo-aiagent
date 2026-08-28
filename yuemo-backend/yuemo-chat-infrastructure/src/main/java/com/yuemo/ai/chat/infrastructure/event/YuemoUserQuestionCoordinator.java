package com.yuemo.ai.chat.infrastructure.event;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.session.event.AskTimedOut;
import com.yuemo.ai.chat.domain.model.session.event.UserQuestionAsked;
import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.question.UserQuestionAskPort;

import lombok.extern.slf4j.Slf4j;

/**
 * 用户问题询问协调器（基础设施层）：AskUserQuestion 的阻塞-回复机制实现。
 *
 * <p>
 * 实现 {@link UserQuestionAskPort}，供 infra 的 AskUserQuestionTool 调用。 通过
 * {@link EventBus#publish} 推送 {@link UserQuestionAsked} live 事件到 SSE 流， 阻塞当前线程等待用户通过
 * REST API 回复答案。
 * </p>
 *
 * <p>
 * <b>分层决策</b>：本类放在 infrastructure 层而非 application 层， 因为 6.0 application 层 pom 不引入
 * spring-boot-autoconfigure（无法用 @ConfigurationProperties 注入超时配置）也不引入 Jackson； 而
 * YuemoUserQuestionCoordinator 本质是技术编排（ConcurrentHashMap + CompletableFuture + SSE 推送），不是业务用例。
 * 超时参数通过 {@link BusinessConfigPort} 运行时读取生效快照，PATCH 后立即生效。
 * </p>
 *
 * <p>
 * <b>questionsJson 原样转发</b>：不解析 questions JSON，直接以字符串形式包装到 UserQuestionAsked 事件转发给前端。
 * 前端按 AskUserQuestion inputschema.json 自己解析渲染。优点：domain/application 层零 Jackson 依赖，Coordinator
 * 无需 ObjectMapper。
 * </p>
 *
 * <p>
 * <b>workspaceId 仅写元信息</b>：UserQuestionAsked 是 live-only 事件（durable=false），不持久化到 jsonl，
 * 不需要 workspaceId 定位持久化文件。EventBus.publish 统一委托 publishBatch， live 事件不分配 version
 * 也不持久化，仅推送给前端 SSE。
 * </p>
 *
 * <p>
 * <b>公共逻辑抽取</b>：askId 生成与 future 阻塞等待/异常处理走 {@link AskAwaiter} 静态工具方法，
 * 与 {@link YuemoPermissionAskCoordinator} 共用。
 * </p>
 *
 * <p>
 * <b>单入口 publish</b>（设计文档 4.4 节）：所有场景统一走 {@link EventPublisher#publish}，
 * UserQuestionAsked 是 live-only 事件（durable=false），publish 自动不落盘、不分配 version。
 * {@code childSessionId=null} 表示 main agent 场景，事件推送目标=当前 session；
 * {@code childSessionId!=null} 表示 subagent 场景，参数 sessionId=父 session id，事件透传到父 SSE。
 * 与 {@link YuemoPermissionAskCoordinator} 逻辑一致。
 * </p>
 *
 * <p>
 * <b>阻塞线程说明</b>：ask 方法阻塞的是工具执行线程，阻塞期间 SSE 流正常推送。 前端通过 SSE 收到
 * session.next.user_question.asked 事件后展示多问题选择对话框， 用户回复后调用
 * {@code POST /api/session/{id}/questions/{askId}/resolve} 端点。
 * </p>
 *
 * <p>
 * 阻塞-回复时序图：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Tool as AskUserQuestionTool
 *     participant UQC as YuemoUserQuestionCoordinator
 *     participant EP as EventPublisher
 *     participant FE as 前端
 *     Tool->>UQC: ask(sessionId, childSessionId, workspace, ...)
 *     UQC->>UQC: 生成 askId + 创建 future
 *     UQC->>EP: publish(snapshot, sessionId)
 *     EP->>FE: SSE push session.next.user_question.asked
 *     FE->>FE: 展示多问题选择对话框
 *     FE->>UQC: POST /api/session/{id}/questions/{askId}/resolve
 *     UQC->>UQC: future.complete(answers)
 *     UQC-->>Tool: 返回 answers Map
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class YuemoUserQuestionCoordinator implements UserQuestionAskPort {

	private static final String LOG_PREFIX = "[USER-QUESTION]";

	private final EventPublisher eventPublisher;

	private final BusinessConfigPort businessConfigPort;

	/** 待回复问题暂存（askId → future） */
	private final ConcurrentHashMap<AskId, CompletableFuture<Map<String, String>>> pendingQuestions = new ConcurrentHashMap<>();

	/**
	 * 构造用户问题询问协调器
	 * @param eventPublisher 事件发布器（推送 SSE，由 application 层 EventBus 实现）
	 * @param businessConfigPort 业务配置端口（运行时读取 ask 超时秒数，PATCH 后立即生效）
	 */
	public YuemoUserQuestionCoordinator(EventPublisher eventPublisher, BusinessConfigPort businessConfigPort) {
		this.eventPublisher = eventPublisher;
		this.businessConfigPort = businessConfigPort;
	}

	@Override
	public Map<String, String> ask(SessionId sessionId, SessionId childSessionId, Workspace workspace, TurnId turnId,
			StepId stepId, String questionsJson) throws TimeoutException, InterruptedException {
		AskId askId = AskAwaiter.newAskId();

		CompletableFuture<Map<String, String>> future = new CompletableFuture<>();
		pendingQuestions.put(askId, future);

		try {
			// 发布 UserQuestionAsked live 事件到 SSE 流
			UserQuestionAsked event = new UserQuestionAsked(sessionId, childSessionId, turnId, stepId, askId,
					questionsJson, Instant.now());
			// 单入口 publish（设计文档 4.4 节）：UserQuestionAsked 是 live-only 事件（durable=false），
			// publish 自动不落盘、不分配 version。subagent 场景 sessionId=父 sid，事件透传到父 SSE；
			// main agent 场景 sessionId=当前 sid，推当前 session SSE。
			eventPublisher.publish(event, sessionId);
			log.info("{} 发起询问: askId={} session={} childSession={}", LOG_PREFIX, askId, sessionId, childSessionId);

			// ponytail: 每次询问实时读取生效超时秒数（yml 默认 + json 覆盖），PATCH 后立即可见
			long timeoutSeconds = businessConfigPort.current().chat().ask().timeoutSeconds();
			Map<String, String> answers;
			try {
				answers = AskAwaiter.awaitReply(askId, future, timeoutSeconds, LOG_PREFIX);
			}
			catch (TimeoutException timeoutEx) {
				// 超时需通知前端关闭弹框：发布 AskTimedOut live 事件（前端按 askId 关闭对应弹框），
				// 再重新抛出，让工具走失败路径（与前端弹框关闭解耦）。
				log.warn("{} 询问超时，通知前端关闭弹框: askId={} timeout={}s", LOG_PREFIX, askId, timeoutSeconds);
				AskTimedOut timedOut = new AskTimedOut(sessionId, askId, Instant.now());
				eventPublisher.publish(timedOut, sessionId);
				throw timeoutEx;
			}
			log.info("{} 回复详情: askId={} answers={} 条", LOG_PREFIX, askId, answers.size());
			return answers;
		}
		finally {
			// 确保无论 publish 抛异常还是 awaitReply 超时/中断，entry 都被移除，避免 map 泄漏
			pendingQuestions.remove(askId);
		}
	}

	@Override
	public boolean resolve(AskId askId, Map<String, String> answers) {
		CompletableFuture<Map<String, String>> pending = pendingQuestions.get(askId);
		if (pending == null) {
			log.warn("{} 回复失败：askId 不存在或已超时: {}", LOG_PREFIX, askId);
			return false;
		}
		pending.complete(answers);
		log.info("{} 回复完成: askId={} answers={} 条", LOG_PREFIX, askId, answers.size());
		return true;
	}

}
