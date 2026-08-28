package com.yuemo.ai.chat.domain.model.chatcontext;

import java.util.Set;

import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * 系统提示词段落拼装上下文值对象。
 * <p>
 * 携带拼装一段系统提示词所需的全部运行时信息，由 {@code YuemoChatContextAssemblerImpl} 在组装上下文时构造， 传递给每个
 * {@code SystemPromptSectionProvider} 实现类供其取数与拼装。
 * </p>
 * <p>
 * 暴露 workspace、agent、subagentDepth、toolMode、deferredToolNames 五个字段：拼装类需要 cwd 时通过
 * {@link #workspace()#cwd()} 派生， 需要原始数据（rules/agents/skills/identity）时通过注入的
 * Registry/Provider 端口按 cwd 查询， 需要判断主/子 Agent 场景时通过 {@link #isSubagentScenario()} 判定（基于
 * subagentDepth，而非 agent 是否为 null—— 主 Agent 场景下 agent 也可能非 null，如默认 coder Agent），
 * 需要隐藏工具段时通过 {@link #toolMode()} 与 {@link #deferredToolNames()} 取数。
 * </p>
 *
 * @param workspace 工作区聚合根（含 cwd 安全边界）
 * @param agent 当前 Agent 定义；主 Agent 场景为 null（由 AgentPromptSectionProvider 回退到默认 coder）
 * @param subagentDepth 子 Agent 递归深度（主会话为 0，子 Agent 嵌套时 +1）
 * @param toolMode 工具管理模式（session 创建后不可变）；HIDDEN/SEARCH 时部分工具不进 tools 数组， 需经元工具发现
 * @param deferredToolNames 隐藏工具名集合（HIDDEN/SEARCH 生效且非核心/alwaysLoad 的工具， 供隐藏工具段 渲染纯工具名列表告知
 * LLM 可发现目标）； 由 Assembler 预计算后传入，HiddenToolsSectionProvider 据此渲染段文本； ALL 模式时为空集
 */
public record SystemPromptContext(Workspace workspace, AgentDefinition agent, int subagentDepth, ToolMode toolMode,
		Set<String> deferredToolNames) {

	/**
	 * 主会话的子 Agent 递归深度常量。
	 * <p>
	 * 领域规则：主会话 depth=0，子 Agent 嵌套时 +1。{@link #isSubagentScenario()} 据此判定场景。 集中定义消除魔法值 0
	 * 散落在编排器/{@code YuemoChatContextAssemblerImpl} 等多处的问题。
	 * </p>
	 */
	public static final int MAIN_SESSION_DEPTH = 0;

	/**
	 * 兼容构造器（toolMode=ALL，deferredToolNames=空集）。
	 * <p>
	 * 供不需要隐藏工具状态的调用方使用（如测试、reloadForSwitch 的部分场景）。
	 * </p>
	 */
	public SystemPromptContext(Workspace workspace, AgentDefinition agent, int subagentDepth) {
		this(workspace, agent, subagentDepth, ToolMode.ALL, Set.of());
	}

	public SystemPromptContext {
		deferredToolNames = deferredToolNames == null ? Set.of() : Set.copyOf(deferredToolNames);
	}

	/**
	 * 是否为子 Agent 场景。
	 * <p>
	 * 基于 subagentDepth 判定：主会话 depth=0 为主 Agent 场景，depth&gt;0 为子 Agent 场景。 子 Agent 场景下
	 * {@code AgentsSectionProvider} 依据本方法返回空列表跳过 AGENTS 段，防递归。
	 * </p>
	 * <p>
	 * 不再用 agent 是否为 null 判定——主 Agent 场景下 agent 也可能非 null（如 ChatStreamOrchestrator 通过
	 * defaultAgent() 拿到 coder），若用 null 判定会导致主 Agent 被误判为 subagent、AGENTS 段被错误跳过。
	 * </p>
	 * @return true 表示子 Agent 场景
	 */
	public boolean isSubagentScenario() {
		return subagentDepth > MAIN_SESSION_DEPTH;
	}

}
