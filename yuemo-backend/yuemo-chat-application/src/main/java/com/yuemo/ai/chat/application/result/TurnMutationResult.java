package com.yuemo.ai.chat.application.result;

/**
 * Turn 变更结果（删除单个 turn / 回退到指定 turn 之前）。
 * <p>
 * 承载变更后会话的权威状态，供前端判断会话是否已变空（{@code remainingTurns == 0} 时应级联删除整个会话）。
 * 相比前端用「已加载的分页消息子集」推断，后端在事件流物理变更后重新统计剩余 turn 数，避免分页懒加载导致的误判。
 * </p>
 *
 * @param deleted 实际删除的事件行数（0 表示目标 turn 不存在或事件流为空）
 * @param remainingTurns 变更后会话内剩余 turn 总数（权威值，不受前端分页影响）
 */
public record TurnMutationResult(int deleted, long remainingTurns) {

	public TurnMutationResult {
		if (remainingTurns < 0) {
			throw new IllegalArgumentException("剩余 turn 数不能为负");
		}
	}

}