package com.yuemo.ai.chat.application.result;

import java.util.List;

import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.message.TurnPage;

/**
 * Turn 分页查询结果。
 * <p>
 * 应用层薄包装，从 domain {@link TurnPage} 装配对外契约。分页规则下沉到 domain 后 仅做 DTO 映射。
 * </p>
 *
 * @param turns turn 列表（按 lastSeq 升序）
 * @param nextCursor 下一页游标（当前页首条 turn 的 turnId），null 表示已到最早
 * @param totalTurns 会话内 turn 总数（不受游标/分页影响，供前端导航栏填充骨架）
 */
public record TurnListResult(List<TurnPage.Turn> turns, TurnId nextCursor, long totalTurns) {

	/** 从 domain {@link TurnPage} 装配对外契约（薄包装） */
	public static TurnListResult from(TurnPage page) {
		return new TurnListResult(page.turns(), page.nextCursor(), page.totalTurns());
	}

}
