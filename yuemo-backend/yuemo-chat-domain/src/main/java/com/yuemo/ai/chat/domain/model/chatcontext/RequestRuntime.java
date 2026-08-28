package com.yuemo.ai.chat.domain.model.chatcontext;

import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.registry.ModelRegistry;

/**
 * 请求级运行时元数据值对象。
 * <p>
 * 承载一次 LLM 调用所需的运行时上下文（非消息、非工具部分）： 工作区聚合根、模型选择、Agent 名称与定义。 收纳进 {@link ChatContext}
 * 后，{@code SessionEventGateway.chatStream} 不再需要这些作为独立参数。
 * </p>
 * <p>
 * 工作区聚合根贯穿整个 chat 链路：工具层通过 {@link Workspace#cwd()} 获取工作目录， 通过
 * {@link Workspace#resolveSafe(String)} / {@link Workspace#resolveWithinMainDir(String)}
 * 做路径安全解析， Application 层调用 SessionRepository 时通过 {@link Workspace#cwd()} 派生 Path cwd 传入。
 * </p>
 *
 * @param workspace 工作区聚合根（工具操作的作用域 + 路径安全边界）
 * @param modelSelector 模型选择（provider + model），可为 null 使用默认
 * @param agentName 指定 Agent 名称，可为 null
 * @param agent Agent 定义，可为 null（agentName 非空但解析失败时也为 null）
 * @param subagentDepth 子 Agent 递归深度（主会话为 0，每嵌套一层 +1；InvokeAgentTool 据此防递归）
 */
public record RequestRuntime(Workspace workspace, ModelSelector modelSelector, String agentName, AgentDefinition agent,
		int subagentDepth) {

	public RequestRuntime {
		if (workspace == null) {
			throw new IllegalArgumentException("工作区不能为空");
		}
	}

	/**
	 * 解析本次请求实际使用的模型。
	 * <p>
	 * 领域规则：Agent 显式指定模型（{@link AgentDefinition#hasOwnModel()}）时，按模型名跨 provider 查找；
	 * 找不到或未指定时回退到请求的主模型（{@code modelSelector}）。
	 * </p>
	 * @param registry 模型注册中心端口
	 * @return 解析后的模型选择器
	 */
	public ModelSelector resolveModel(ModelRegistry registry) {
		if (agent != null && agent.hasOwnModel()) {
			return registry.findByModelName(agent.model()).orElse(modelSelector);
		}
		return modelSelector;
	}

}
