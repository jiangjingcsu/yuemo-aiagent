package com.yuemo.ai.chat.domain.model.capability.tool.reportfindings;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.ReviewLevel;
import com.yuemo.ai.chat.domain.enums.Verdict;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * ReportFindings 工具输入参数（对齐 Claude Code ReportFindings 协议）。
 * <p>
 * 接收结构化的代码审查发现列表，由 {@link ReportFindingsToolPolicy} 做字段校验与 verdict 排序后， 交由 infrastructure
 * 层的 {@code ReportFindingsToolExecutor} 格式化为 markdown 文本返回给 LLM。
 * </p>
 *
 * <p>
 * <b>字段说明</b>：
 * <ul>
 * <li>{@code findings}（必填）：已验证的发现列表，最多
 * {@value ReportFindingsToolPolicy#MAX_FINDINGS_LIMIT} 条， 按 verdict 排序（confirmed 优先）</li>
 * <li>{@code level}（可选）：审查努力级别，枚举值
 * {@code critical}/{@code high}/{@code medium}/{@code low}</li>
 * </ul>
 * </p>
 *
 * @param findings 已验证的发现列表（必填，最多 {@value ReportFindingsToolPolicy#MAX_FINDINGS_LIMIT} 条）
 * @param level 审查努力级别（可选：critical/high/medium/low）
 */
public record ReportFindingsInput(List<Finding> findings, ReviewLevel level) implements ToolInput {

	/**
	 * 单条审查发现。
	 *
	 * @param file 文件路径（必填，仓库相对路径）
	 * @param summary 一句话缺陷描述（必填）
	 * @param failure_scenario 具体输入/状态 → 错误输出/崩溃（必填）
	 * @param category kebab-case 分类标签（可选，如 "correctness"，最长 40 字符）
	 * @param line 1-indexed 行号（可选）
	 * @param outcome 修复后复报时设置（可选：fixed/skipped/no_change_needed）
	 * @param verdict 验证可信度（可选：confirmed/suspicious/refuted）
	 */
	public record Finding(String file, String summary, String failure_scenario, String category, Integer line,
			String outcome, Verdict verdict) {

	}

}
