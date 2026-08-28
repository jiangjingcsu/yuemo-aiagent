package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.engine;

/**
 * 输出 token 预算（引擎内部，脚本经 budget.spent()/remaining() 读取）。
 * <p>
 * total 为 null 表示不限制；每次 agent() 成功时累加 outputTokens，超限抛 {@link BudgetExhaustedException}。
 * </p>
 */
public final class TokenBudget {

	private final Long total;

	private long spent;

	TokenBudget(Long total) {
		this.total = total;
	}

	public long spent() {
		return spent;
	}

	public long remaining() {
		return total == null ? Long.MAX_VALUE : Math.max(0, total - spent);
	}

	/** 预算上限（null = 不限制）。 */
	public Long total() {
		return total;
	}

	public void addOutputTokens(int tokens) {
		if (tokens > 0) {
			spent += tokens;
		}
	}

	/** 是否可再花（未达上限）。 */
	public boolean canSpend() {
		return total == null || spent < total;
	}

	/** 若已达上限则抛 {@link BudgetExhaustedException}。 */
	public void assertCanSpend() {
		if (total != null && spent >= total) {
			throw new BudgetExhaustedException();
		}
	}

}