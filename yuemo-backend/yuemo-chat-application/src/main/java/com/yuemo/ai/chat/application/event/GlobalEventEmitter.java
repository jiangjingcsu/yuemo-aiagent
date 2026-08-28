package com.yuemo.ai.chat.application.event;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.core.publisher.Sinks.EmitResult;

/**
 * 全局事件发射器（包内组件）：持有唯一的全局 SSE 总线 + 单发射线程，负责把事件投递到订阅者。
 * <p>
 * <b>单发射线程</b>：全局唯一调用 {@code tryEmitNext} 的线程（{@code eventbus-emit}，DAEMON）。生产者（
 * {@link EventBus#publishBatch}）只需按序 {@link #emit} 入队即可返回，投递动作由发射线程 FIFO 执行，故
 * {@code FAIL_NON_SERIALIZED} 永不发生、无需任何自旋重试；第三方订阅者在 onNext 里做同步 HTTP 也不会拖住生产线，只占用
 * 发射线程，且须自持独立单线程 Scheduler + publishOn 隔离（见 LarkChannelService）。
 * </p>
 * <p>
 * <b>全局 SSE 总线</b>：构造时创建（final），缓冲容量按配置决定。前端只建 1 条全局 SSE 连接（GET /api/events），按
 * (workspaceId, sessionId) 路由，绕过浏览器同源 SSE 连接数限制。
 * </p>
 * <p>
 * 生命周期由 {@link EventBus} 编排：依赖装配后拨 {@link #start}，关闭时拨 {@link #stop}。
 * </p>
 */
@Slf4j
final class GlobalEventEmitter {

	/**
	 * 全局 SSE 总线（构造时创建，final）。使用
	 * {@code onBackpressureBuffer(size,false)}，{@code false}（autoCancel）
	 * 表示最后一个订阅者取消时<b>不终止 sink</b>，保持开放允许前端断线重连后重新订阅。
	 */
	private final Sinks.Many<EventEnvelope> globalSink;

	/**
	 * 发射任务队列（有界队列）：生产者（publishBatch）在持 per-session 锁期间按序 offer，单发射线程 FIFO take 后统一投递。
	 */
	private final BlockingQueue<EmitTask> emitQueue = new LinkedBlockingQueue<>();

	/** 全局唯一发射线程（{@link #start} 启动，DAEMON；应用关闭由 {@link #stop} 中止）。 */
	private volatile Thread emitThread;

	/**
	 * 发射任务：已填 workspaceId 的事件信封 + 会话 ID（供日志）。用户态 record，非领域对象。
	 */
	private record EmitTask(EventEnvelope envelope, SessionId sessionId) {

	}

	/**
	 * @param configPort 配置端口（构造时读取 sink 缓冲容量）
	 */
	GlobalEventEmitter(BusinessConfigPort configPort) {
		// 启动即创建全局 sink（final 字段）：缓冲容量在构造时按配置确定并固定，无并发创建竞态。
		this.globalSink = createGlobalSink(configPort);
	}

	/**
	 * 返回全局事件流（durable + live 全量，跨所有 workspace/session）。
	 * <p>
	 * sink 在构造时已建好，调用即就绪；前端切 session/workspace 不断开，断线重连后靠 HTTP 拉取补偿。
	 * </p>
	 */
	Flux<EventEnvelope> subscribe() {
		return globalSink.asFlux();
	}

	/**
	 * 入队一条 envelope 供发射线程异步投递（非阻塞，立即返回）。
	 * <p>
	 * per-session 顺序：publishBatch 在持 per-session 锁期间按序调用本方法，发射线程按 FIFO 消费，因此同 session 事件的
	 * SSE 推送顺序 = 入队顺序；跨 session 任意交错但不破坏各自内部顺序。
	 * </p>
	 * @param envelope 已填 workspaceId 的事件信封
	 * @param sessionId 会话 ID（用于日志）
	 */
	void emit(EventEnvelope envelope, SessionId sessionId) {
		emitQueue.offer(new EmitTask(envelope, sessionId));
	}

	/**
	 * 启动单发射线程（Spring 依赖装配完成后由 {@link EventBus#afterPropertiesSet} 调用；幂等）。
	 */
	void start() {
		if (emitThread == null) {
			Thread thread = Thread.ofPlatform().name("eventbus-emit").daemon(true).unstarted(this::drainEmitQueue);
			thread.start();
			emitThread = thread;
			log.info("[EventBus] 单发射线程已启动");
		}
	}

	/**
	 * 停止单发射线程（应用关闭时由 {@link EventBus#destroy} 调用）。
	 */
	void stop() {
		Thread thread = emitThread;
		if (thread != null) {
			thread.interrupt();
			log.info("[EventBus] 单发射线程已停止");
		}
	}

	/**
	 * 单发射线程主循环：FIFO 消费发射队列，逐个投递到 globalSink。
	 */
	private void drainEmitQueue() {
		while (!Thread.currentThread().isInterrupted()) {
			try {
				EmitTask task = emitQueue.take();
				emitGlobal(task.envelope(), task.sessionId());
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
				break;
			}
			catch (Exception e) {
				log.error("[EventBus] 发射线程处理异常", e);
			}
		}
	}

