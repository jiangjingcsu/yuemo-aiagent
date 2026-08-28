package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.engine;

/**
 * 输出 token 预算耗尽异常（脚本侧 agent() 在临界区内抛，结束本次运行）。
 */
public class BudgetExhaustedException extends RuntimeException {

	public BudgetExhaustedException() {
		super("workflow 输出 token 预算耗尽（budget.total 达到上限）");
	}

}