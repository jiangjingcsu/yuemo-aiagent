package com.yuemo.ai.chat.application.dto;

/**
 * 保存记忆结果 DTO。
 *
 * @param memoryId 记忆 ID
 * @param action 操作类型（CREATE / UPDATE / MERGE）
 * @param similarity 与已有记忆的最大相似度（0.0 表示全新）
 * @param message 结果描述
 */
public record SaveMemoryResult(String memoryId, Action action, float similarity, String message) {

	public enum Action {

		/** 新建记忆 */
		CREATE,
		/** 更新已有记忆 */
		UPDATE,
		/** 与灰色区相似记忆合并 */
		MERGE

	}

	public static SaveMemoryResult created(String memoryId) {
		return new SaveMemoryResult(memoryId, Action.CREATE, 0.0f, "新记忆已创建");
	}

	public static SaveMemoryResult updated(String memoryId, float similarity) {
		return new SaveMemoryResult(memoryId, Action.UPDATE, similarity,
				"已更新相似记忆（相似度 " + String.format("%.2f", similarity) + "）");
	}

	public static SaveMemoryResult merged(String memoryId, float similarity) {
		return new SaveMemoryResult(memoryId, Action.MERGE, similarity,
				"已合并灰色区相似记忆（相似度 " + String.format("%.2f", similarity) + "）");
	}
}
