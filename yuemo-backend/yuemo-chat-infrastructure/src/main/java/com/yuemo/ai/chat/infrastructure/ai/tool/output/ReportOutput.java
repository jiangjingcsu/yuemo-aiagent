package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import com.fasterxml.jackson.annotation.JsonTypeName;
import com.yuemo.ai.chat.domain.enums.ReviewLevel;

/**
 * ReportFindings 工具结构化输出（前端时间线渲染用）。
 * <p>
 * 经 SSE 推送到前端 ToolPart.state.structured 字段。前端按 {@code kind="report_findings"} 判别，展示上报的发现
 * 数量与审查级别。
 * </p>
 *
 * @param count 实际上报的 finding 数量（截断后）
 * @param level 审查努力级别（ReviewLevel 的 code 字符串，可 null）
 */
@JsonTypeName(ToolOutput.REPORT_FINDINGS)
public record ReportOutput(int count, String level) implements ToolOutput {

	/** 便捷构造器，接收 {@link ReviewLevel} 枚举并转为 code 字符串 */
	public ReportOutput(int count, ReviewLevel level) {
		this(count, level != null ? level.code() : null);
	}

}
