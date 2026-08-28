package com.yuemo.ai.chat.domain.model.session.usage;

import java.math.BigDecimal;

/**
 * 成本信息值对象。
 * <p>
 * 记录一次 LLM 调用的费用明细，按 input/output/reasoning 分别计费，total 为合计。
 * </p>
 *
 * @param input 输入 token 费用
 * @param output 输出 token 费用
 * @param reasoning 推理 token 费用（部分模型支持）
 * @param total 总费用
 */
public record Cost(BigDecimal input, BigDecimal output, BigDecimal reasoning, BigDecimal total) {

	/**
	 * 累加两份费用（用于多 step turn 的费用汇总）。
	 * @param other 另一份费用，null 视为 0
	 * @return 累加后的新实例
	 */
	public Cost add(Cost other) {
		if (other == null) {
			return this;
		}
		return new Cost(add(this.input, other.input), add(this.output, other.output),
				add(this.reasoning, other.reasoning), add(this.total, other.total));
	}

	private static BigDecimal add(BigDecimal a, BigDecimal b) {
		return (a == null ? BigDecimal.ZERO : a).add(b == null ? BigDecimal.ZERO : b);
	}

}
