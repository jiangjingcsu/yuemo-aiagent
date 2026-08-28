package com.yuemo.ai.chat.domain.model.capability.tool;

import com.yuemo.ai.chat.domain.enums.ResourceScope;

/**
 * 工具描述值对象（用于设置页展示）。
 *
 * <p>
 * 仅暴露工具的元信息（名称 + 描述 + 来源层级），不暴露 Schema 等运行时细节。 设置页通过 {@code GET /api/tools/details}
 * 拿到此列表，展示工具名、描述与来源层级。
 * </p>
 *
 * @param name 工具名（如 "Read"、"Write"、"Bash"、MCP 前缀名 "mcp__server__tool"）
 * @param description 工具描述（从 tools/{toolName}/description.md 加载；MCP 工具来自 server 声明）
 * @param scope 资源来源层级：内置工具 {@link ResourceScope#EMBEDDED}，MCP 工具
 * {@link ResourceScope#GLOBAL}
 */
public record ToolDescription(String name, String description, ResourceScope scope) {
}
