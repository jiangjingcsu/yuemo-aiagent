package com.yuemo.ai.chat.application.event;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.store.EventStore;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

/**
 * 事件总线 -- 事件流编排中心（application service）。
 * <p>
 * 实现 {@link EventPublisher}，对外保持单一入口，内部按职责委派给三个包内组件：
 * </p>
 * <ul>
 * <li><b>{@link SessionRegistry}</b> —— session 级映射（session-&gt;workspace + per-session 发布锁）；</li>
 * <li><b>{@link GlobalEventEmitter}</b> —— 全局 SSE 总线 + 单发射线程（异步投递，隔离阻塞型第三方订阅者）；</li>
 * <li><b>{@link SyncSubscriberRegistry}</b> —— per-session 内部视图（Projector/MessageStore/SessionUsage）同步通知。</li>
 * </ul>
 * <p>
 * 本类只做<b>编排</b>，承载唯一的有序流程（发布三段序）：
 * </p>
 * <ol>
 * <li>持 per-session 锁（保证同 session 发布串行化、事件入队有序）；</li>
 * <li>{@link EventBatch#classify} 分类 → 委托 {@link EventStore} 持久化（durable 分主/音频流各自分配 version）；</li>
 * <li>durable + live 全部入 {@link GlobalEventEmitter} 发射队列（填 workspaceId，单发射线程异步投递）；</li>
 * <li>同步通知 {@link SyncSubscriberRegistry}（仅 durable 事件进内部视图）。</li>
 * </ol>
 * <p>
 * 全局 SSE 架构（1 条全局连接承载所有事件）：前端只建 1 条 SSE 连接（GET /api/events），按 (workspaceId, sessionId) 路由，
 * 用 HTTP 快照做首屏基线，SSE 增量按 seq 去重；subagent parent 关系随事件自携带，无需 EventBus 填充路由元数据。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Client as 调用方
 *     participant Bus as EventBus
 *     participant Store as EventStore
 *     participant Fmt as GlobalEventEmitter
 *     participant Sync as SyncSubscriberRegistry
 *
 *     Client->>Bus: publishBatch(events, sessionId)
 *     Bus->>Bus: 持 session 锁 + EventBatch.classify（durable/live、主/音频）
 *     Bus->>Store: append(sessionId, durableMain/audio)
 *     Store-->>Bus: durableEnvelopes（含 version）
 *     Bus->>Fmt: emit(durable+live，填 workspaceId) 异步投递
 *     Bus->>Sync: notify(sessionId, durableEnvelopes)
 *     Bus-->>Bus: 释放 session 锁
 *
 *     Client->>Bus: subscribeGlobal()
 *     Bus->>Fmt: subscribe() → globalSink.asFlux()
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public final class EventBus implements EventPublisher, InitializingBean, DisposableBean {

	/** 事件持久化端口。 */
	private final EventStore eventStore;

	/** session 级映射（workspace 映射 + per-session 发布锁）。 */
	private final SessionRegistry sessions = new SessionRegistry();

	/** 同步内部视图订阅者注册表。 */
	private final SyncSubscriberRegistry sync = new SyncSubscriberRegistry();

	/** 全局发射器（单发射线程 + 全局 sink）。 */
	private final GlobalEventEmitter emitter;

	public EventBus(EventStore eventStore, BusinessConfigPort configPort) {
		this.eventStore = eventStore;
		this.emitter = new GlobalEventEmitter(configPort);
	}

	// ============ 发布 ============

	/**
	 * 发布事件：委托 {@link #publishBatch}，由后者统一处理 durable/live 路径。
	 */
	@Override
	public void publish(SessionEvent event, SessionId sessionId) {
		publishBatch(List.of(event), sessionId);
	}

	/**
	 * 批量发布事件（唯一有序的编排入口）。
	 * <p>
	 * 执行顺序（设计文档 11.3 / 全局 SSE 架构）：
	 * </p>
	 * <ol>
	 * <li>持 per-session 锁：保证同一 session 的 publish 串行化，事件入队顺序 = publish 调用顺序;</li>
	 * <li>{@link EventBatch#classify} 分离 durable/live，durable 再按 stream 分流；</li>
	 * <li>durable 事件委托 {@link EventStore} 持久化（主/音频流各自分配 version）；append 失败则整批丢弃并
	 * return；</li>
	 * <li>durable + live 全部入发射队列（填 workspaceId），由 {@link GlobalEventEmitter}
	 * 单线程异步投递——避免第三方订阅者在 onNext 做同步 HTTP 拖住生产者（连带拖慢桌面端 SSE）；</li>
	 * <li>同步通知 {@link SyncSubscriberRegistry}（仅 durable 事件进内部视图）。</li>
	 * </ol>
	 * @param events 会话事件列表
	 * @param sessionId 会话 ID
	 */
	public void publishBatch(Iterable<SessionEvent> events, SessionId sessionId) {
		// per-session 锁覆盖整个方法体：保证同一 session 的 publish 串行化，事件入队顺序 = publish 调用顺序。不同
		// session 可并行。
		ReentrantLock lock = sessions.lock(sessionId);
		lock.lock();
		try {
			// 1. 分类：durable（主/音频分流）+ live（live 已包装为含临时 EventId 的 envelope）
			EventBatch.Partition partition = EventBatch.classify(events);

			// 2. durable 事件分路由持久化（主事件流 + 音频事件流，各自分配 version）
			List<EventEnvelope> durable = new ArrayList<>();
			try {
				// 桌面端程序，写文件速度快，不再抽离异步落盘机制，直接同步落盘。
				durable.addAll(eventStore.append(sessionId, partition.durableMain()));
				durable.addAll(eventStore.appendAudio(sessionId, partition.durableAudio()));
			}
			catch (Exception e) {
				log.error("[EventBus] EventStore 持久化失败 | sessionId={} | mainCount={} | audioCount={} | error={}",
						sessionId, partition.durableMain().size(), partition.durableAudio().size(), e.getMessage(), e);
				return;
			}

			// 3. 填充 workspaceId，durable（在前）+ live（在后）按序入发射队列，单发射线程异步投递
			WorkspaceId workspaceId = sessions.workspaceOf(sessionId);
			if (workspaceId == null) {
				// session 未注册 workspace 映射--理论上 createSession 时已注册，快速失败暴露注册遗漏 bug
				throw new IllegalStateException("session 未注册 workspace 映射 | sessionId=" + sessionId);
			}
			for (EventEnvelope envelope : durable) {
				emitter.emit(envelope.withWorkspace(workspaceId), sessionId);
			}
			for (EventEnvelope envelope : partition.live()) {
				emitter.emit(envelope.withWorkspace(workspaceId), sessionId);
			}

			// 4. 同步通知内部视图（仅 durable 事件；live-only 不进入 LLM 视图）。订阅者需快速完成（仅内存操作）。
			sync.notify(sessionId, durable);
		}
		finally {
			lock.unlock();
		}
	}

	// ============ 订阅 ============

	/**
	 * 订阅全局事件流（durable + live 全量推送，跨所有 workspace/session）。
	 * <p>
	 * 前端应用启动即订阅，切换 session/workspace 不断开 SSE；断线重连后对当前 session 补一次 HTTP 拉取即可。
	 * </p>
	 * <p>
	 * 直接返回 Reactor {@link Flux}：本类与消费方（{@code SessionApplicationService}）同在 application
	 * 层、同为 Reactor 技术栈，无需经 {@code java.util.concurrent.Flow} 中间态做跨层契约转换（ponytail：消除互逆往返）。
	 * </p>
	 * @return 全量事件流 Flux（durable + live，跨所有 workspace/session）
	 */
	public Flux<EventEnvelope> subscribeGlobal() {
		// 发射器在构造时已建好全局 sink，调用即就绪，无"初始化未完成"分支。
		return emitter.subscribe();
	}

	// ============ 同步订阅者管理 ============

	/**
	 * 注册同步订阅者（事件发布时同步调用）。
	 * @param sessionId 会话 ID
	 * @param subscriber 同步订阅者
	 */
	public void registerSyncSubscriber(SessionId sessionId, SyncSubscriber subscriber) {
		sync.register(sessionId, subscriber);
	}

	/**
	 * 注销某 session 的全部同步订阅者（turn 结束时调用；释放 per-turn 对象引用，避免泄漏与遍历累积）。
	 * @param sessionId 会话 ID
	 */
	public void unregisterSyncSubscribers(SessionId sessionId) {
		sync.unregister(sessionId);
	}

	// ============ 会话映射管理 ============

	/**
	 * 注册 session 所属 workspace 映射（主 session 与 subagent 子 session 创建时均调用；幂等）。
	 * @param sessionId 会话 ID
	 * @param workspaceId 工作区 ID
	 */
	public void registerSession(SessionId sessionId, WorkspaceId workspaceId) {
		sessions.register(sessionId, workspaceId);
	}

	/**
	 * 移除会话的事件总线映射（会话删除时调用）：清理 workspace 映射、per-session 锁与同步订阅者。
	 * @param sessionId 会话 ID
	 */
	public void remove(SessionId sessionId) {
		sessions.remove(sessionId);
		sync.clear(sessionId);
	}

	// ============ 生命周期 ============

	/**
	 * Spring 初始化回调：依赖装配完成后启动单发射线程（与 {@link #destroy} 对称）。
	 */
	@Override
	public void afterPropertiesSet() {
		emitter.start();
	}

	/**
	 * Spring 销毁回调：停止单发射线程。
	 */
	@Override
	public void destroy() {
		emitter.stop();
	}

	/**
	 * 同步订阅者接口。
	 * <p>
	 * 在 publish/publishBatch 调用栈内同步执行（见
	 * {@link SyncSubscriberRegistry#notify}），保证事件发布后内部视图立即可见。
	 * 实现要求：快速完成（仅内存操作），避免阻塞发布流程；异常会被隔离并记录，不中断其余订阅者。
	 * </p>
	 */
	@FunctionalInterface
	public interface SyncSubscriber {

		/**
		 * 处理事件。
		 * @param envelopes 本次发布的 durable 事件列表（已分配 version）
		 */
		void onEvents(List<EventEnvelope> envelopes);

	}

}