package com.yuemo.ai.chat.domain.model.session.event;

/**
 * 会话事件流维度（事件归属判定）。
 * <p>
 * 标识事件属于主对话事件流还是独立音频事件流。EventBus 据此把 durable 事件路由到对应存储： MAIN 写主事件文件，AUDIO
 * 写独立音频事件文件。live-only 事件（如 AudioDelta）不落盘，仅 SSE 推送。
 * </p>
 */
public enum EventStream {

	/** 主对话事件流（默认） */
	MAIN,

	/** 独立音频事件流（TTS 播放，与 turn/step/session 生命周期解耦） */
	AUDIO

}