package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

import com.yuemo.ai.chat.domain.port.snapshot.FileSnapshotPort.SnapshotEntry;

/**
 * 快照信息响应 DTO。
 *
 * @param id 快照 ID
 * @param originalPath 原始文件路径
 * @param timestamp 快照时间戳（毫秒）
 * @param size 原文件大小（字节，deleted=true 时为 0）
 * @param turnId 关联的 turn ID（创建该快照的 turn，子 session 时为子 session 自己的 turnId）
 * @param rootTurnId 根 turn ID（主 session 的 turnId，用于级联回滚标识；与 turnId 相同表示主 session 创建）
 * @param deleted 原文件是否不存在（true 表示新建文件场景的快照，回滚时删除文件还原"turn 开始前不存在"状态）
 */
public record SnapshotResponse(String id, String originalPath, long timestamp, long size, String turnId,
		String rootTurnId, boolean deleted) {

	/** 从 domain SnapshotEntry 转换为 DTO */
	public static SnapshotResponse from(SnapshotEntry entry) {
		return new SnapshotResponse(entry.id().value(), entry.originalPath(), entry.timestamp(), entry.size(),
				entry.turnId().value(), entry.rootTurnId().value(), entry.deleted());
	}

	/** 批量转换 */
	public static List<SnapshotResponse> fromList(List<SnapshotEntry> entries) {
		return entries.stream().map(SnapshotResponse::from).toList();
	}

}
