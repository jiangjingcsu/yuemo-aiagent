package com.yuemo.ai.chat.domain.port.executor;

import java.util.concurrent.CompletableFuture;

import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * Agent 执行端口。
 * <p>
 * 由 application 层实现（{@code YuemoSubagentExecutor}），负责编排子 Agent 的完整执行流程： fork 子 session ->
 * 注入 Agent 系统提示词 -> 经 {@code SessionEventGateway} 调用 LLM（受限工具集） -> 阻塞收集结果 -> 返回文本。
 * infrastructure 层的 {@code InvokeAgentTool} 经此端口反转调用， 不直接依赖
 * {@code ChatClientRegistry}，从而将所有 ChatClient 调用统一到 {@code SessionEventGateway}。
 * </p>
 * <p>
 * 对齐 opencode 的 {@code TaskTool}：子 Agent 走与主聊天相同的 LLM 调用入口， 子 session 独立持久化事件，
 * parentSessionId 指向父会话。
 * </p>
 *
 * <p>
 * <b>构造期循环依赖警示（重构必读）</b>：本端口位于四节点长环上， 由
 * {@code InvokeAgentTool}（infra）→ {@code AgentExecutor}（本端口，domain）→
 * {@code YuemoSubagentExecutor}（application 实现）→ {@code SessionEventGateway}（infra）→
 * {@code YuemoToolRegistryImpl}（infra， 构造时收集所有 Tool Bean，含 InvokeAgentTool）→
 * {@code InvokeAgentTool} 闭合。
 * <ul>
 * <li>当前打断方式：{@code InvokeAgentTool} 构造器对 {@link AgentExecutor} 与
 * {@code ToolRegistry} 都用 {@code @Lazy} 注入代理，延迟到首次 {@code doExecute}
 * 调用时才解析。</li>
 * <li><b>不可重构为</b>：去掉 {@code @Lazy} 改为构造器直接注入； 或让本端口实现
 * 直接依赖 {@code ToolRegistry} 端口； 或让 {@code SessionEventGateway} 不再依赖 ToolRegistry
 * 而由调用方传工具集——任一改动都会重建完整可触发的构造期环， 启动期即抛
 * {@code BeanCurrentlyInCreationException}。</li>
 * <li>如需彻底消除环：先拆解 {@code YuemoToolRegistryImpl} 的"构造期收集所有 Tool
 * Bean"为"运行期按需查询"， 再考虑去掉 {@code @Lazy}。</li>
 * </ul>
 * </p>
 *
 * <p>
 * 子 Agent 执行时序：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Tool as InvokeAgentTool
 *     participant AE as AgentExecutor (port)
 *     participant Repo as SessionRepository
 *     participant GW as SessionEventGateway
 *     participant LLM as AI Provider
 *
 *     Tool->>AE: execute(agent, task, parentSessionId, workspace, mainModel, toolWhitelist)
 *
 *     Note over AE: 1. fork 子 session（parentID=parentSessionId）
 *     AE->>Repo: 创建子 session 元数据
 *
 *     Note over AE: 2. 写入 task 作为唯一 user message
 *     AE->>Repo: append UserMessageSubmitted 事件
 *
 *     Note over AE: 3. 经 SessionEventGateway 调用 LLM（子 agent 工具白名单）
 *     AE->>GW: chatStream(childSessionId, ChatContext)
 *     GW->>LLM: 流式 API 调用（含工具注册）
 *     LLM-->>GW: 流式响应（text/tool_use/tool_result）
 *     GW-->>AE: Flow.Publisher<SessionEvent>
 *
 *     Note over AE: 4. 阻塞订阅事件流收集最终文本
 *     AE->>AE: 收集末个 TextEnded.text
 *
 *     Note over AE: 5. 子 session 事件独立持久化到父目录 subagents/
 *     AE-->>Tool: 返回子 Agent 最终文本
 * ```
 * @formatter:on
 */
public interface AgentExecutor {

	/**
	 * NoOp 占位实现 —— subagent 场景下注入到
	 * {@link com.yuemo.ai.chat.application.stream.OrchestratorStreamCallbacks} 满足构造器非空校验，
	 * 但 subagent 工具白名单已排除 InvokeAgent，{@code onInvokeSubagent} 永远不会触发。
	 * <p>
	 * 设计意图：消除 {@code YuemoSubagentExecutor @Lazy 自身注入}的怪味 —— subagent 场景下不再需要真实
	 * {@link AgentExecutor} bean，传本常量占位即可。若运行期意外触发（白名单失效或 LLM 越权调用）， 抛
	 * {@link IllegalStateException} 快速暴露设计违约，而非静默返回错误数据。
	 * </p>
	 */
	AgentExecutor NO_OP = (agent, task, parentSessionId, parentTurnId, rootTurnId, parentStepId, workspace,
			permissionMode, mainModel, toolWhitelist, subagentDepth, toolMode, parentCancellation) -> {
		throw new IllegalStateException("subagent 场景不应触发 onInvokeSubagent（工具白名单已排除 InvokeAgent），触发即设计违约");
	};

	/**
	 * 同步执行子 Agent。
	 * <p>
	 * 执行流程：fork 子 session（parentID=parentSessionId）-> 写入 task 作为唯一 user message -> 经
	 * SessionEventGateway 流式调用 LLM（子 agent 工具白名单）-> 阻塞订阅事件流收集最终文本 -> 返回。 子 session
	 * 事件独立持久化到父会话目录的 subagents/ 子目录下。
	 * </p>
	 * <p>
	 * 子 session 独立计费，自带完整 SessionUsage 账本。子 session 的 TurnStarted/TurnEnded/TurnFailed 事件
	 * 归属子 session，通过 ParentInfo 自携带父侧关系信息 （parentSessionId/parentTurnId/parentStepId
	 * 等），前端按 data.parentInfo.parentSessionId 路由到父 session projector 的 SubagentPart 容器。
	 * </p>
	 * @param agent 子 Agent 规格（含 systemPrompt/model/permissions）
	 * @param task 任务描述（作为子 session 的唯一 user message）
	 * @param parentSessionId 父会话 ID（子 session 的 parentID 指向它）
	 * @param parentTurnId 父 turn ID（用于前端 subagent 事件路由到父 turn 的 SubagentPart）
	 * @param rootTurnId 根 turn ID（主 session 的 turnId，用于文件快照级联回滚； 主 session 调用时与
	 * parentTurnId 相同，Subagent 嵌套时从父 ToolContext 透传，保证跨层级一致）
	 * @param parentStepId 父 step 的 stepId（用于前端 Subagent* 事件归属到正确父 step， 由 InvokeAgentTool
	 * 从 ToolContext 中的 holder 读取）
	 * @param workspace 工作区聚合根（子 Agent 工具操作的作用域 + 路径安全边界，cwd 通过 workspace.cwd() 派生）
	 * @param permissionMode 父会话当前权限模式（子 session 创建时继承，由调用方从 ToolContext 注入；fast-fail
	 * 契约保证非 null，实现端不再 loadMeta 父 session）
	 * @param mainModel 主聊天当前模型（子 Agent 未配 model 时回退）
	 * @param toolWhitelist 子 Agent 工具白名单（由调用方 InvokeAgentTool 构造， 已排除 Task 防递归； adapter
	 * 会在此基础上按 agent.permissions 二次过滤）
	 * @param subagentDepth 子 Agent 递归深度（主会话调用时为 0，每嵌套一层 +1）
	 * @param toolMode 父会话工具管理模式（子 Agent 创建时继承，保证主/子工具装配口径一致）
	 * @param parentCancellation 父会话取消令牌（子代理流传播取消信号用；可为 null 等价无传播）
	 * @return 子 Agent 执行结果（含最终文本 + childSessionId，供父 session 持久化到 structured 字段）
	 */
	SubagentResult execute(AgentDefinition agent, String task, SessionId parentSessionId, TurnId parentTurnId,
			TurnId rootTurnId, StepId parentStepId, Workspace workspace, PermissionMode permissionMode,
			ModelSelector mainModel, ToolWhitelist toolWhitelist, int subagentDepth, ToolMode toolMode,
			CompletableFuture<Void> parentCancellation);

}
