package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.util.List;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerInstructions;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;
import com.yuemo.ai.chat.domain.port.registry.McpRegistry;

import org.springframework.stereotype.Component;

/**
 * MCP server instructions 段拼装器（MCP_INSTRUCTIONS）。
 *
 * <p>
 * 全场景产出（主/子 Agent 都可使用 MCP 工具）。从 {@link McpRegistry#instructions()} 拉取所有已连接 server
 * 的 instructions 文本，按当前 Agent 的 permission 过滤后注入 system prompt 的
 * {@code <mcp_instructions>} 块， 引导 LLM 如何使用各 server 的工具与资源。
 * </p>
 *
 * <p>
 * <b>permission 过滤</b>（对齐 spec Task 11 SubTask 11.4）：若当前 Agent 的权限规则把某 server 暴露的
 * <b>所有</b> 工具都禁用了，则不注入该 server 的 instructions（无意义——LLM 无法调用其工具）。 Agent 为
 * null（主会话未指定 Agent）时不做过滤，注入全部 instructions。
 * </p>
 *
 * <p>
 * <b>空 instructions 过滤</b>：server 未提供 instructions（空串）时不注入对应块，避免空块污染提示词。
 * 全部 server 都被过滤后返回 {@link Optional#empty()}，不产出本段。
 * </p>
 *
 * <p>
 * 排在 {@link SectionOrders#MCP_INSTRUCTIONS}（650），紧随 ENVIRONMENT 之后——MCP server
 * 连接状态属运行时动态上下文，放在末尾避免污染前缀稳定段。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["provide(ctx)"] --> B["mcpRegistry.instructions()"]
 *     B --> C["过滤空 instructions"]
 *     C --> D{"ctx.agent() 非空?"}
 *     D -- 是 --> E["过滤全部工具被禁用的 server"]
 *     D -- 否 --> F["跳过 permission 过滤"]
 *     E --> G{"过滤后为空?"}
 *     F --> G
 *     G -- 是 --> H["返回 Optional.empty()"]
 *     G -- 否 --> I["格式化为 mcp_instructions 块"]
 *     I --> J["返回 SystemPromptSection(MCP_INSTRUCTIONS)"]
 * ```
 * @formatter:on
 */
@Component
public class McpInstructionsSectionProvider implements PromptSectionProvider {

	/** 段落 markdown 顶级标题（标题 + 空行 + 引导语；对齐 PromptSectionProvider 格式规范） */
	private static final String HEADER = "# MCP server 指引\n\n已连接的 MCP server 提供以下使用指引，调用其工具前请参考：\n";

	private final McpRegistry mcpRegistry;

	public McpInstructionsSectionProvider(McpRegistry mcpRegistry) {
		this.mcpRegistry = mcpRegistry;
	}

	@Override
	public SectionKey sectionKey() {
		return SystemSectionKey.MCP_INSTRUCTIONS;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		List<McpServerInstructions> all = mcpRegistry.instructions();
		if (all.isEmpty()) {
			return List.of();
		}

		AgentDefinition agent = ctx.agent();
		List<McpServerInstructions> filtered = filterByPermission(all, agent);
		if (filtered.isEmpty()) {
			return List.of();
		}

		String text = HEADER + formatInstructions(filtered);
		return List.of(new PromptSection(SystemSectionKey.MCP_INSTRUCTIONS, text));
	}

	/**
	 * 按 permission 过滤 instructions 列表。
	 * <p>
	 * 过滤规则：
	 * </p>
	 * <ul>
	 * <li>跳过 instructions 为空串的 server（无内容可注入）</li>
	 * <li>agent 非 null 时，跳过所有工具都被禁用的 server（对齐 spec SubTask 11.4）</li>
	 * <li>agent 为 null 时（主会话未指定 Agent），不做 permission 过滤</li>
	 * </ul>
	 * @param all 原始 instructions 列表
	 * @param agent 当前 Agent 定义（可 null）
	 * @return 过滤后的列表
	 */
	private List<McpServerInstructions> filterByPermission(List<McpServerInstructions> all, AgentDefinition agent) {
		return all.stream()
			.filter(i -> i.instructions() != null && !i.instructions().isBlank())
			.filter(i -> agent == null || !isAllToolsDisabled(i, agent))
			.toList();
	}

	/**
	 * 判断 server 暴露的所有工具是否都被 Agent 权限规则禁用。
	 * <p>
	 * 业务规则：toolNames 为空时返回 false（无工具不视为全部禁用，仍注入 instructions 供 LLM 参考 server
	 * 提供的引导文本）；否则检查 {@link AgentDefinition#canInvokeTool(String)} 对所有 toolName 是否都返回
	 * false。
	 * </p>
	 * @param instr server instructions
	 * @param agent 当前 Agent 定义
	 * @return true 表示所有工具都被禁用（应跳过该 server 的 instructions）
	 */
	private boolean isAllToolsDisabled(McpServerInstructions instr, AgentDefinition agent) {
		List<String> toolNames = instr.toolNames();
		if (toolNames.isEmpty()) {
			return false;
		}
		return toolNames.stream().noneMatch(agent::canInvokeTool);
	}

	/**
	 * 把 instructions 列表格式化为 LLM 可读的 {@code <mcp_instructions>} 块文本。
	 * <p>
	 * 每个 server 一个块，格式：
	 * </p>
	 *
	 * <pre>{@code
	 * <mcp_instructions server="serverA">
	 * {instructions 文本}
	 * </mcp_instructions>
	 * }</pre>
	 *
	 * <p>
	 * 块间用空行分隔，整体结尾不带换行（让上层 {@code \n\n} join 自然分隔，对齐格式规范）。
	 * </p>
	 * @param instructions 已过滤的 instructions 列表
	 * @return 拼接后的文本（不含 HEADER）
	 */
	private String formatInstructions(List<McpServerInstructions> instructions) {
		return instructions.stream()
			.map(i -> "\n<mcp_instructions server=\"" + i.serverName() + "\">\n" + i.instructions()
					+ "\n</mcp_instructions>")
			.collect(Collectors.joining("\n"));
	}

}
