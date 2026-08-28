package com.yuemo.ai.chat.domain.port.question;

import java.util.Map;
import java.util.concurrent.TimeoutException;

import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * 用户问题询问端口（用例端口 / driving port）。
 *
 * <p>
 * AskUserQuestion 工具的阻塞-回复机制。infrastructure 的 AskUserQuestionTool 通过本端口发起提问；
 * 应用编排层（{@code YuemoUserQuestionCoordinator}）实现本端口，发布 {@link com.yuemo.ai.chat.domain.model.event.UserQuestionAsked}
 * 事件并通过 SSE 推送给前端，阻塞当前工具执行线程等待用户回复。
 * </p>
 *
 * <p>
 * 端口定义在 domain，由 application 层（或 infrastructure 层）实现，infra 的工具调用，避免反向依赖。
 * </p>
 *
 * <p>
 * 与未来 PermissionAskPort 的区别：权限询问返回 PermissionEffect（allow/deny）， 用户问题询问返回
 * Map&lt;String, String&gt;（question 文本 → 用户选择的 label）。
 * </p>
 *
 * <p>
 * 阻塞-回复时序图：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant LLM as 大模型
 *     participant AUT as AskUserQuestionTool
 *     participant UQC as YuemoUserQuestionCoordinator
 *     participant EP as EventPublisher
 *     participant FE as 前端
 *     LLM->>AUT: call(questions)
 *     AUT->>UQC: ask(sessionId, childSessionId, workspace, ...)
 *     UQC->>UQC: 生成 askId + 创建 future
 *     UQC->>EP: publish(UserQuestionAsked, sessionId)
 *     EP->>FE: SSE push session.next.user_question.asked
 *     FE->>FE: 展示多问题选择对话框
 *     FE->>UQC: POST /api/session/{id}/questions/{askId}/resolve
 *     UQC-->>AUT: 返回 answers Map
 *     AUT-->>LLM: 格式化答案文本
 * ```
 * @formatter:on
 */
public interface UserQuestionAskPort {

	/**
	 * 发起用户问题询问并阻塞等待用户回复。
	 * <p>
	 * 方法会阻塞当前线程直到用户回复或超时。阻塞期间 SSE 流正常推送（事件由 EventBus 推送给前端）。
	 * </p>
	 * <p>
	 * 分流：{@code childSessionId=null} 表示 main agent 场景，事件推送目标=当前 session；
	 * {@code childSessionId!=null} 表示 subagent 场景，事件推送目标=父 session（参数 sessionId）。 两种场景均走
	 * {@link com.yuemo.ai.chat.domain.port.event.EventPublisher#publish} 单入口，
	 * UserQuestionAsked 是 live-only 事件（durable=false），publish 自动不落盘。
	 * </p>
	 * @param sessionId 事件推送目标 session id（main agent=当前 session；subagent=父 session）
	 * @param childSessionId 子 session id（main agent 传 null；subagent 传子 session id）
	 * @param workspace 工作区聚合根（workspace.id() 写入 LocationRef 元信息；live 事件不落盘）
	 * @param turnId 所属 turn 的唯一标识（写入 UserQuestionAsked 事件，供前端归属到 turn）
	 * @param stepId 所属 step 的标识（写入 UserQuestionAsked 事件，供前端归属到 step）
	 * @param questionsJson 问题列表 JSON（AskUserQuestion 工具的 questions 参数原样传递，由前端解析渲染）
	 * @return 用户答案 Map（key=问题文本，value=用户选择的 label；多选时 value 为逗号分隔的 label 列表）
	 * @throws TimeoutException 等待用户回复超时
	 * @throws InterruptedException 线程被中断（如会话中断）
	 */
	Map<String, String> ask(SessionId sessionId, SessionId childSessionId, Workspace workspace, TurnId turnId,
			StepId stepId, String questionsJson) throws TimeoutException, InterruptedException;

	/**
	 * 回复用户问题询问。
	 * @param askId 询问 id
	 * @param answers 用户答案 Map（key=问题文本，value=选择的 label）
	 * @return true=回复成功，false=askId 不存在或已超时
	 */
	boolean resolve(AskId askId, Map<String, String> answers);

}
