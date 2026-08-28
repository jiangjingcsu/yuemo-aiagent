package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

/**
 * 工作流脚本解析产物：meta 字面量 + 可执行的函数体。
 * <p>
 * 对齐 Claude Code 的 {@code ParsedScript}：脚本不是 ESM 模块，而是 {@code new AsyncFunction(...)}
 * 的函数体。解析器只做「定位 meta 字面量、提取、 剥离出函数体」，meta 的 <b>求值</b> 由 infra 层 GraalJS 完成（domain 层零框架依赖，
 * 不解析 JS 字面量）。
 * </p>
 *
 * @param metaLiteral 脚本顶部 {@code export const meta = {...}} 的花括号内字面量文本 （不含
 * {@code export const meta = } 前缀）；脚本无 meta 块时为 null
 * @param body 剥离 meta 语句后的函数体（可包含前导注释/空白）
 */
public record WorkflowScript(String metaLiteral, String body) {

}