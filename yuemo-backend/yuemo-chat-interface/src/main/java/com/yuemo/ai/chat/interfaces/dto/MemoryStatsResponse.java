package com.yuemo.ai.chat.interfaces.dto;

import java.util.Map;

/**
 * 记忆统计响应 DTO —— 各状态数量分布 + 蒸馏报告（对齐设计文档 §7.5「GET /api/memories/stats // 统计 + 蒸馏报告」）。
 *
 * @param total 记忆总数
 * @param byStatus 各状态的数量分布
 * @param activeCount ACTIVE 状态数量
 * @param archivedCount ARCHIVED 状态数量
 * @param deletedCount DELETED 状态数量
 * @param distill 蒸馏报告
 */
public record MemoryStatsResponse(long total, Map<String, Long> byStatus, long activeCount, long archivedCount,
		long deletedCount, DistillInfo distill) {

	/** 从 Map 统计构建（无蒸馏信息） */
	public static MemoryStatsResponse from(Map<String, Long> byStatus) {
		long active = byStatus.getOrDefault("ACTIVE", 0L);
		long archived = byStatus.getOrDefault("ARCHIVED", 0L);
		long deleted = byStatus.getOrDefault("DELETED", 0L);
		long total = byStatus.values().stream().mapToLong(Long::longValue).sum();
		return new MemoryStatsResponse(total, byStatus, active, archived, deleted, null);
	}

	/** 从 Map 统计构建（含蒸馏报告） */
	public static MemoryStatsResponse from(Map<String, Long> byStatus, DistillInfo distill) {
		long active = byStatus.getOrDefault("ACTIVE", 0L);
		long archived = byStatus.getOrDefault("ARCHIVED", 0L);
		long deleted = byStatus.getOrDefault("DELETED", 0L);
		long total = byStatus.values().stream().mapToLong(Long::longValue).sum();
		return new MemoryStatsResponse(total, byStatus, active, archived, deleted, distill);
	}

	/**
	 * 蒸馏报告 —— 展示记忆蒸馏任务的触发状态。
	 *
	 * @param activeCount 当前 ACTIVE 记忆数量
	 * @param totalCount 记忆总数
	 * @param daysSinceLastDistill 距上次蒸馏天数（-1 表示从未蒸馏）
	 * @param thresholdReached 是否已达到蒸馏触发阈值
	 */
	public record DistillInfo(long activeCount, long totalCount, long daysSinceLastDistill, boolean thresholdReached) {
	}
}