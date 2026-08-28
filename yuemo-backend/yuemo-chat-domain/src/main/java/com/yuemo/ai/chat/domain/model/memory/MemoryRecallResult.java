package com.yuemo.ai.chat.domain.model.memory;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 记忆召回结果值对象。
 *
 * @param memories 召回的记忆列表（按相似度降序）
 * @param formattedText 格式化后的文本（可直接注入 SystemPrompt）
 */
public record MemoryRecallResult(List<Memory> memories, String formattedText) {

	/** 新鲜度阈值：更新距今不足此天数不附加提示 */
	private static final int FRESH_DAYS = 7;

	/** 新鲜度阈值：更新距今超过此天数提示「较旧」 */
	private static final int STALE_DAYS = 30;

	/** 漂移验证提示（对齐最佳实践：记忆是过去的观察而非当前状态） */
	private static final String FRESHNESS_NOTE = "以上记忆是基于过去的观察，并非当前状态的保证，引用前请验证。";

	/** 格式化记忆为文本 */
	public static String formatMemories(List<Memory> memories) {
		if (memories == null || memories.isEmpty()) {
			return null;
		}
		var sb = new StringBuilder();
		sb.append("[记忆库召回] 以下是与当前问题相关的已保存记忆，请在回答时参考：\n\n");
		int i = 1;
		var now = Instant.now();
		for (var memory : memories) {
			// 携带 ID，供 delete_memory/后续操作直接引用，避免模型编造 ID（与 ListMemories/索引注入格式对齐）
			sb.append(i++)
				.append(". [ID: ")
				.append(memory.id().value())
				.append("] [")
				.append(memory.type().name())
				.append("] ")
				.append(memory.content());
			String ageDesc = ageDesc(memory.updatedAt(), now);
			if (ageDesc != null) {
				sb.append("（").append(ageDesc).append("）");
			}
			sb.append("\n");
		}
		sb.append("\n").append(FRESHNESS_NOTE).append("\n");
		return sb.toString();
	}

	/**
	 * 计算新鲜度描述：
	 * <ul>
	 * <li>&lt;7 天 → null（无需提示）</li>
	 * <li>7~30 天 → 「已有 N 天，使用前请验证」</li>
	 * <li>&gt;30 天 → 「较旧（N 天）可能已过时，务必验证」</li>
	 * </ul>
	 */
	private static String ageDesc(Instant updatedAt, Instant now) {
		if (updatedAt == null) {
			return null;
		}
		long days = ChronoUnit.DAYS.between(updatedAt, now);
		if (days < FRESH_DAYS) {
			return null;
		}
		if (days <= STALE_DAYS) {
			return "已有 " + days + " 天，使用前请验证";
		}
		return "较旧（" + days + " 天）可能已过时，务必验证";
	}
}
