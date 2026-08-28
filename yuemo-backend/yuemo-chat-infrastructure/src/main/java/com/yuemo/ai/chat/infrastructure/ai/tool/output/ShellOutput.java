package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * Shell 工具结构化输出（前端 ToolBlock 分区显示用，对齐 opencode Output 结构）。
 * <p>
 * 经 SSE 推送到前端。前端按 {@code kind="shell"} 判别，分区显示 stdout 与 stderr。
 * </p>
 * <p>
 * Bash 与 PowerShell 工具执行器共用本类型，行为对齐（同样的字段语义、同样的前端渲染逻辑）。
 * </p>
 *
 * @param stdout 标准输出（已解码、已截断到 1MB）
 * @param stderr 标准错误（已解码、已截断到 1MB）
 * @param exitCode 退出码（超时未结束时为 null）
 * @param timedOut 是否超时
 * @param stdoutTruncated stdout 是否达到 1MB 上限被截断
 * @param stderrTruncated stderr 是否达到 1MB 上限被截断
 */
@JsonTypeName(ToolOutput.SHELL)
public record ShellOutput(String stdout, String stderr, Integer exitCode, boolean timedOut, boolean stdoutTruncated,
		boolean stderrTruncated) implements ToolOutput {
}