	/**
	 * 推送单个 envelope 到 globalSink。
	 * <p>
	 * 仅在单发射线程执行，不存在多线程并发 {@code tryEmitNext}，因此 {@code FAIL_NON_SERIALIZED} 永不发生。
	 * </p>
	 * <ul>
	 * <li>FAIL_OVERFLOW：buffer 已满，丢弃本次并 debug 记录（live 靠 TextEnded.finalText，durable 靠前端
	 * HTTP 补偿， 不丢内容）；此时重试只会加剧堆积，故放弃本次发射。<b>退役说明</b>：各订阅者链已统一接
	 * {@code onBackpressureBuffer(MAX)} 需求隔离（见 createGlobalSink 注释），本分支正常不触发，仅作为
	 * 「未来未接隔离的第3方订阅者」的兜底安全阀。</li>
	 * <li>FAIL_ZERO_SUBSCRIBER：前端断开、无订阅者，静默跳过（重连后靠 HTTP 补偿）。</li>
	 * <li>其它失败（FAIL_TERMINATED/FAIL_CANCELLED 等）：fail-fast 记录，不重试。</li>
	 * </ul>
	 */
	private void emitGlobal(EventEnvelope envelope, SessionId sessionId) {
		EmitResult result = globalSink.tryEmitNext(envelope);
		if (result == EmitResult.FAIL_OVERFLOW) {
			log.debug("[EventBus] buffer 溢出，事件未推送 | sessionId={} | type={}", sessionId, envelope.type());
		}
		else if (result == EmitResult.FAIL_ZERO_SUBSCRIBER) {
			// 前端断开，无订阅者，静默跳过
		}
		else if (result != EmitResult.OK) {
			log.error("[EventBus] 事件推送失败 | sessionId={} | type={} | reason={}", sessionId, envelope.type(), result);
		}
	}

	/**
	 * 创建全局 SSE 总线（构造函数内调用一次）。队列策略由配置 {@code chat.event.sinkBufferSize} 决定：
	 * <ul>
	 * <li>配置值 &gt; 0：有界队列
	 * {@code onBackpressureBuffer(size, false)}，超出容量丢弃最旧事件，autoCancel=false 保持 断线重连；</li>
	 * <li>未配置或配置 0：<b>无界队列</b>
	 * {@code onBackpressureBuffer(Integer.MAX_VALUE, false)}——Reactor
	 * {@code Queues.get(Integer.MAX_VALUE)} 返回无界队列，彻底避免溢出丢弃。</li>
	 * </ul>
	 * <p>
	 * ponytail: reactor-core 3.8.6 中 {@code SinkManyEmitterProcessor} 校验
	 * {@code bufferSize>=1} 且 {@code Queues.get} 把 {@code Integer.MAX_VALUE}
	 * 映射为无界队列——据此用极大值触发无界，同时保留 autoCancel=false。 注意：无参 {@code onBackpressureBuffer()} 实为
	 * 256 有界（SMALL_BUFFER_SIZE），并非无界，勿用。
	 * </p>
	 * <p>
	 * <b>兜底角色与退役语义</b>：订阅者链（SSE {@code EventController}、飞书 {@code LarkChannelService}）已在
	 * 各自链上接 {@code onBackpressureBuffer(MAX)} 需求隔离，对本 sink 永远持有无界请求，故正常运行时本缓冲
	 * <b>永不溢出</b>，{@code FAIL_OVERFLOW} 分支与 {@code chat.event.sinkBufferSize}
	 * 配置<b>实际退役</b>。 保留本缓冲（而非删除或改 {@code directBestEffort()}）仍有价值：① autoCancel=false
	 * 维持断线重连语义； ② 作为「未来未接需求隔离的第3方订阅者」的最后内存防线。新增镜像/诊断订阅者必须先按 {@code LarkChannelService}
	 * 的「onBackpressureBuffer(MAX) + 独立单线程 Scheduler」双重隔离约定接入， 勿依赖本缓冲兜底。
	 * </p>
	 */
	private static Sinks.Many<EventEnvelope> createGlobalSink(BusinessConfigPort configPort) {
		Integer size = resolveSinkBufferSize(configPort);
		Sinks.Many<EventEnvelope> sink;
		if (size != null) {
			sink = Sinks.many().multicast().onBackpressureBuffer(size, false);
		}
		else {
			sink = Sinks.many().multicast().onBackpressureBuffer(Integer.MAX_VALUE, false);
		}
		log.info("[EventBus] 初始化全局 SSE 总线 | mode={} | bufferSize={}", size != null ? "有界" : "无界", size);
		return sink;
	}

	/**
	 * 从配置读取 sink buffer 容量（返回 null 表示未配置或配置 0，采用无界队列）。
	 */
	private static Integer resolveSinkBufferSize(BusinessConfigPort configPort) {
		var chat = configPort.current().chat();
		if (chat != null && chat.event() != null && chat.event().sinkBufferSize() != null
				&& chat.event().sinkBufferSize() > 0) {
			return chat.event().sinkBufferSize();
		}
		return null;
	}

}