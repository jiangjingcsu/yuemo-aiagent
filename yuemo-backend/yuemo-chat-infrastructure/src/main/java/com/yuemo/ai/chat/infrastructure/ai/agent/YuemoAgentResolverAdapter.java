package com.yuemo.ai.chat.infrastructure.ai.agent;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.AgentResolver;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;

import lombok.extern.slf4j.Slf4j;

/**
 * Agent 解析器适配器 —— 组合 {@link Session#resolveAgentName} + {@link AgentRegistry} 实现完整解析链路。
 * <p>
 * <b>职责</b>：把原散落在 {@code ChatStreamOrchestrator} 中的 4 行解析逻辑（command 覆盖 → session 回落 →
 * registry 查找 → 默认回退）收敛为单一领域服务实现，编排器只需 1 行调用。
 * </p>
 * <p>
 * <b>设计要点</b>：
 * </p>
 * <ul>
 * <li>不持有任何状态（无字段缓存），线程安全</li>
 * <li>仅依赖 {@link AgentRegistry} 端口，与 {@link YuemoAgentRegistryAdapter} 解耦</li>
 * <li>解析策略可单测：command 命中 / session 回落命中 / findByName 未命中 / 走 defaultAgent / 返回 null 五条路径</li>
 * </ul>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["resolve(session, commandAgent, workspace)"] --> B["session.resolveAgentName(commandAgent)"]
 *     B --> C{agentName 非空?}
 *     C -->|是| D["agentRegistry.findByName(agentName, workspace)"]
 *     C -->|否| E["agentRegistry.defaultAgent()"]
 *     D --> F["orElse(null)"]
 *     E --> F
 *     F --> G["返回 AgentDefinition 或 null"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class YuemoAgentResolverAdapter implements AgentResolver {

	private final AgentRegistry agentRegistry;

	public YuemoAgentResolverAdapter(AgentRegistry agentRegistry) {
		this.agentRegistry = agentRegistry;
	}

	@Override
	public AgentDefinition resolve(Session session, String commandAgent, Workspace workspace) {
		String agentName = session.resolveAgentName(commandAgent);
		return agentName != null ? agentRegistry.findByName(agentName, workspace).orElse(null)
				: agentRegistry.defaultAgent().orElse(null);
	}

}
