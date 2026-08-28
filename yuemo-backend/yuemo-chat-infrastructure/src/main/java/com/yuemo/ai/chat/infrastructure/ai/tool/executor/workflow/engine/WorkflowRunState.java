package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.engine;

import java.util.List;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry;

/**
 * 一次工作流运行的执行状态（引擎内部运行上下文，随脚本执行推进而更新）。
 * <p>
 * 承载 hooks 共享的并发信号量、预算、agent 序号、journal 回放指针与当前 phase。 引擎线程独占访问，无需并发同步。
 * </p>
 */
public final class WorkflowRunState {

	/** 并发信号量（agent() 并发槽）。 */
	private final Semaphore semaphore;

	/** 输出 token 预算。 */
	private final TokenBudget budget;

	/** agent() 调用总数计数器。 */
	private int agentCount;

	/** agent() 调用序号（跨子 workflow 单调递增，journal 关联）。 */
	private long agentIdSeq;

	/** 当前 phase（null = 未进入任何 phase）。 */
	private String currentPhase;

	/** journal 回放条目（按 seq 升序，来自 journalPort.read）。 */
	private List<JournalEntry> journal;

	/** 回放指针（顺序比对 key）。 */
	private int journalIndex;

	/** 是否已与 journal 分歧（分歧后截断并 live 执行）。 */
	private boolean journalInvalidated;

	/** 嵌套深度（workflow() hook 限制 1 层）。 */
	private int depth;

	WorkflowRunState(int concurrency, Long budgetTotal) {
		this.semaphore = new Semaphore(concurrency);
		this.budget = new TokenBudget(budgetTotal);
	}

	public Semaphore semaphore() {
		return semaphore;
	}

	public TokenBudget budget() {
		return budget;
	}

	public int agentCount() {
		return agentCount;
	}

	public int incrementAgentCount() {
		return ++agentCount;
	}

	public long nextAgentId() {
		return ++agentIdSeq;
	}

	public String currentPhase() {
		return currentPhase;
	}

	public void currentPhase(String currentPhase) {
		this.currentPhase = currentPhase;
	}

	public List<JournalEntry> journal() {
		return journal;
	}

	public void journal(List<JournalEntry> journal) {
		this.journal = journal;
	}

	public int journalIndex() {
		return journalIndex;
	}

	public void journalIndex(int journalIndex) {
		this.journalIndex = journalIndex;
	}

	public boolean journalInvalidated() {
		return journalInvalidated;
	}

	public void journalInvalidated(boolean journalInvalidated) {
		this.journalInvalidated = journalInvalidated;
	}

	public int depth() {
		return depth;
	}

	public void depth(int depth) {
		this.depth = depth;
	}

	/** 判断当前 agent() 是否命中 journal 缓存（key 比对）。 */
	public boolean journalHit(String key) {
		return !journalInvalidated && journal != null && journalIndex < journal.size()
				&& journal.get(journalIndex).key().equals(key);
	}

	/** 消费当前 journal 条目，返回其结果（调用前须 journalHit == true）。 */
	public JournalEntry consumeJournalEntry() {
		return journal.get(journalIndex++);
	}

	/** 标记分歧：丢弃后续条目。 */
	public void invalidateJournal() {
		journalInvalidated = true;
		journal = journal != null ? journal.subList(0, journalIndex) : journal;
	}

}