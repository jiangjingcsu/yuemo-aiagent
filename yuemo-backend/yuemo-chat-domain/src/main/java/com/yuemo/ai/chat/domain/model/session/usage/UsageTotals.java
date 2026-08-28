package com.yuemo.ai.chat.domain.model.session.usage;

import java.math.BigDecimal;

/**
 * 用量汇总值对象 —— 一次 LLM 调用或多次调用累计的 token 与费用快照。
 * <p>
 * 统一承载 input/output/reasoning/cacheRead/cacheWrite 五项 token 计数 + 一份 {@link Cost} 费用明细， 供
 * {@link StepUsage} / {@link TurnUsage} / {@link SessionUsage} 三层账本复用。不可变值对象，所有变更操作返回新实例。
 * </p>
 *
 * @param input 输入 token 数（发给 LLM 的 token）
 * @param output 输出 token 数（从 LLM 收到的 token）
 * @param reasoning 推理 token 数（部分模型支持）
 * @param cacheRead 缓存读取 token 数
 * @param cacheWrite 缓存写入 token 数
 * @param cost 费用明细，可 null（无费用数据时）
 */
public record UsageTotals(long input, long output, long reasoning, long cacheRead, long cacheWrite, Cost cost) {

	/**
	 * 零值单例，用于初始化或累加起点。
	 * @return 各项均为 0、cost 为 null 的 UsageTotals
	 */
	public static UsageTotals zero() {
		return new UsageTotals(0L, 0L, 0L, 0L, 0L, null);
	}

	/**
	 * 从 {@link TokenUsage} + {@link Cost} 构造单次调用的用量快照。
	 * @param tokens token 用量，null 视为 0
	 * @param cost 费用，可 null
	 * @return UsageTotals 实例
	 */
	public static UsageTotals of(TokenUsage tokens, Cost cost) {
		if (tokens == null) {
			return new UsageTotals(0L, 0L, 0L, 0L, 0L, cost);
		}
		long cRead = tokens.cache() == null ? 0L : tokens.cache().read();
		long cWrite = tokens.cache() == null ? 0L : tokens.cache().write();
		return new UsageTotals(tokens.input(), tokens.output(), tokens.reasoning(), cRead, cWrite, cost);
	}

	/**
	 * 累加两份用量（用于多 step / 多 subagent 汇总）。
	 * @param other 另一份用量，null 视为 0
	 * @return 累加后的新实例
	 */
	public UsageTotals add(UsageTotals other) {
		if (other == null) {
			return this;
		}
		Cost newCost = this.cost == null ? other.cost : (other.cost == null ? this.cost : this.cost.add(other.cost));
		return new UsageTotals(this.input + other.input, this.output + other.output, this.reasoning + other.reasoning,
				this.cacheRead + other.cacheRead, this.cacheWrite + other.cacheWrite, newCost);
	}

	/**
	 * 计算用量差额（用于增量累加 sessionTotals：after - before）。
	 * <p>
	 * ponytail: 简化方案——Cost 没有减法运算，token 维度做差后构造新 Cost（按 input/output/reasoning 分别相减，
	 * total 取差值）。语义上 token 差额可正可负（理论上 step 累加只增不减，差额恒非负），Cost 同理。
	 * </p>
	 * @param other 被减数，null 视为 0
	 * @return this - other 的新实例
	 */
	public UsageTotals subtract(UsageTotals other) {
		if (other == null) {
			return this;
		}
		Cost newCost = this.cost == null ? null
				: (other.cost == null ? this.cost : subtractCost(this.cost, other.cost));
		return new UsageTotals(this.input - other.input, this.output - other.output, this.reasoning - other.reasoning,
				this.cacheRead - other.cacheRead, this.cacheWrite - other.cacheWrite, newCost);
	}

	private static Cost subtractCost(Cost a, Cost b) {
		return new Cost(sub(a.input(), b.input()), sub(a.output(), b.output()), sub(a.reasoning(), b.reasoning()),
				sub(a.total(), b.total()));
	}

	private static BigDecimal sub(BigDecimal a, BigDecimal b) {
		return (a == null ? BigDecimal.ZERO : a).subtract(b == null ? BigDecimal.ZERO : b);
	}

	/**
	 * 是否为零值（所有 token 数为 0 且 cost 为 null）。
	 * <p>
	 * 用于持久化时跳过空账本，避免会话元信息出现无意义条目。
	 * </p>
	 * @return true 表示无任何用量数据
	 */
	public boolean isZero() {
		return input == 0L && output == 0L && reasoning == 0L && cacheRead == 0L && cacheWrite == 0L && cost == null;
	}

	/**
	 * 费用总额（便捷访问）。
	 * @return 费用 total 字段，无费用数据时返回 {@link BigDecimal#ZERO}
	 */
	public BigDecimal totalCost() {
		return cost == null || cost.total() == null ? BigDecimal.ZERO : cost.total();
	}

}
