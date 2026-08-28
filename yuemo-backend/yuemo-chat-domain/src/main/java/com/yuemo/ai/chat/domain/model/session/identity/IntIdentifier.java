package com.yuemo.ai.chat.domain.model.session.identity;

/**
 * int 值标识符值对象统一契约。
 * <p>
 * 面向「同一作用域内从 0 起始、连续递增」的序号型标识（如 TTS 分段 {@link SegmentId}），用 int 值承载。
 * 前端可依据其连续性对异步并发产出、到达乱序的事件做顺序播放。
 * </p>
 * <p>
 * 与 {@link Identifier}（String branded 全局唯一）语义正交：前者是作用域内序号，后者是全局唯一身份。
 * </p>
 *
 * @see SegmentId
 */
public interface IntIdentifier {

	/** 返回序号值（int，通常 ≥ 0） */
	int value();

}