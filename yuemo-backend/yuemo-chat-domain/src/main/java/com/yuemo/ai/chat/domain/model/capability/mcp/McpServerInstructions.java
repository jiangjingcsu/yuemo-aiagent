package com.yuemo.ai.chat.domain.model.capability.mcp;

import java.util.List;
import java.util.Objects;

/**
 * MCP server instructions 值对象（领域用，不依赖 Spring AI / MCP SDK 类型）。
 *
 * <p>
 * 由 {@code YuemoMcpClientManager.instructions()} 返回， 供
 * {@code McpInstructionsSectionProvider} 注入 system prompt 的 {@code <mcp_instructions>}
 * 块使用。 与 MCP SDK 的 {@code client.getInstructions()} 解耦—— 后者仅在 infrastructure 层使用。
 * </p>
 *
 * <p>
 * <b>字段语义</b>：
 * </p>
 * <ul>
 * <li>{@code serverName}：归属的 MCP server 名称（与 {@link McpServerConfig#name()} 一致）</li>
 * <li>{@code instructions}：server 在 initialize 响应中返回的 instructions 文本（用于注入 system
 * prompt，引导 LLM 如何使用该 server 的工具与资源）；为空时表示 server 未提供</li>
 * <li>{@code toolNames}：该 server 暴露的<b>带前缀</b>工具名列表（{@code mcp__{server}__{tool}}）， 供
 * SectionProvider 按 permission 过滤：若所有工具均被禁用，则不注入该 server 的 instructions</li>
 * </ul>
 *
 * @param serverName server 名称
 * @param instructions server 提供的 instructions 文本（可空字符串表示未提供）
 * @param toolNames 该 server 暴露的带前缀工具名列表（已通过 {@link McpToolInfo#prefixedName} 生成）
 */
public record McpServerInstructions(String serverName, String instructions, List<String> toolNames) {

	/**
	 * 紧凑构造器：规范化 instructions 与 toolNames 的 null 兜底。
	 * @param serverName server 名称
	 * @param instructions server 提供的 instructions 文本
	 * @param toolNames 工具名列表
	 * @throws NullPointerException serverName 为 null 时抛出
	 */
	public McpServerInstructions {
		Objects.requireNonNull(serverName, "serverName 不能为空");
		if (instructions == null) {
			instructions = "";
		}
		if (toolNames == null) {
			toolNames = List.of();
		}
	}

}
