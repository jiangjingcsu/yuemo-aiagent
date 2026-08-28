package com.yuemo.ai.chat.domain.model.capability.tool.reportfindings;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.ReviewLevel;
import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * ReportFindings 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link ReportFindingsToolPolicy#decide} 在领域校验通过后返回，{@code ReportFindingsToolExecutor}
 * 通过 {@code switch} 穷尽匹配唯一子类型 {@link FormatFindings}，将已校验、已排序的 findings 列表格式化为 markdown
 * 文本。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：permits 单一子类型 {@link FormatFindings}。ReportFindings 决策路径稳定（校验通过即格式化），
 * sealed 带来的编译期穷尽检查收益大于开闭原则的让步。未来若新增分流（如「拒绝上报」），需修改本接口的 permits 列表。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：{@link FormatFindings} 携带已过滤、已排序的 findings 列表 + level + skippedCount，
 * 执行器无需回溯 {@code ToolCallRequest}，拿到的 Decision 即为完整执行契约。
 * </p>
 */
public sealed interface ReportFindingsDecision extends Decision permits ReportFindingsDecision.FormatFindings {

	/**
	 * 格式化审查发现决策（校验通过的唯一决策类型）。
	 *
	 * @param findings 已过滤非法项、已按 verdict 优先级降序排序的 findings 列表（空列表表示无存活的审查问题）
	 * @param level 审查努力级别（可 null）
	 * @param skippedCount 校验阶段因必填字段缺失被跳过的 finding 数量（用于格式化提示）
	 */
	record FormatFindings(List<ReportFindingsInput.Finding> findings, ReviewLevel level,
			int skippedCount) implements ReportFindingsDecision {

	}

}
