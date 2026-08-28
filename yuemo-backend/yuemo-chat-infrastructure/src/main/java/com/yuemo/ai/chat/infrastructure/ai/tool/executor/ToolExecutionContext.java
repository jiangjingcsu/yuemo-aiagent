package com.yuemo.ai.chat.infrastructure.ai.tool.executor;

import java.util.concurrent.CompletableFuture;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;

/**
 * 工具执行上下文（强类型，携带执行器所需的状态）。
 * <p>
 * 由适配器层 {@code DomainToolCallbackAdapter} 构造，传入 {@link ToolExecutor#execute}。 替代旧
 * {@code Map<String, Object>} ToolContext 的字符串键取值方式，消除类型不安全与硬编码键名。
 * </p>
 *
 * <p>
 * <b>字段说明</b>：
 * </p>
 * <ul>
 * <li>{@code request}：原始工具调用请求（含 input、workspace 等），执行器可从中获取额外信息</li>
 * <li>{@code toolConfigPort}：工具配置端口，执行器实时读取配置（如 maxLines、maxPdfPages），支持运行时 PATCH
 * 热更新</li>
 * <li>{@code callbacks}：统一回调契约--封装 Session 聚合根，执行器经此回调 application 层 （如
 * {@code onInvokeSubagent}），由 application 层从 session 查询所需领域 ID，infra 层不感知领域 ID</li>
 * <li>{@code cancellation}：取消令牌（{@link CompletableFuture}），dispose 时点亮，执行器协作式检查 （bash 经
 * {@code ToolExecutor.onCancel} 统一钩子杀子进程）；永不完成等价未取消</li>
 * </ul>
 *
 * <p>
 * <b>callbacks 的设计取舍</b>：该字段仅 InvokeAgent 工具使用，但放 ToolExecutionContext 而非
 * ToolCallRequest，原因：
 * </p>
 * <ul>
 * <li>语义：它是「执行器运行时所需的动态状态」，属于执行上下文而非 LLM 调用请求</li>
 * <li>分层：{@code callbacks} 由 advisor 实时注入（infrastructure 层动态状态），放入 domain 层的
 * ToolCallRequest 会破坏 domain 层纯净</li>
 * <li>一致性：与 {@code toolConfigPort} 同属 infrastructure 层执行状态</li>
 * </ul>
 *
 * <p>
 * <b>领域 ID 隔离</b>：parentStepId 字段已移除——由 application 层 {@code callbacks.onInvokeSubagent}
 * 实现内聚 Session 聚合根自查（{@code session.currentStepId()}），infra 层不接触领域 ID。
 * </p>
 *
 * <p>
 * <b>structuredResultHolder 已移除</b>：旧版本通过 {@code AtomicReference<Object>} 旁路推送结构化结果给前端，
 * 现已改为 {@link ToolExecutionResult} 主路径返回，{@link ToolExecutor#execute} 一次性返回 「text +
 * structured」双轨数据。本上下文不再持有结构化结果 holder。
 * </p>
 *
 * @param request 原始工具调用请求
 * @param toolConfigPort 工具配置端口
 * @param callbacks 统一回调契约（封装 Session，供 onInvokeSubagent 等回调 application 层）
 * @param cancellation 取消令牌（dispose 时点亮，执行器协作式检查；永不完成等价未取消）
 */
public record ToolExecutionContext(ToolCallRequest<?> request, ToolConfigPort toolConfigPort, StreamCallbacks callbacks,
		CompletableFuture<Void> cancellation) {

	/**
	 * 兼容构造：未提供取消令牌时使用「永不完成」令牌（等价未取消，供既有调用方/测试使用）。
	 */
	public ToolExecutionContext(ToolCallRequest<?> request, ToolConfigPort toolConfigPort, StreamCallbacks callbacks) {
		this(request, toolConfigPort, callbacks, new CompletableFuture<>());
	}

	/**
	 * Compact 构造器：校验必填字段。
	 * @throws IllegalArgumentException request/toolConfigPort/callbacks/cancellation 为
	 * null 时抛出
	 */
	public ToolExecutionContext {
		if (request == null) {
			throw new IllegalArgumentException("request 不能为 null");
		}
		if (toolConfigPort == null) {
			throw new IllegalArgumentException("toolConfigPort 不能为 null");
		}
		if (callbacks == null) {
			throw new IllegalArgumentException("callbacks 不能为 null");
		}
		if (cancellation == null) {
			throw new IllegalArgumentException("cancellation 不能为 null");
		}
	}

}
