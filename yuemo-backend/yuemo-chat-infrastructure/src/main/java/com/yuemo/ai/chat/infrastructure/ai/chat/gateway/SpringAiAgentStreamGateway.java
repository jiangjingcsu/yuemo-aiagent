package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.gateway.AgentStreamGateway;
import com.yuemo.ai.chat.domain.port.gateway.ChatStreamHandle;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepFailContext;
import com.yuemo.ai.chat.infrastructure.ai.chat.ChatClientRegistry;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import reactor.core.Disposable;

/**
 * 会话事件流网关适配器 —— 阶段 5 新签名实现。
 * <p>
 * 实现 domain 层的 {@link AgentStreamGateway} 端口，覆写
 * {@link #chatStream(StreamCallbacks)} 方法。 将 Spring AI ChatClient
 * 的流式响应经 advisor 链转换为 {@link StreamCallbacks} 回调，由 application 层
 * {@code OrchestratorStreamCallbacks} 分发到 {@code MessageStreamHandler}（流式聚合 + TTS 编排）
 * </p>
 *
 * <p>
 * <b>阶段 5 职责收敛</b>：本类只负责 Spring AI 技术适配：
 * </p>
 * <ul>
 * <li>注入 per-request 状态到 advisor context 与 ToolContext（runtime/toolWhitelist/streamCallbacks，
 * 不含任何 sessionId/turnId/stepId/parentSessionId/rootTurnId 等领域 ID）</li>
 * <li>返回 {@link ChatStreamHandle}（completion 信号 + cancel 能力）</li>
 * </ul>
 * <p>
 * 事件产生权全部回到 application 层：step / tool 边界事件经 {@link StreamCallbacks} 回调，
 * chunk 级流式事件经 {@link StreamCallbacks#onTextDelta} / {@link StreamCallbacks#onReasoningDelta}
 * 回调，压缩由 {@code OrchestratorStreamCallbacks.onStepStart} 自主触发。本类不再直接
 * {@code new} 事件或 {@code publisher.publish}。
 * </p>
 *
 * <p>
 * <b>领域 ID 隔离</b>：本类不注入、不透传任何 sessionId/turnId/stepId/parentSessionId/rootTurnId 到
 * advisor context 或 ToolContext。step 边界由 {@code YuemoToolCallingAdvisor} 裸调
 * {@code callbacks.onStepStart()} 触发，领域 ID 由 application 层从 Session 聚合根自查
 * （{@code session.currentTurnId()}/{@code currentStepId()}/{@code parentInfo()}），
 * advisor 不感知领域概念。对齐 "Spring AI 只管 LLM 产生数据 + 回调通知领域" 的隔离原则。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant App as Application
 *     participant GW as SpringAiAgentStreamGateway
 *     participant SC as StreamCallbacks
 *     participant TCA as YuemoToolCallingAdvisor
 *     participant SEA as SessionEventStreamAdvisor
 *     participant LLM as ChatClient.stream
 *
 *     App->>GW: chatStream(callbacks)
 *     GW->>GW: 创建 CompletableFuture
 *     GW->>LLM: chatClient.prompt().advisors(...).stream().subscribe()
 *     LLM-->>GW: Disposable
 *     GW-->>App: ChatStreamHandle(cf, disposable::dispose)
 *
 *     loop 每一轮 LLM 调用（= 一个 step）
 *         TCA->>SC: onStepStart()（裸调）→ 领域层分配 stepId + 自主触发压缩
 *         TCA->>SEA: adviseStream（每轮1次）
 *         SEA->>LLM: chain.nextStream(request)
 *         loop chunk 流
 *             LLM-->>SEA: ChatClientResponse
 *             SEA->>SC: onTextDelta / onReasoningDelta
 *         end
 *         LLM-->>SEA: complete
 *         SEA->>SC: onTextComplete / onReasoningComplete
 *         TCA->>SC: onStepEnd(ctx) 或 onToolTruncate(ctx)
 *     end
 * ```
 * @formatter:on
 *
 * @author yuemo
 */
@Slf4j
@Component
public final class SpringAiAgentStreamGateway implements AgentStreamGateway {

	private final ChatClientRegistry chatClientRegistry;

	private final ChatContextToolAdapter toolAdapter;

	private final YuemoToolCallingAdvisor compactingAdvisor;

	private final LlmRetryStreamAdvisor llmRetryAdvisor;

	private final SessionEventStreamAdvisor sessionEventAdvisor;

	/** dispose 取消时的 completion 异常消息串 */
	private static final String CANCELLATION_MESSAGE = "LLM stream disposed";

	public SpringAiAgentStreamGateway(ChatClientRegistry chatClientRegistry, ChatContextToolAdapter toolAdapter,
			YuemoToolCallingAdvisor compactingAdvisor, LlmRetryStreamAdvisor llmRetryAdvisor,
			SessionEventStreamAdvisor sessionEventAdvisor) {
		this.chatClientRegistry = chatClientRegistry;
		this.toolAdapter = toolAdapter;
		this.compactingAdvisor = compactingAdvisor;
		this.llmRetryAdvisor = llmRetryAdvisor;
		this.sessionEventAdvisor = sessionEventAdvisor;
	}

	@Override
	public ChatStreamHandle chatStream(StreamCallbacks callbacks) {
		return chatStream(callbacks, null);
	}

