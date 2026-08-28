package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.util.List;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;

import org.springframework.stereotype.Component;

/**
 * Agent 列表段拼装器（AGENTS）。
 * <p>
 * 仅主 Agent 场景产出：子 Agent 场景通过 {@code ctx.isSubagentScenario()} 直接返回空列表跳过本段，防递归 （子 Agent
 * 无需再被列出为可用 Agent）。通过 {@link AgentRegistry} 按 cwd 列出 selectableAsSubagent 的 Agent， 渲染为
 * markdown 列表注入提示词。
 * </p>
 * <p>
 * 每个 Agent 仅列出名字与描述（{@code - name: 描述}），不附带工具清单——工具能力信息已由工具自身的 schema（含 description）在下发给
 * LLM 时提供，重复内联会膨胀提示词收益有限。描述让主 Agent 在委派时能判断 各子 Agent 的用途边界。
 * </p>
 * <p>
 * 属 USER 通道（{@link UserSectionKey#AGENTS}）且 order 最小（{@link SectionOrders#AGENTS}）：Agent
 * 列表运行中可 reload 增删（多变内容），并入用户消息而非系统提示词，避免 Agent 变更导致 system 前缀重建；置于 user 消息最前，稳定前缀紧跟
 * system 消息，冷启动与持续命中友好。
 * </p>
 */
@Component
public class AgentsSectionProvider implements PromptSectionProvider {

	/** 段落 markdown 顶级标题（标题 + 空行 + 引导语；对齐 PromptSectionProvider 格式规范） */
	private static final String AGENT_LIST_HEADER = "# 可用 Agent\n\n你可以通过 Agent 工具调用以下 Agent 来委派任务：\n";

	/** 段尾指引（自带前导换行，与列表项自然分隔）：委派后主 Agent 无需重复执行；多 Agent 独立任务并发委派 */
	private static final String AGENT_LIST_TAIL = "\n任务委派给子 Agent 后，等待其返回结果即可，无需自身再重复执行该任务。\n"
			+ "当你启动多个代理执行独立任务时，请在单条消息中发送多个工具调用，以便它们并发运行。\n"
			+ "子 Agent 结果回传后，先消化其发现再决定下一步（续做同一子 Agent / 新开 / 亲自处理），不要原样转发。";

	private final AgentRegistry agentRegistry;

	public AgentsSectionProvider(AgentRegistry agentRegistry) {
		this.agentRegistry = agentRegistry;
	}

	@Override
	public SectionKey sectionKey() {
		return UserSectionKey.AGENTS;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		// 子 Agent 场景防递归：本段仅主 Agent 场景产出，子 Agent 不需再被列出为可用 Agent
		if (ctx.isSubagentScenario()) {
			return List.of();
		}
		List<AgentDefinition> agents = agentRegistry.listAgents(ctx.workspace())
			.stream()
			.filter(AgentDefinition::selectableAsSubagent)
			.toList();
		if (agents.isEmpty()) {
			return List.of();
		}
		String list = agents.stream().map(this::renderAgent).collect(Collectors.joining("\n"));
		// 列表 + 段尾指引（TAIL 自带前导换行），结尾不带 \n，让上层 \n\n join 自然分隔
		return List.of(new PromptSection(UserSectionKey.AGENTS, AGENT_LIST_HEADER + list + AGENT_LIST_TAIL));
	}

	/**
	 * 渲染单个 Agent 条目：{@code - name: 描述}。
	 * @param agent Agent 定义
	 * @return 单行 markdown 条目
	 */
	private String renderAgent(AgentDefinition agent) {
		return "- " + agent.name() + ": " + agent.description();
	}

}