package com.yuemo.ai.chat.domain.port.gateway;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.AgentOrModelSwitchContext;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * 上下文组装器端口 —— per-turn 初始化 ChatContext + agent/model 切换时重载。
 * <p>
 * <b>turn 级容器</b>：ChatContext 为 turn 级聚合对象，每个 turn 由 {@link #initialize} 重建一次（3 个组件
 * 初始化），由 {@link ChatStreamOrchestrator#assembleTurnCache} 在每个 turn 开始时调用；turn 结束时容器被清理、
 * 同步订阅者注销。agent/model 切换时由 {@link #reloadForSwitch} 重新计算非事件流组件
 * （sections/toolWhitelist/runtime）。
 * </p>
 * <p>
 * <b>历史消息加载</b>：本接口不负责加载历史消息。由 {@code ChatContextInitializer} 在 initialize 之后注册
 * EventBus 同步订阅者 + 全量回放事件流历史事件，让 MessageStore 和 SessionProjector 建立初始状态。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant SR as SessionRuntime
 *     participant Asm as ChatContextAssembler
 *     participant Init as ChatContextInitializer
 *
 *     Note over SR: 每个 turn 开始
 *     SR->>Asm: initialize(sessionId, workspace, model, agent, toolWhitelist, depth)
 *     Asm-->>SR: ChatContext（3 个组件已就绪，messages 为空）
 *     SR->>Init: registerSyncSubscribers(ctx, projector)
 *     SR->>Init: replayHistoryEvents(ctx, projector)
 *
 *     Note over SR: agent/model 切换
 *     SR->>Asm: reloadForSwitch(sessionId, workspace, newModel, newAgent, newToolWhitelist)
 *     Asm-->>SR: AgentOrModelSwitchContext(sections, toolWhitelist, runtime)
 *     SR->>SR: chatContext.onAgentOrModelSwitch(sections)
 *     SR->>SR: SR 更新自身 runtime/toolWhitelist
 * ```
 * @formatter:on
 */
public interface ChatContextAssembler {

	/**
	 * 每个 turn 开始时为该 turn 初始化 ChatContext（turn 级重建）。
	 * <p>
	 * 职责：
	 * </p>
	 * <ul>
	 * <li>构建系统提示词分段（按 SystemPromptSectionProvider 顺序收集）</li>
	 * <li>构造 RequestRuntime 元数据</li>
	 * <li>创建 ChatContext 3 个内部组件并组装为聚合根</li>
	 * </ul>
	 * <p>
	 * <b>不负责</b>加载历史消息——messages 由 {@code ChatContextInitializer.replayHistoryEvents} 从
	 * 事件流全量回放填充。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param workspace 工作区聚合根（cwd 通过 workspace.cwd() 派生，贯穿 chat 链路）
	 * @param modelSelector 模型选择，可为 null 使用默认
	 * @param agent Agent 定义，可为 null
	 * @param toolWhitelist 工具白名单
	 * @param subagentDepth 子 Agent 递归深度（主会话为 0，子 Agent 嵌套时 +1）
	 * @param toolMode 工具管理模式（session 创建后不可变）；HIDDEN/SEARCH 时 Assembler 计算
	 * deferredToolNames 并通过 SystemPromptContext 传给 HiddenToolsSectionProvider 产出
	 * HIDDEN_TOOLS 段
	 * @param initialDynamicToolNames 重启后从 session 预装载的已搜索动态工具名名单（保序；SEARCH 模式非空，
	 * 其余模式为空；构建时注入 ToolStore，后续 SearchTools 在此基础上追加）
	 * @return 初始化完成的 ChatContext（messages 为空，待历史事件回放填充）
	 */
	ChatContext initialize(SessionId sessionId, Workspace workspace, ModelSelector modelSelector, AgentDefinition agent,
			ToolWhitelist toolWhitelist, int subagentDepth, ToolMode toolMode, List<String> initialDynamicToolNames);

	/**
	 * agent/model 切换时重新计算非事件流组件。
	 * <p>
	 * 职责：
	 * </p>
	 * <ul>
	 * <li>重新构建系统提示词分段（agent 切换时 sections 变化）</li>
	 * <li>构造新 RequestRuntime（model/agent 切换时 runtime 变化）</li>
	 * <li>返回 {@link AgentOrModelSwitchContext} 供 SessionRuntime 分别更新： 调用
	 * {@link ChatContext#onAgentOrModelSwitch} 传入 sections 更新 promptStore， 由
	 * SessionRuntime 自行更新 runtime/toolWhitelist</li>
	 * </ul>
	 * <p>
	 * <b>不涉及</b> messages——messages 由事件流维护，切换不影响 LLM 视图消息历史。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param workspace 工作区聚合根
	 * @param newModelSelector 新模型选择
	 * @param newAgent 新 Agent 定义
	 * @param newToolWhitelist 新工具白名单
	 * @param toolMode 工具管理模式（session 创建后不可变）
	 * @return 切换上下文（sections/toolWhitelist/runtime）
	 */
	AgentOrModelSwitchContext reloadForSwitch(SessionId sessionId, Workspace workspace, ModelSelector newModelSelector,
			AgentDefinition newAgent, ToolWhitelist newToolWhitelist, ToolMode toolMode);

}
