package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.application.result.TurnMutationResult;

/**
 * Turn 变更响应 DTO（删除单个 turn / 回退到指定 turn 之前）。
 * <p>
 * 返回变更后的权威状态，前端据此判断会话是否已清空（{@code remainingTurns == 0} 时应级联删除整个会话），
 * 避免前端用「已加载的分页消息子集」推断导致误删整个会话。
 * </p>
 *
 * @param deleted 实际删除的事件行数（0 表示目标 turn 不存在或事件流为空）
 * @param remainingTurns 变更后会话内剩余 turn 总数（权威值，不受前端分页影响）
 */
public record TurnMutationResponse(int deleted, long remainingTurns) {

	/** 从应用层结果转换 */
	public static TurnMutationResponse from(TurnMutationResult result) {
		return new TurnMutationResponse(result.deleted(), result.remainingTurns());
	}

}