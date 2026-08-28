package com.yuemo.ai.chat.infrastructure.ai.tool.executor.reportfindings;

import java.util.List;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.reportfindings.ReportFindingsDecision;
import com.yuemo.ai.chat.domain.model.capability.tool.reportfindings.ReportFindingsInput;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ReportOutput;

import lombok.extern.slf4j.Slf4j;

/**
 * ReportFindings 工具执行器（infrastructure 层，负责格式化输出）。
 * <p>
 * 消费 {@link ReportFindingsDecision}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.reportfindings.ReportFindingsToolPolicy}
 * 决策产生），通过 {@code switch} 穷尽匹配唯一决策类型 {@link ReportFindingsDecision.FormatFindings}，
 * 将已校验、已排序的 findings 列表格式化为 markdown 文本返回给 LLM。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做格式化与运行时配置读取（{@code ToolConfigPort.Report.maxFindings} 截断），
 * 不含任何领域决策逻辑（findings 非空、数量上限、必填字段校验、verdict 排序已在 domain 层完成）。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(FormatFindings, ctx)"] --> B{"findings 为空?"}
 *     B -- 是 --> C["返回'已上报 0 条发现'+level 提示"]
 *     B -- 否 --> D["从 ToolConfigPort 读取 maxFindings"]
 *     D --> E{"findings 数量 > maxFindings?"}
 *     E -- 是 --> F["截断到 maxFindings 条"]
 *     E -- 否 --> G["保留全部 findings"]
 *     F --> H["格式化为 markdown（含截断/跳过提示）"]
 *     G --> H
 *     H --> I["返回 ToolExecutionResult(text, ReportOutput)"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class ReportFindingsToolExecutor implements ToolExecutor<ReportFindingsDecision> {

	@Override
	public ToolType supportType() {
		return ToolType.REPORT_FINDINGS;
	}

	/**
	 * 执行审查发现格式化决策（纯格式化操作，无 IO）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link ReportFindingsDecision} 的唯一 sealed 子类型，编译期保证覆盖所有情况。
	 * Decision 自携带已校验、已排序的 findings 列表 + level + skippedCount，执行器无需回溯
	 * {@code ToolCallRequest}。
	 * </p>
	 * @param decision 领域决策（携带 findings/level/skippedCount）
	 * @param ctx 执行上下文（携带配置端口）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(ReportFindingsDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case ReportFindingsDecision.FormatFindings f -> formatFindings(f, ctx);
		};
	}

	/**
	 * 格式化审查发现为 markdown 文本。
	 * <p>
	 * findings 为空时返回"已上报 0 条"提示；非空时按运行时配置 maxFindings 截断， 格式化为带序号、verdict
	 * 标记、文件/分类/失败场景/处理结果等字段的 markdown 列表。
	 * </p>
	 * @param d 格式化决策（携带已校验、已排序的 findings 列表）
	 * @param ctx 执行上下文（读取运行时 maxFindings 配置）
	 * @return 执行结果（text 为 markdown 格式的审查发现列表，structured 为 ReportOutput）
	 */
	private ToolExecutionResult formatFindings(ReportFindingsDecision.FormatFindings d, ToolExecutionContext ctx) {
		List<ReportFindingsInput.Finding> findings = d.findings();
		String levelHint = d.level() != null ? "（level=" + d.level().code() + "）" : "";

		// 空列表快捷路径：与旧实现对齐，返回"已上报 0 条发现"
		if (findings.isEmpty()) {
			log.info("[REPORT-FINDINGS] 上报空发现列表{}", levelHint);
			return ToolExecutionResult.success(new ReportOutput(0, d.level()),
					List.of(new ToolTextContent("已上报 0 条发现（无存活的审查问题）。" + levelHint)));
		}

		// 运行时配置截断：从 ToolConfigPort 读取实际生效上限（可能小于 Policy 的绝对上限 32）
		int maxFindings = ctx.toolConfigPort().report().maxFindings();
		List<ReportFindingsInput.Finding> effective = findings;
		boolean truncated = false;
		if (findings.size() > maxFindings) {
			log.warn("[REPORT-FINDINGS] findings 数量 {} 超出运行时上限 {}，截断", findings.size(), maxFindings);
			effective = findings.subList(0, maxFindings);
			truncated = true;
		}

		StringBuilder sb = new StringBuilder();
		sb.append("已上报 ").append(effective.size()).append(" 条发现");
		if (d.level() != null) {
			sb.append("（level=").append(d.level().code()).append("）");
		}
		// 截断提示：告知 LLM 实际传入数量与截断后数量
		if (truncated) {
			sb.append("（实际传入 ").append(findings.size()).append(" 条，已截断为 ").append(maxFindings).append(" 条）");
		}
		// 跳过提示：告知 LLM 因必填字段缺失被跳过的数量
		if (d.skippedCount() > 0) {
			sb.append("（跳过 ").append(d.skippedCount()).append(" 条必填字段缺失的 finding）");
		}
		sb.append("：\n\n");

		for (int i = 0; i < effective.size(); i++) {
			ReportFindingsInput.Finding f = effective.get(i);
			sb.append("## ").append(i + 1).append(". ");
			if (f.verdict() != null) {
				sb.append("[").append(f.verdict().code()).append("] ");
			}
			sb.append(f.summary()).append("\n\n");
			sb.append("- **文件**：").append(f.file());
			if (f.line() != null) {
				sb.append(":").append(f.line());
			}
			sb.append("\n");
			if (f.category() != null) {
				sb.append("- **分类**：").append(f.category()).append("\n");
			}
			sb.append("- **失败场景**：").append(f.failure_scenario()).append("\n");
			if (f.outcome() != null) {
				sb.append("- **处理结果**：").append(f.outcome()).append("\n");
			}
			sb.append("\n");
		}

		log.info("[REPORT-FINDINGS] 上报 {} 条发现（level={}）", effective.size(),
				d.level() != null ? d.level().code() : null);
		return ToolExecutionResult.success(new ReportOutput(effective.size(), d.level()),
				List.of(new ToolTextContent(sb.toString().trim())));
	}

}
