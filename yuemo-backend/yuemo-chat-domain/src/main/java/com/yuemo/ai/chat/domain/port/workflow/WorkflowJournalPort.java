package com.yuemo.ai.chat.domain.port.workflow;

import java.util.List;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry;

/**
 * Journal 持久化端口（对齐 Claude Code 的 {@code JournalStore}）。
 * <p>
 * journal 是 workflow 确定性的基石：引擎按完成顺序 {@code append}， 读取按 {@code seq} 重排（并行完成顺序 ≠
 * 调用顺序），resume 时顺序比对 key。
 * </p>
 */
public interface WorkflowJournalPort {

	/**
	 * 读取指定 run 的 journal，返回按 {@code seq} 升序排列的条目；不存在/损坏时返回空列表。
	 * @param runId 运行 ID
	 * @return 已排序的回放条目
	 */
	List<JournalEntry> read(String runId);

	/**
	 * 追加一条回放记录（调用方保证入参不含展示字段——key 已按规范化参数生成）。
	 * @param runId 运行 ID
	 * @param entry 回放条目
	 */
	void append(String runId, JournalEntry entry);

	/**
	 * 截断指定 run 的 journal（分歧重跑 / 脚本变更全量重跑时调用）。
	 * @param runId 运行 ID
	 */
	void truncate(String runId);

}