package com.yuemo.ai.chat.domain.port.registry;

import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * Agent 注册中心端口：查询/获取 Agent 定义。
 * <p>
 * 由 infrastructure 层实现，提供三层加载的 Agent 定义（内置 classpath + 用户级 + 项目级）。 优先级：项目级 &gt; 用户级 &gt;
 * 内置。
 * </p>
 * <p>
 * 无参方法（listAgents/findByName）仅返回内置 + 用户级 Agent； 带 Workspace
 * 方法（listAgents(workspace)/findByName(name, workspace)）额外合并该 Workspace 下的项目级 Agent。
 * </p>
 */
public interface AgentRegistry extends Reloadable {

	/** 获取所有已注册 Agent（内置 + 用户级，不含项目级） */
	default List<AgentDefinition> listAgents() {
		return listAgents(null);
	}

	/** 获取所有已注册 Agent（带 Workspace，合并项目级 Agent） */
	List<AgentDefinition> listAgents(Workspace workspace);

	/** 按名称获取 Agent（内置 + 用户级，不含项目级） */
	default Optional<AgentDefinition> findByName(String name) {
		return findByName(name, null);
	}

	/** 按名称获取 Agent（带 Workspace，合并项目级 Agent） */
	Optional<AgentDefinition> findByName(String name, Workspace workspace);

	/**
	 * 解析默认主 Agent（用户未指定 agent 时使用）。
	 * <p>
	 * 优先级（对齐 opencode 的 selectedDefault）：
	 * </p>
	 * <ol>
	 * <li>用户级配置文件配置的 {@code defaultAgent}（且 selectableAsPrimary）</li>
	 * <li>内置 {@code CODER}（对齐 opencode 的 "build"）</li>
	 * <li>第一个 selectableAsPrimary 的 Agent</li>
	 * </ol>
	 * <p>
	 * 仅从全局快照（内置 + 用户级）解析，不合并项目级，对齐 opencode（默认 Agent 是会话级概念，不受 cwd 影响）。
	 * </p>
	 * @return 默认主 Agent；没有任何可选主 Agent 时返回 empty
	 */
	Optional<AgentDefinition> defaultAgent();

}
