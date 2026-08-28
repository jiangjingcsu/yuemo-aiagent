package com.yuemo.ai.chat.domain.port.executor;

import com.yuemo.ai.chat.domain.model.shared.ModelSelector;

/**
 * Hidden Agent 执行端口。
 * <p>
 * hidden agent（compaction / title 等无工具、无 step、无 advisor 的单次 LLM 调用）的统一执行入口。
 * 与 {@code AgentStreamGateway}（主对话流，带 advisor 链 + 工具 + step）并列：
 * <ul>
 * <li>本端口 = hidden agent 单次调用（轻量、无副作用、不进主事件流）</li>
 * <li>{@code AgentStreamGateway} = 主对话流（重，含 advisor 链、工具调用、step 演进、事件持久化）</li>
 * </ul>
 * </p>
 *
 * <p>
 * <b>输入</b>：agent 名（如 {@code BuiltinAgentId.COMPACTION.code()} /
 * {@code BuiltinAgentId.TITLE.code()}）+ 用户文本 + 主模型（可选）。
 * </p>
 *
 * <p>
 * <b>输出</b>：阻塞返回完整文本。
 * </p>
 *
 * <p>
 * <b>null 语义</b>：{@code mainModel == null} 表示用默认模型。
 * </p>
 *
 * <p>
 * Hidden Agent 执行时序：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Caller as 调用方
 *     participant HAE as HiddenAgentExecutor (port)
 *     participant AR as AgentRegistry
 *     participant CCR as ChatClientRegistry
 *     participant LLM as AI Provider
 *
 *     Caller->>HAE: execute(agentName, userPrompt, mainModel)
 *
 *     Note over HAE: 1. 从 AgentRegistry 按 agentName 查 AgentDefinition
 *     HAE->>AR: findByCode(agentName)
 *     alt agent 已注册
 *         AR-->>HAE: AgentDefinition (含 systemPrompt / model)
 *     else agent 未注册
 *         AR-->>HAE: empty
 *         Note over HAE: 快速失败：抛异常（内置 hidden agent 必须存在）
 *     end
 *
 *     Note over HAE: 2. 解析模型（agent.model 优先，回退 mainModel，再回退默认模型）
 *     HAE->>CCR: resolve(agent.model 或 mainModel 或 default)
 *     CCR-->>HAE: ChatClient
 *
 *     Note over HAE: 3. 流式调用 LLM（无工具、无 step、无 advisor）
 *     HAE->>LLM: stream(systemPrompt, userPrompt)
 *     LLM-->>HAE: 流结束
 *
 *     Note over HAE: 4. 阻塞拼接完整文本
 *     HAE-->>Caller: 返回完整文本
 * ```
 * @formatter:on
 *
 * @author yuemo
 */
public interface HiddenAgentExecutor {

	/**
	 * 同步执行 hidden agent 单次 LLM 调用。
	 * <p>
	 * 执行流程：按 {@code agentName} 从 {@code AgentRegistry} 查询
	 * {@code AgentDefinition}（未注册时快速失败抛异常） -> 解析模型（agent.model 优先， 回退
	 * {@code mainModel}，再回退默认模型）-> 流式调用 LLM（无工具、无 step、 无 advisor）-> 阻塞拼接完整文本 -> 返回。
	 * </p>
	 * <p>
	 * 与 {@code AgentExecutor.execute} 的区别：前者不 fork 子 session、不持久化事件、 不挂 advisor
	 * 链、不注册工具，仅做单次 LLM 调用并返回文本， 适用于 compaction / title 等内部派生任务。
	 * </p>
	 * @param agentName hidden agent 名称（用于从 {@code AgentRegistry} 查询
	 * {@code AgentDefinition}， 如 {@code BuiltinAgentId.COMPACTION.code()} /
	 * {@code BuiltinAgentId.TITLE.code()}；内置 hidden agent 必须注册，未注册抛异常）
	 * @param userPrompt 用户输入文本（已由调用方组装好，如压缩场景的 "【已有摘要】...【新增对话内容】..."）
	 * @param mainModel 主聊天当前模型，agent 未配 model 或解析失败时回退到此； {@code null} 表示用默认模型
	 * @return hidden agent 执行的完整文本（阻塞返回）
	 * @throws IllegalStateException {@code agentName} 对应的 agent 未注册时抛出（快速失败，不静默降级）
	 */
	String execute(String agentName, String userPrompt, ModelSelector mainModel);

}
