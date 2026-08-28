package com.yuemo.ai.chat.domain.model.chatcontext;

/**
 * 上下文窗口计算信息值对象（不可变）。
 * <p>
 * <b>唯一规则源</b>：由 {@code ContextWindowRules} 组件统一计算，封装"上下文计算规则"的全部产出 （窗口构成 + 三档阈值 +
 * 切分预算）。压缩触发（{@code ContextCompactor}）与前端快照
 * （{@link ChatContextSnapshot}）均从此对象取值，避免规则散落多处。
 * </p>
 *
 * @param maxContextTokens 最大上下文长度（模型 inputMaxTokens，未配置时回退为反推窗口值）
 * @param reservedOutputTokens 主模型最大输出 token（maxTokens，供前端进度条预留段展示）
 * @param effectiveWindow 有效窗口 = maxContextTokens - max(reservedOutputTokens, 摘要输出预留)
 * （预留段取主输出上限与 {@code compaction.reservedTokens} 的较大值，避免压缩摘要请求无输出空间）
 * @param warningThreshold 警告阈值（超此推送 CompactionWarning 提示上下文即将满）
 * @param autoCompactThreshold 自动压缩阈值（超此触发压缩）
 * @param hardLimitThreshold 硬上限阈值（超此强制全量摘要）
 * @param tailTurns 切分保留的最近 user turn 数
 * @param preserveRecentTokens 近端保留 token 预算（tailTurns 之外按 token 预算自适应保留）
 */
public record ContextWindowInfo(long maxContextTokens, long reservedOutputTokens, long effectiveWindow,
		long warningThreshold, long autoCompactThreshold, long hardLimitThreshold, int tailTurns,
		long preserveRecentTokens) {

	/** 压缩进度百分比（0-100，基于有效窗口，避免预留输出段被误算为已用） */
	public int percent(long estimatedTokens) {
		if (effectiveWindow <= 0) {
			return 0;
		}
		return (int) Math.min(100, Math.round((double) estimatedTokens / effectiveWindow * 100));
	}

}