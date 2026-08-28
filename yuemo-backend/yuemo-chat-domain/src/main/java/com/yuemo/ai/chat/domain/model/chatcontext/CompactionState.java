package com.yuemo.ai.chat.domain.model.chatcontext;

import java.time.Instant;

/**
 * 压缩状态值对象（只读进入态）。
 * <p>
 * 描述进入一个 turn 时已有的压缩状态，由 {@link ChatContext} 携带。 本对象只记录"上次压缩到哪"，不承担触发压缩的职责-- 压缩触发全部由
 * {@code CompactingToolCallingAdvisor} 在工具调用循环内完成。
 * </p>
 *
 * @param baselineSeq 最近一次 CompactionEnded 对应的事件序号（无压缩时为 0）
 * @param tailStartSeq 最近一次压缩保留的近端消息段起点 seq，null 表示无压缩或 recent 为空
 * @param lastCompactionAt 最近一次压缩时间，无压缩时为 null
 */
public record CompactionState(long baselineSeq, Long tailStartSeq, Instant lastCompactionAt) {

	/** 无压缩状态的初始值 */
	public static CompactionState initial() {
		return new CompactionState(0, null, null);
	}

}
