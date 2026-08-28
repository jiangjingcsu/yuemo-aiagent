package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

/**
 * Journal 单条回放记录（对齐 Claude Code 的 {@code JournalEntry}）。
 * <p>
 * Journal 是 workflow 确定性的基石：每次 {@code agent()} 调用以其调用参数的内容哈希 作为 {@code key} 写入
 * journal，resume 时按 {@code seq} 顺序比对 key —— 命中直接用缓存结果 （不重跑、不计预算），失配则丢弃后续条目从分歧点 live 执行。
 * </p>
 * <p>
 * <b>写入顺序 = 完成顺序，读取时按 {@code seq} 重排</b>：并行场景下完成顺序 ≠ 调用顺序， 读取侧排序保证 resume 时 key
 * 的索引与调用顺序对齐且稳定。
 * </p>
 *
 * @param key 调用参数的确定性摘要（见 {@link WorkflowJournalKey#commit}）
 * @param seq agent() 调用序号（跨子 workflow 单调递增，读取侧据此重排）
 * @param result 该次调用的结果（ok / skipped / dead）
 */
public record JournalEntry(String key, long seq, AgentRunResult result) {

}