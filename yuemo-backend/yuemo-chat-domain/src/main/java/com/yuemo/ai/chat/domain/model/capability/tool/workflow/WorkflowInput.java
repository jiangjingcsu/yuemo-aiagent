package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * Workflow 工具输入参数（对齐 Claude Code Workflow 协议）。
 * <p>
 * 编排多子 agent 确定性工作流。当前为骨架实现：完整字段校验、脚本持久化、scriptPath/script/name 优先级解析， 脚本执行引擎待实现。由
 * {@link WorkflowToolPolicy} 做参数校验后，交由 infrastructure 层的 {@code WorkflowToolExecutor}
 * 执行脚本持久化与（未来的）脚本执行。
 * </p>
 *
 * <p>
 * <b>字段优先级</b>：{@code scriptPath} &gt; {@code script} &gt; {@code name}（协议约定，非 schema 层）。
 * 三者必传其一。
 * </p>
 *
 * <p>
 * <b>已废弃字段</b>：{@code description} 和 {@code title} 标注为 Ignored（改由脚本内 meta 块定义）， 工具接收但不处理。
 * </p>
 *
 * <p>
 * <b>args 字段类型</b>：domain 层不依赖 Jackson 3.x（databind），无法使用 {@code JsonNode}。 改用
 * {@code Object} 接收任意 JSON 值，Jackson 反序列化为 Map/List/String/Number/Boolean/null。 执行器需要
 * JsonNode 时用 ObjectMapper 重新解析。当前脚本执行引擎待实现，args 仅做透传。
 * </p>
 *
 * @param args 可选输入值，暴露给脚本作为全局变量（任意 JSON 值，非 JSON 编码字符串）
 * @param description 已废弃（Ignored），改由脚本 meta 块定义
 * @param name 预定义工作流名称（built-in 或全局/项目级 workflows 目录）
 * @param resumeFromRunId 恢复先前运行的 ID，格式 {@code wf_[a-z0-9-]{6,}}
 * @param script 自包含工作流脚本，maxLength 524288
 * @param scriptPath 磁盘脚本文件路径，优先级高于 script 和 name
 * @param title 已废弃（Ignored），改由脚本 meta 块定义
 * @param maxConcurrency 并发槽数（1..16，null = 默认 3；非默认并发需先经 AskUserQuestion 确认）
 */
public record WorkflowInput(Object args, String description, String name, String resumeFromRunId, String script,
		String scriptPath, String title, Integer maxConcurrency) implements ToolInput {

}
