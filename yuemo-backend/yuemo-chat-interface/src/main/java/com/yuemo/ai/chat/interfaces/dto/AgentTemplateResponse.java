package com.yuemo.ai.chat.interfaces.dto;

/**
 * Agent 定义模板响应 DTO。
 *
 * @param template Agent 定义模板（骨架字符串，含 YAML frontmatter + Markdown body）
 */
public record AgentTemplateResponse(String template) {
}
