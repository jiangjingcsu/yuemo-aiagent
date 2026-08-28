package com.yuemo.ai.chat.domain.model.capability.tool.exitplanmode;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * ExitPlanMode 工具输入参数。
 * <p>
 * 对齐 Claude Code ExitPlanMode 协议：plan 模式完成规划后调用本工具申请退出 plan 模式， 同时传入完整的计划内容由执行器写入 plans
 * 目录。{@code plan} 为必填字段（完整的 markdown 计划文本）， {@code planFile} 为可选字段（指定计划文件名，不指定则自动生成）。
 * </p>
 *
 * @param plan 计划内容（完整的 markdown 计划文本，必填）
 * @param planFile 可选，计划文件名（如 {@code 20260715-add-login.md}）。 传入时只取文件名部分组合到
 * projectPlansDir 下，防路径遍历；为空时自动生成文件名。
 */
public record ExitPlanModeInput(String plan, String planFile) implements ToolInput {

}
