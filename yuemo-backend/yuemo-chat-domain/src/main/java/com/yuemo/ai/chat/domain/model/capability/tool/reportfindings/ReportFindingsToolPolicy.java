package com.yuemo.ai.chat.domain.model.capability.tool.reportfindings;

import java.util.Comparator;
import java.util.List;

import com.yuemo.ai.chat.domain.enums.Verdict;
import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * ReportFindings 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 ReportFindings 的领域决策规则：findings 非空校验、数量上限校验、每条 finding 必填字段校验、verdict 排序。
 * 返回 {@link ReportFindingsDecision}（携带已校验、已排序的 findings 列表）或 {@link Reject}（携带拒绝原因）。
 * 真正的 markdown 格式化由 infrastructure 层的 {@code ReportFindingsToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>纯逻辑 Policy</b>：本类不依赖任何 IO 与配置端口，所有校验均为纯领域逻辑。运行时配置（如
 * {@code ToolConfigPort.Report.maxFindings}）由 executor 实时读取做截断，Policy 仅做协议约定的绝对上限校验。
 * </p>
 *
 * <p>
 * <b>不参与 pattern 匹配</b>：按工具名 permission 匹配即可（继承
 * {@link ToolPolicy#extractPermissionInput} 默认实现返回 null）。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"findings != null?"}
 *     B -- 否 --> R1["Reject(findings 不能为 null)"]
 *     B -- 是 --> C{"findings 数量 <= 32?"}
 *     C -- 否 --> R2["Reject(超出上限 32)"]
 *     C -- 是 --> D{"findings 为空?"}
 *     D -- 是 --> F1["FormatFindings(空列表, level, 0)"]
 *     D -- 否 --> E["过滤必填字段缺失的 finding"]
 *     E --> G{"过滤后非空?"}
 *     G -- 否 --> R3["Reject(必填字段均为空)"]
 *     G -- 是 --> H["按 verdict 优先级降序排序"]
 *     H --> F2["FormatFindings(sorted, level, skippedCount)"]
 * ```
 * @formatter:on
 */
public class ReportFindingsToolPolicy implements ToolPolicy<ReportFindingsInput, ReportFindingsDecision> {

	/**
	 * findings 数量绝对上限（对齐 Claude Code ReportFindings 协议约定）。
	 * <p>
	 * ponytail: 协议约定上限，不读 ToolConfigPort（Policy 不依赖配置端口）。运行时若需更小上限， 由 executor 从
	 * {@code ToolConfigPort.Report.maxFindings} 读取后截断。32 为协议层硬限制， 提取为常量避免魔法值，未来协议升级时改此一处。
	 * </p>
	 */
	public static final int MAX_FINDINGS_LIMIT = 32;

	/**
	 * 领域决策：findings 非空校验 + 数量上限校验 + 必填字段校验 + verdict 排序。
	 * <p>
	 * 不做任何 IO 操作（不读取配置、不写文件）。运行时配置（如 maxFindings 截断）由 executor 处理。
	 * </p>
	 * @param tool 工具聚合根（当前 ReportFindings 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link ReportFindingsDecision}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<ReportFindingsInput> req) {
		ReportFindingsInput in = req.input();
		List<ReportFindingsInput.Finding> findings = in.findings();

		// 1. findings 非空检查（null 视为参数错误；empty 允许通过，由 executor 格式化为"已上报 0 条"）
		if (findings == null) {
			return new Reject("错误: findings 不能为 null");
		}

		// 2. 数量上限校验（协议约定的绝对上限，防止 LLM 传入超大列表导致输出爆炸）
		if (findings.size() > MAX_FINDINGS_LIMIT) {
			return new Reject("错误: findings 数量 " + findings.size() + " 超出上限 " + MAX_FINDINGS_LIMIT);
		}

		// 3. 空列表快捷路径：直接构造空 FormatFindings，跳过字段校验与排序
		if (findings.isEmpty()) {
			return new ReportFindingsDecision.FormatFindings(List.of(), in.level(), 0);
		}

		// 4. 必填字段校验：跳过 file/summary/failure_scenario 任一为空白的 finding（与旧实现对齐）
		List<ReportFindingsInput.Finding> validated = findings.stream()
			.filter(f -> f != null && f.file() != null && !f.file().isBlank() && f.summary() != null
					&& !f.summary().isBlank() && f.failure_scenario() != null && !f.failure_scenario().isBlank())
			.toList();
		int skippedCount = findings.size() - validated.size();
		if (validated.isEmpty()) {
			return new Reject("错误: 所有 finding 的必填字段（file/summary/failure_scenario）均为空");
		}

		// 5. 按 verdict 优先级降序排序：CONFIRMED > SUSPICIOUS > REFUTED > 无 verdict
		List<ReportFindingsInput.Finding> sorted = validated.stream()
			.sorted(Comparator.comparingInt(this::verdictPriority).reversed())
			.toList();

		return new ReportFindingsDecision.FormatFindings(sorted, in.level(), skippedCount);
	}

	/**
	 * verdict 优先级：委托 {@link Verdict#priority()}，null 返回 0（排最后）。
	 */
	private int verdictPriority(ReportFindingsInput.Finding f) {
		return f.verdict() == null ? 0 : f.verdict().priority();
	}

}
