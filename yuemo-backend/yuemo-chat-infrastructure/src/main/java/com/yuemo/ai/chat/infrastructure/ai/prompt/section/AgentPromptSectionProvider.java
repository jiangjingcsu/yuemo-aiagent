package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;

import org.springframework.stereotype.Component;

/**
 * Agent 专属提示词段拼装器（AGENT_PROMPT）。
 * <p>
 * 全场景产出（profile 默认含 AGENT_PROMPT）。主 Agent 场景下 agent 可能为 null，此时回退到
 * {@link AgentRegistry#defaultAgent()} 取默认 coder Agent 的 systemPrompt；子 Agent 场景下直接取
 * ctx.agent().systemPrompt()。Agent 自身的 systemPrompt 已包含 身份声明与详细行为规范，因此不再需要独立的 IDENTITY 段。
 * </p>
 * <p>
 * 排在最前（{@link SectionOrders#AGENT_PROMPT}）参与 prefix caching——同一 Agent 跨调用稳定，命中自动前缀缓存。
 * </p>
 */
@Component
public class AgentPromptSectionProvider implements PromptSectionProvider {

	private final AgentRegistry agentRegistry;

	public AgentPromptSectionProvider(AgentRegistry agentRegistry) {
		this.agentRegistry = agentRegistry;
	}

	@Override
	public SectionKey sectionKey() {
		return SystemSectionKey.AGENT_PROMPT;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		// 主 Agent 场景 agent 可能为 null，回退到默认 coder Agent
		// 这是 AGENT_PROMPT 段的固有行为（不属于 agent 差异化），保留在 Provider 内部
		AgentDefinition agent = ctx.agent();
		if (agent == null) {
			agent = agentRegistry.defaultAgent().orElse(null);
		}
		if (agent == null) {
			return List.of();
		}
		// agent body 自身是完整 markdown，不额外加标题
		return List.of(new PromptSection(SystemSectionKey.AGENT_PROMPT, agent.systemPrompt()));
	}

}
