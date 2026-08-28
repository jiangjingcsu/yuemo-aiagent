package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;

import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;

/**
 * Advisor 共享常量集中定义：context key + advisor order。
 * <p>
 * 所有 gateway 包下的 advisor（{@link YuemoToolCallingAdvisor}、{@link LlmRetryStreamAdvisor}、
 * {@link SessionEventStreamAdvisor}）共享的 per-request context key 和 chain order 统一在此声明， 避免跨
 * advisor 引用时产生单向依赖。context key 命名沿用历史前缀 {@code yuemo.compaction.*}， 仅做物理位置迁移，不改变 key
 * 字符串值，保证运行时兼容。
 * </p>
 * <p>
 * <b>阶段 5 重构</b>：原 {@code CTX_STEP_LISTENER}（注入 {@code StepLifecycleListener}） 替换为
 * {@link #CTX_STREAM_CALLBACKS}（注入 {@link StreamCallbacks}）。advisor / 工具监听器在 step / tool
 * 边界 通过统一回调契约调 application 层，事件产生权归聚合根（DDD 原则）。
 * </p>
 */
public final class AdvisorConstants {

	private AdvisorConstants() {
	}

	// ============ Advisor Order ============

	/**
	 * YuemoToolCallingAdvisor 的 order，直接使用 spring ai
	 * {@link ToolCallingAdvisor#DEFAULT_ORDER} （=
	 * {@code Ordered.HIGHEST_PRECEDENCE + 300}），作为 advisor chain 的最外层。
	 */
	public static final int COMPACTING_TOOL_CALLING_ADVISOR_ORDER = ToolCallingAdvisor.DEFAULT_ORDER;

	/**
	 * LlmRetryStreamAdvisor 的 order，紧贴 YuemoToolCallingAdvisor 内层（+500）， 确保重试时包住完整的内层
	 * chain（SessionEventStreamAdvisor → ChatModelStreamAdvisor）， 重试重新订阅时
	 * SessionEventStreamAdvisor 会被重新调用（重建 textState/reasoningState），避免 chunk 重复。
	 */
	public static final int LLM_RETRY_STREAM_ADVISOR_ORDER = ToolCallingAdvisor.DEFAULT_ORDER + 500;

	/**
	 * SessionEventStreamAdvisor 的 order，在 LlmRetryStreamAdvisor 内层（+1000）， 落入 tool-call
	 * 循环内部、每轮触发。
	 */
	public static final int SESSION_EVENT_STREAM_ADVISOR_ORDER = ToolCallingAdvisor.DEFAULT_ORDER + 1000;

	// ============ Advisor Context Key ============

	/**
	 * advisor context key / ToolContext key: 统一回调契约
	 * （{@link StreamCallbacks}，per-request）。
	 * <p>
	 * 由 application 层 {@code OrchestratorStreamCallbacks} 实现注入，advisor / 工具监听器在 step /
	 * tool 边界与 chunk 流式增量时通过此端口回调 application 层，由 application 层分发到
	 * {@code MessageStreamHandler}（流式聚合 + TTS 编排）与 {@code Session} 聚合根命令方法。 事件产生权归聚合根
	 * （DDD 原则），infra 层不再直接 new step/tool 事件。
	 * </p>
	 * <p>
	 * ChatContext 不再经 context Map 注入（原 {@code CTX_CHAT_CONTEXT} 已删除）——advisor 通过
	 * {@link StreamCallbacks#currentContextMessages()} 端口回调获取消息列表，由 infra 层
	 * {@code ChatContextMessageConverter} 转为 Spring AI Message，消除 context 魔法传参。
	 * </p>
	 */
	public static final String CTX_STREAM_CALLBACKS = "yuemo.compaction.stream-callbacks";

	/**
	 * advisor context key / ToolContext key:
	 * 会话流取消令牌（{@link CompletableFuture}，per-request）。
	 * <p>
	 * 由 {@code SpringAiAgentStreamGateway} 创建并双注入（advisor context 与 ToolContext，与
	 * {@link #CTX_STREAM_CALLBACKS} 同一注入模式）。dispose 取消时<b>先于</b> completion 异常完成而点亮
	 * （{@code complete(null)}）。工具执行链（ParallelToolCallingManager ->
	 * DomainToolCallbackAdapter -> ToolExecutor）与
	 * advisor（YuemoToolCallingAdvisor）协作式检查此令牌，实现「取消时同步停止工具调用」 （对齐 opencode / claude-code
	 * 的 AbortSignal 传播语义：不 interrupt 线程，杀子进程 + 短路未启动工具）。 未取消时令牌永不完成，{@code isDone()} 恒
	 * false；正常完成的 turn 令牌同样永不完成（随请求整体 GC）。
	 * </p>
	 */
	public static final String CTX_STREAM_CANCELLATION = "yuemo.compaction.stream-cancellation";

	// ============ 辅助方法 ============

	/**
	 * 从 context Map 读取统一回调契约（保证非 null）。
	 * <p>
	 * fast-fail 原则：注入契约由 SpringAiAgentStreamGateway 保证（advisor context 与 ToolContext
	 * 均注入）， 消费端不兜底，未注入时直接 NPE 暴露接线 bug。
	 * </p>
	 */
	public static StreamCallbacks streamCallbacks(Map<String, Object> context) {
		return (StreamCallbacks) context.get(CTX_STREAM_CALLBACKS);
	}

	/**
	 * 从 context Map 读取取消令牌（null 安全：未注入返回「永不完成」令牌，等价未取消）。
	 * <p>
	 * 与 {@link #streamCallbacks(Map)} 的 fast-fail 不同：取消令牌是增量能力，旧调用方（如单测构造的 context
	 * Map）未注入时不应 NPE，降级为永不完成语义保证兼容。
	 * </p>
	 */
	public static CompletableFuture<Void> streamCancellation(Map<String, Object> context) {
		CompletableFuture<Void> token = (CompletableFuture<Void>) context.get(CTX_STREAM_CANCELLATION);
		return token != null ? token : new CompletableFuture<>();
	}

}
