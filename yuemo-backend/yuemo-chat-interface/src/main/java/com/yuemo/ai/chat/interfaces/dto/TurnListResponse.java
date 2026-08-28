package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

import com.yuemo.ai.chat.application.result.TurnListResult;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * Turn 列表响应 DTO。
 * <p>
 * 按_turn_ 聚合后的对话流响应，替代旧 {@code MessageListResponse}（按消息分页）。 前端通过此契约按 turn 渲染对话， SSE 增量事件按
 * turnId 归属到对应 turn。
 * </p>
 *
 * @param turns turn 列表（按 lastSeq 升序）
 * @param nextCursor 下一页游标（当前页首条 turn 的 turnId），null 表示已到最早
 * @param totalTurns 会话内 turn 总数（不受游标/分页影响，供前端导航栏填充骨架）
 */
public record TurnListResponse(List<TurnDTO> turns, TurnId nextCursor, long totalTurns) {

	/** 从应用层结果转换 */
	public static TurnListResponse from(TurnListResult result) {
		List<TurnDTO> dtos = result.turns()
			.stream()
			.map(t -> new TurnDTO(t.turnId(), t.user(), t.assistant(), t.compaction(), t.lastSeq()))
			.toList();
		return new TurnListResponse(dtos, result.nextCursor(), result.totalTurns());
	}

}
