package com.yuemo.ai.chat.application.event;

import java.util.ArrayList;
import java.util.List;

import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.EventStream;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.identity.EventId;

/**
 * 事件批次分类（纯函数工具，无状态，包内使用）。
 * <p>
 * 把一批待发布事件按两个正交维度分类：
 * </p>
 * <ul>
 * <li><b>durable / live</b>：durable 需经 {@code EventStore.append} 分配 version 并落盘，live 直接构造
 * envelope（version/workspaceId 均为 null，由投递时填充）；</li>
 * <li><b>durable 再按 stream 分流</b>：{@link EventStream#AUDIO} 写独立音频事件文件，其余写主事件文件。</li>
 * </ul>
 * <p>
 * 独立成类便于对分类规则单独写纯单测；由 {@link EventBus} 在发布流程中调用。
 * </p>
 */
final class EventBatch {

	/**
	 * 分类结果：durable 主事件、durable 音频事件、live 事件（已完成事件 ID 包装为 {@link EventEnvelope}）。
	 */
	record Partition(List<SessionEvent> durableMain, List<SessionEvent> durableAudio, List<EventEnvelope> live) {

	}

	private EventBatch() {
	}

	/**
	 * 对一批事件分类。
	 * @param events 待发布事件（可迭代，保留传播顺序用于后续按序入队）
	 * @return 三组分类结果
	 */
	static Partition classify(Iterable<SessionEvent> events) {
		List<SessionEvent> durableMain = new ArrayList<>();
		List<SessionEvent> durableAudio = new ArrayList<>();
		List<EventEnvelope> live = new ArrayList<>();
		for (SessionEvent event : events) {
			if (event.durable()) {
				if (event.stream() == EventStream.AUDIO) {
					durableAudio.add(event);
				}
				else {
					durableMain.add(event);
				}
			}
			else {
				live.add(new EventEnvelope(EventId.create(), event.type(), event, null, null));
			}
		}
		return new Partition(durableMain, durableAudio, live);
	}

}