	@Override
	public ChatStreamHandle chatStream(StreamCallbacks callbacks, CompletableFuture<Void> parentCancellation) {
		CompletableFuture<Void> completion = new CompletableFuture<>();
		// 取消令牌：dispose 时先于 completion 点亮（complete(null)），工具执行链 + advisor 协作式检查。
		// 未取消时永不完成（isDone 恒 false）；正常完成的 turn 令牌随请求整体 GC（见
		// AdvisorConstants.CTX_STREAM_CANCELLATION javadoc）
		CompletableFuture<Void> cancellation = new CompletableFuture<>();
		// 子代理取消传播：父会话令牌点亮 → 本子流令牌同步点亮。补充 cancelSubtree 的注册窗口竞态
		// （interrupt 扫描与子代理 register 之间的毫秒缝隙）——无论子代理何时注册，状态驱动天然覆盖；
		// 多级嵌套经子代理的 onInvokeSubagent 逐层传递父令牌，自动级联。主会话 parentCancellation 为
		// null，零影响。
		if (parentCancellation != null) {
			parentCancellation.whenComplete((v, err) -> cancellation.complete(null));
		}
		// 启动短路：父会话已取消（isDone）时子代理流不启动（尚未触达 ChatClient），立即异常完成句柄——
		// YuemoSubagentExecutor 的 completion.get() 随即抛出，走 failTurn 路径正常终止。
		if (parentCancellation != null && parentCancellation.isDone()) {
			log.info("[SESSION] 父会话已取消，子代理流不启动");
			cancellation.complete(null);
			completion.completeExceptionally(new CancellationException(CANCELLATION_MESSAGE));
			return new ChatStreamHandle(completion, () -> {
			});
		}

		try {
			ModelSelector resolvedModel = callbacks.currentModelSelector();
			log.debug("[SESSION] 使用模型: {}", resolvedModel);

			Map<String, Object> toolContext = toolAdapter.toToolContext(callbacks);
			// 取消令牌双注入之一：ToolContext（ParallelToolCallingManager /
			// DomainToolCallbackAdapter 读取）
			toolContext.put(AdvisorConstants.CTX_STREAM_CANCELLATION, cancellation);
			// 初始注入「已加载」完整名单（固定在前 + SEARCH 预装载动态保序在后），与 advisor 每轮合并的口径一致；
			// ALL/HIDDEN 下动态恒空，loaded ≡ fixed，行为等价，仅统一读口径为 loadedToolNames。
			ToolCallback[] initialTools = toolAdapter.toTools(callbacks.resolveLoadedToolNames());
			log.info("[SESSION] 初始注入 {} 个工具（固定 + SEARCH 预装载动态）", initialTools.length);
			ChatClient chatClient = chatClientRegistry.getChatClient(resolvedModel);
			Disposable disposable = chatClient.prompt()
				// ALL/HIDDEN 模式这里就是唯一的tools注入口，
				// Search模式会在 doStreamBefore重新注入tools，为了格式统一，统一在入口处注入tools
				// Search模式每次doStreamBefore重新注入tools，为了动态加载tools，动态加载tools的时候首次修改了tools数组的时候
				// 会因为无现在的tools前缀而整体K-V失效，第二次修改tools数组，因为是在tools数组后面追加会和第一次的tools数组
				// 前缀相同而缓存命中，在 fortest/k-v-cachetest 这个里面有详细的测试用例和测试结论文档。
				.tools((Object[]) initialTools)
				.toolContext(toolContext)
				.advisors(a -> {
					a.advisors(compactingAdvisor, llmRetryAdvisor, sessionEventAdvisor);
					a.param(AdvisorConstants.CTX_STREAM_CALLBACKS, callbacks);
					// 取消令牌双注入之二：advisor context（YuemoToolCallingAdvisor 读取）
					a.param(AdvisorConstants.CTX_STREAM_CANCELLATION, cancellation);
				})
				.stream()
				.chatResponse()
				.doOnComplete(() -> completion.complete(null))
				.doOnError(e -> {
					log.error("[SESSION] 聊天流式调用失败: {}", e.getMessage(), e);
					completion.completeExceptionally(e);
				})
				.doOnCancel(() -> {
					// 修复缺口 G1：dispose 后让 completion 异常完成，触发调用方 whenComplete 回调。
					// 否则 busy 永久卡死、turn 收尾回调全跳过（缓存/订阅者/usage 泄漏）。
					log.info("[SESSION] 聊天流式调用被取消（dispose）");
					// 先点亮取消令牌（工具执行链感知：杀子进程/短路未启动工具），再驱动 turn 收尾
					cancellation.complete(null);
					completion.completeExceptionally(new CancellationException(CANCELLATION_MESSAGE));
				})
				.subscribe();

			return new ChatStreamHandle(completion, disposable::dispose);
		}
		catch (Exception e) {
			// 初始化失败（advisor 链尚未启动）：兜底调 callbacks.onStepFail 让 Session 聚合根产出
			// StepFailed 事件并批量推送，同时把 completion 设置为异常完成。
			// 否则调用方的 whenComplete 永远不会触发，busy 永久卡死
			log.error("[SESSION] 流式调用初始化失败: {}", e.getMessage(), e);
			ErrorInfo errorInfo = LlmStreamErrorClassifier.classify(e);
			callbacks.onStepFail(new StepFailContext(errorInfo));
			completion.completeExceptionally(e);
			// cancel 为空操作：dispose 无订阅可取消
			return new ChatStreamHandle(completion, () -> {
			});
		}
	}

}
