package com.yuemo.ai.chat.domain.port.gateway;

import java.util.concurrent.CompletableFuture;

import com.yuemo.ai.chat.domain.model.chatcontext.RequestRuntime;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.session.Session;

/**
 * 会话事件流网关端口（外部 AI 调用抽象）。
 * <p>
 * 由 infrastructure 层实现，将 LLM 流式响应经 advisor 链转换为 {@link StreamCallbacks} 回调， 由 application
 * 层 {@code OrchestratorStreamCallbacks} 分发到 {@code MessageStreamHandler} （流式聚合 + TTS 编排）与
 * {@link Session} 聚合根命令方法（领域事实产出）。
 * </p>
 *
 * <p>
 * <b>事件产生权归聚合根</b>（DDD 原则）：gateway 内部所有"会改变聚合状态"的事件源--step 边界
 * （StepStarted/Ended/Failed/Retrying）与工具事件（ToolStarted/Success/Failed/Truncated）-- 必须经
 * {@link StreamCallbacks} 回调 domain 层，由 {@link Session} 聚合根命令方法产出事件， 再由 application
 * 层实现批量推送。流式文本 / 推理事件 （TextDelta / ReasoningDelta 及其 Started/Ended） 不改聚合状态，属 LLM 输出的技术投影，
 * 由应用层 MessageStreamHandler 产出。
 * </p>
 *
 * <p>
 * <b>单一端口契约</b>：{@code chatStream} 仅依赖 {@link StreamCallbacks} 一个端口。LLM 上下文消息
 * 列表、运行时元数据（{@link RequestRuntime}：model/workspace/subagentDepth）、
 * 工具白名单（{@link ToolWhitelist}）均不再作为形参透传--由 application 层
 * {@code OrchestratorStreamCallbacks} 经
 * {@code currentContextMessages()}/{@code currentModelSelector()}/
 * {@code currentWorkspace()}/{@code currentSubagentDepth()}/{@code resolveLoadedToolNames()}
 * 端口提供。 gateway 只做 Spring AI 技术适配，不持有任何会话状态。
 * </p>
 *
 * <p>
 * 调用方通过返回的句柄感知完成（{@code completion()}）与中断（{@code cancel()}）。
 * </p>
 *
 * @author yuemo
 */
public interface AgentStreamGateway {

	/**
	 * 基于 {@link StreamCallbacks} 单一端口的流式调用。
	 * <p>
	 * 设计文档 10.2.1 节：{@link StreamCallbacks} 把 advisor 的所有回调（step 边界、工具生命周期、
	 * 文本/推理流式增量、压缩触发）收敛成单一接口，application 层实现分发到 MessageStreamHandler （流式聚合 + TTS 编排）与
	 * {@link Session} 聚合根命令方法。 消息重建（doBeforeStream）、模型解析、workspace/subagentDepth、
	 * 工具名过滤等会话状态均由 callbacks 端口向编排层查询，gateway 不持有任何会话状态。
	 * </p>
	 * @param callbacks 统一回调契约（step/tool 边界 + 流式增量 + 压缩触发 + 会话状态查询）
	 * @return 调用句柄（completion 信号 + cancel 能力）
	 */
	ChatStreamHandle chatStream(StreamCallbacks callbacks);

	/**
	 * 创建会话流式调用句柄（子代理取消传播重载）。
	 * <p>
	 * 默认实现转调无传播版本（主会话入口不受影响）。子代理执行器传入父会话取消令牌， 使子流的取消令牌随父令牌点亮而点亮——父中断后子代理内部工具协作式取消（bash
	 * 杀进程、 工具短路、剥离 tool calls）自动生效（与取消令牌协作式契约同构；补 cancelSubtree 的 注册窗口竞态）。
	 * </p>
	 * @param callbacks 统一回调契约
	 * @param parentCancellation 父会话取消令牌（可为 null，等价无传播）
	 * @return 会话句柄（completion + cancel）
	 */
	default ChatStreamHandle chatStream(StreamCallbacks callbacks, CompletableFuture<Void> parentCancellation) {
		return chatStream(callbacks);
	}

}
