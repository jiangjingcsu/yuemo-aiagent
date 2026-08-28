package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;

/**
 * Agent 列表响应 DTO。
 *
 * @param agents Agent 信息列表
 */
public record AgentResponse(List<AgentInfo> agents) {

	/**
	 * 从 AgentDefinition 列表转换。
	 * <p>
	 * 当 {@code includeHidden=true} 时，列表中可能包含 hidden Agent，前端按 {@link AgentInfo#hidden()}
	 * 字段打"隐藏"标签。
	 * </p>
	 * @param agents Agent 定义列表
	 * @param allToolNames 所有已注册工具名（用于推导每个 Agent 的 allowedTools）
	 */
	public static AgentResponse from(List<AgentDefinition> agents, List<String> allToolNames) {
		List<AgentInfo> agentInfos = agents.stream().map(a -> {
			String modelName = a.model();
			List<String> allowedTools = allToolNames.stream().filter(name -> !a.isToolDisabled(name)).sorted().toList();
			return new AgentInfo(a.name(), a.uiDisplayName(), a.avatar(), a.description(), null, modelName, a.hidden(),
					allowedTools, a.scope().code());
		}).toList();
		return new AgentResponse(agentInfos);
	}

	/**
	 * 单个 Agent 信息。
	 *
	 * @param name Agent 内部名称（注册 key）
	 * @param displayName UI 显示名称
	 * @param avatar 头像 emoji（可空）
	 * @param description Agent 描述
	 * @param modelProvider 模型提供商（预留，当前为 null）
	 * @param modelName 模型名
	 * @param hidden 是否隐藏
	 * @param tools 该 Agent 允许调用的工具名列表
	 * @param scope 资源来源层级 code
	 */
	public record AgentInfo(String name, String displayName, String avatar, String description, String modelProvider,
			String modelName, boolean hidden, List<String> tools, String scope) {
	}

}
