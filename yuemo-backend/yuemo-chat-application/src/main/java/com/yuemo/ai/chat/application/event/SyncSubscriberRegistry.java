package com.yuemo.ai.chat.application.event;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

import lombok.extern.slf4j.Slf4j;

/**
 * 同步订阅者注册表（包内组件）：管理 per-session 的 {@link EventBus.SyncSubscriber} 列表，并在发布时同步通知。
 * <p>
 * 同步订阅者（SessionProjector / MessageStore / SessionUsage 等内部视图）经 {@link #register}
 * 注册、{@link #notify} 同步调用其 {@code onEvents}，保证事件发布后内存视图立即可见，无需等待异步消费。 选
 * {@link CopyOnWriteArrayList}：注册次数少但每次 publish 都要遍历读，读多写少场景无锁读最优。
 * </p>
 * <p>
 * 主 session 的同步订阅者均为 per-turn 对象，turn 结束时由 {@link #unregister} 整清该 session 的订阅者，避免旧 turn
 * 的 强引用无法 GC（内存泄漏）且每次 publish 遍历历史订阅者效率下降。
 * </p>
 */
@Slf4j
final class SyncSubscriberRegistry {

	/** per-session 同步订阅者列表：sessionId -&gt; {@link CopyOnWriteArrayList}。 */
	private final Map<SessionId, CopyOnWriteArrayList<EventBus.SyncSubscriber>> syncSubscribers = new ConcurrentHashMap<>();

	/**
	 * 注册同步订阅者。
	 * @param sessionId 会话 ID
	 * @param subscriber 同步订阅者
	 */
	void register(SessionId sessionId, EventBus.SyncSubscriber subscriber) {
		syncSubscribers.computeIfAbsent(sessionId, k -> new CopyOnWriteArrayList<>()).add(subscriber);
		log.info("[EventBus] 注册同步订阅者 | sessionId={} | total={}", sessionId, syncSubscribers.get(sessionId).size());
	}

	/**
	 * 注销某 session 的全部同步订阅者（turn 结束时调用，打日志便于追踪每 turn 的订阅生命周期）。
	 * @param sessionId 会话 ID
	 */
	void unregister(SessionId sessionId) {
		syncSubscribers.remove(sessionId);
		log.info("[EventBus] 注销同步订阅者 | sessionId={}", sessionId);
	}

	/**
	 * 会话删除时静默清除订阅者（由 {@link EventBus#remove} 调用，随会话删除一并清理；不重复打「注销」日志）。
	 * @param sessionId 会话 ID
	 */
	void clear(SessionId sessionId) {
		syncSubscribers.remove(sessionId);
	}

	/**
	 * 同步通知 per-session 所有订阅者（异常隔离：单个订阅者抛错被 catch 记录，不影响其余订阅者与发布流程）。
	 * @param sessionId 会话 ID
	 * @param envelopes 本次发布的 durable 事件列表（live 事件不进入内部视图，不通知）
	 */
	void notify(SessionId sessionId, List<EventEnvelope> envelopes) {
		if (envelopes.isEmpty()) {
			return;
		}
		CopyOnWriteArrayList<EventBus.SyncSubscriber> subscribers = syncSubscribers.get(sessionId);
		if (subscribers == null || subscribers.isEmpty()) {
			return;
		}
		for (EventBus.SyncSubscriber subscriber : subscribers) {
			try {
				subscriber.onEvents(envelopes);
			}
			catch (Exception e) {
				log.error("[EventBus] 同步订阅者通知失败 | sessionId={} | subscriber={} | eventCount={} | error={}", sessionId,
						subscriber.getClass().getName(), envelopes.size(), e.getMessage(), e);
			}
		}
	}

}