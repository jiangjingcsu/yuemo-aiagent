package com.yuemo.ai.chat.infrastructure.tts.requester;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntSupplier;

import com.yuemo.ai.chat.domain.model.configuration.TtsDefaultModel;
import com.yuemo.ai.chat.domain.model.configuration.TtsProviderDefinition;
import com.yuemo.ai.chat.domain.model.configuration.TtsSettings;
import com.yuemo.ai.chat.domain.model.session.TtsSegmentMeta;
import com.yuemo.ai.chat.domain.model.session.TtsSegmentRequest;
import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.gateway.TtsCallback;
import com.yuemo.ai.chat.domain.port.gateway.TtsRequester;
import com.yuemo.ai.chat.domain.port.tts.TtsAudioConsumer;
import com.yuemo.ai.chat.domain.port.tts.TtsProvider;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisContext;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisRequest;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.WorkspaceCwdResolver;
import com.yuemo.ai.chat.infrastructure.tts.AudioDurationEstimator;
import com.yuemo.ai.chat.infrastructure.tts.registry.TtsProviderRegistry;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 基于 {@link TtsProviderRegistry} 的 TTS 合成请求器实现。
 * <p>
 * 调 infra 层已有的 TtsProvider（DashScope/Baidu/Volcengine 等）发起异步合成， 在 provider 的
 * {@link TtsAudioConsumer} 回调中：
 * </p>
 * <ol>
 * <li>{@link TtsAudioConsumer#onChunk onChunk}：原样转调 {@link TtsCallback#onAudioDelta} 推送 live 音频增量</li>
 * <li>{@link TtsAudioConsumer#onComplete onComplete}：累加所有音频 chunk 写入音频文件（路径经
 * {@link WorkspaceLayout#ttsAudioDir} 管理），生成 audioRef（相对路径）后调
 * {@link TtsCallback#onAudioEnd} 闭合</li>
 * <li>{@link TtsAudioConsumer#onError onError}：转调 {@link TtsCallback#onAudioFailed} 通知失败</li>
 * </ol>
 *
 * <p>
 * <b>音频文件路径</b>：
 * </p>
 *
 * <pre>
 * 绝对路径：{@code WorkspaceLayout.ttsAudioDir(cwd, sid, parentSid)}/{turnId}/{stepId}/seg_{segmentId}.{format}
 * audioRef（相对会话 tts-audio 目录）：{@code {turnId}/{stepId}/seg_{segmentId}.{format}}
 * </pre>
 *
 * <p>
 * 对齐设计文档 12.8 节的存储约定：audioRef 为相对路径，前端拼接 workspace 基路径访问。
 * </p>
 * <p>
 * <b>异步语义</b>：{@link #synthesize} 立即返回（仅入队），所有 provider 回调与文件 IO 均在独立虚拟线程池中异步执行，
 * 不阻塞调用方（LLM 文本流）。
 * </p>
 * <p>
 * <b>显式段队列 + 独立消费线程 + 令牌桶限速（方向 C+A）</b>：{@link #synthesize} 将合成请求放入
 * {@link #segmentQueue}，由唯一消费线程 {@link #consumerLoop} 按 per-provider 令牌桶节奏取出并下发到虚拟线程池，
 * 实现"切段"与"发送"解耦：
 * </p>
 * <ul>
 * <li><b>首音即时</b>：令牌桶初始令牌满（容量 1），队列为空时首个段立即出队下发，首音无延迟</li>
 * <li><b>QPS 限速</b>：令牌桶按 {@code TtsProviderDefinition.rateLimitOrDefault()}（默认 3/秒）补充令牌，
 * 消费线程每发送一个段消耗一个令牌，控制每秒发起合成数，从根上避免服务端 429（如阿里云百炼 RPS=3）</li>
 * <li><b>并发上限</b>：令牌桶控制"发起速率"，{@link #maxConcurrentSynthesis()} 兜底控制"同时在飞数"</li>
 * </ul>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Handler as MessageStreamHandler
 *     participant Req as ProviderBackedTtsRequester
 *     participant Queue as segmentQueue
 *     participant Consumer as consumerLoop(单线程)
 *     participant Bucket as TokenBucket(per-provider)
 *     participant Exec as 虚拟线程池
 *     participant Provider as TtsProvider
 *     participant Cb as TtsCallback
 *
 *     Handler->>Req: synthesize(TtsSegmentRequest, callback)
 *     Req->>Queue: offer(PendingSynthesis)
 *     Req-->>Handler: 立即返回（不阻塞）
 *
 *     Note over Consumer,Exec: [独立消费线程，切段与发送解耦]
 *     Consumer->>Queue: take()
 *     Consumer->>Bucket: acquire()（限速，首个立即，后续按 rateLimit/秒）
 *     Consumer->>Exec: submit(虚拟线程)
 *     Exec->>Exec: acquireLimit()（在飞数上限）
 *     Exec->>Provider: synthesize(TtsSynthesisRequest, modelKey, consumer)
 *
 *     loop 音频流式 chunk
 *         Provider-->>Cb: onAudioDelta(segmentId, chunk)
 *     end
 *     Provider-->>Cb: onAudioEnd(segmentId, TtsSegmentMeta)（写盘后）
 *
 *     Note over Provider: [异常分支]
 *     Provider-->>Cb: onAudioFailed(segmentId, ErrorInfo)
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class ProviderBackedTtsRequester implements TtsRequester {

	/** TTS 合成异步执行器：命名虚拟线程池，足够的并发度支持多个 segment 同时合成（阻塞式 provider.synthesize 在此执行） */
	private final ExecutorService executor = Executors
		.newThreadPerTaskExecutor(Thread.ofVirtual().name("tts-synth-", 0).factory());

	/** 显式段队列：{@link #synthesize} 仅入队，由独立消费线程按令牌桶节奏取出下发（切段与发送解耦） */
	private final BlockingQueue<PendingSynthesis> segmentQueue = new LinkedBlockingQueue<>();

	/** 消费线程是否已启动（懒启动，直接 new 构造（如测试）也能工作，且无请求时不占线程） */
	private final AtomicBoolean consumerStarted = new AtomicBoolean(false);

	/** 消费线程启动互斥锁（避免并发 synthesizes 重复启动） */
	private final ReentrantLock startLock = new ReentrantLock();

	/** per-provider 令牌桶限速器：providerKey → TokenBucket（控制每秒发起合成数，QPS 限速） */
	private final ConcurrentHashMap<String, TokenBucket> rateLimiters = new ConcurrentHashMap<>();

	/**
	 * 并发合成限流锁。
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：本服务运行在虚拟线程池上，{@code synchronized}
	 * 在持锁阻塞时会 pin 虚拟线程到载体线程，{@link ReentrantLock}（配合 {@link Condition#await()} park） 不
	 * pin。
	 * </p>
	 */
	private final ReentrantLock limitLock = new ReentrantLock();

	/** 并发合成限流条件：活跃合成数低于上限时 signal，唤醒等待的虚拟线程 */
	private final Condition limitAvailable = limitLock.newCondition();

	/** 当前活跃（in-flight）合成数，受 {@link #limitLock} 保护 */
	private int activeSynthesis;

	private final TtsProviderRegistry providerRegistry;

	private final WorkspaceCwdResolver workspaceCwdResolver;

	/** in-flight 合成追踪：segmentId → 合成句柄（含取消标记与运行线程） */
	private final ConcurrentHashMap<SegmentId, InFlightSynthesis> inFlight = new ConcurrentHashMap<>();

	/** 聚合根 → 该聚合根下所有 in-flight segmentId */
	private final ConcurrentHashMap<String, Set<SegmentId>> aggregateSegments = new ConcurrentHashMap<>();

	public ProviderBackedTtsRequester(TtsProviderRegistry providerRegistry, WorkspaceCwdResolver workspaceCwdResolver) {
		this.providerRegistry = Objects.requireNonNull(providerRegistry, "providerRegistry 不能为空");
		this.workspaceCwdResolver = Objects.requireNonNull(workspaceCwdResolver, "workspaceCwdResolver 不能为空");
	}

	@Override
	public void synthesize(TtsSegmentRequest request, TtsCallback callback) {
		Objects.requireNonNull(request, "request 不能为空");
		Objects.requireNonNull(callback, "callback 不能为空");
		SegmentId segmentId = request.segmentId();
		String aggregateId = request.context().aggregateId();
		// 在入队前注册占位，避免完成回调竞态漏删
		InFlightSynthesis inflight = new InFlightSynthesis();
		inFlight.put(segmentId, inflight);
		aggregateSegments.computeIfAbsent(aggregateId, k -> ConcurrentHashMap.newKeySet()).add(segmentId);
		// 懒启动消费线程：直接 new 构造（如测试）也能工作，且无请求时不占线程
		ensureConsumer();
		// 仅入队，由消费线程按令牌桶节奏取出下发；不阻塞 LLM 文本流
		segmentQueue.offer(new PendingSynthesis(request, callback, inflight));
	}

	/**
	 * 懒启动独立消费线程（方向 C：显式段队列 + 独立消费线程）。
	 * <p>
	 * 用 {@link #startLock} + {@link #consumerStarted} 保证并发下只启动一次。
	 * </p>
	 */
	private void ensureConsumer() {
		if (consumerStarted.get()) {
			return;
		}
		startLock.lock();
		try {
			if (!consumerStarted.get()) {
				Thread consumer = new Thread(this::consumerLoop, "tts-requester-consumer");
				consumer.setDaemon(true);
				consumer.start();
				consumerStarted.set(true);
				log.info("[TTS] 段消费线程已启动，按 per-provider 令牌桶限速下发合成请求");
			}
		}
		finally {
			startLock.unlock();
		}
	}

	/**
	 * 独立消费线程主循环：从 {@link #segmentQueue} 取出合成请求，按令牌桶节奏下发到虚拟线程池。
	 * <p>
	 * 令牌桶限速控制"每秒发起数"（QPS），并发上限 {@link #acquireLimit()} 兜底控制"同时在飞数"。
	 * 已取消（仍在队列中）的段直接跳过，不消耗令牌、不发起合成。
	 * </p>
	 */
	private void consumerLoop() {
		while (!Thread.currentThread().isInterrupted()) {
			try {
				PendingSynthesis pending = segmentQueue.take();
				SegmentId segmentId = pending.request.segmentId();
				String aggregateId = pending.request.context().aggregateId();
				// 入队后、下发前被取消：跳过，避免浪费令牌与合成资源
				if (pending.inflight.isCancelled()) {
					unregister(segmentId, aggregateId);
					continue;
				}
				// 令牌桶限速（per-provider）：控制每秒发起合成数，从根上避免服务端 429（如阿里云百炼 RPS=3）
				tokenBucketFor().acquire();
				// 等待令牌期间又被取消：跳过，避免浪费一次合成
				if (pending.inflight.isCancelled()) {
					unregister(segmentId, aggregateId);
					continue;
				}
				executor.submit(() -> {
					// 绑定运行线程，供取消时直接 interrupt（阻塞式 provider.synthesize 可被中断）
					pending.inflight.bindRunningThread(Thread.currentThread());
					if (!acquireLimit()) {
						// 等待期间被中断（如应用关闭）：通知失败而非静默丢弃，保持事件闭合语义
						pending.callback.onAudioFailed(segmentId,
								new ErrorInfo("TTS 并发受限等待被中断", "tts_concurrency_interrupted", null, false));
						return;
					}
					try {
						doSynthesize(pending.request, pending.callback);
					}
					finally {
						releaseLimit();
						unregister(segmentId, aggregateId);
					}
				});
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
	}

	/** 取消单个 in-flight 合成段。 */
	@Override
	public void cancelSegment(SegmentId segmentId) {
		InFlightSynthesis inflight = inFlight.get(segmentId);
		if (inflight != null) {
			inflight.cancel();
		}
	}

	/** 取消指定聚合根下所有 in-flight 合成段。 */
	@Override
	public void cancelAllForAggregate(String aggregateId) {
		Set<SegmentId> segments = aggregateSegments.get(aggregateId);
		if (segments != null) {
			segments.forEach(this::cancelSegment);
		}
	}

	/** 从 in-flight 追踪中移除已完成的合成段。 */
	private void unregister(SegmentId segmentId, String aggregateId) {
		inFlight.remove(segmentId);
		Set<SegmentId> segments = aggregateSegments.get(aggregateId);
		if (segments != null) {
			segments.remove(segmentId);
		}
	}

	/**
	 * in-flight 合成句柄：持有取消标记与运行线程引用。
	 * <p>
	 * cancel 做两件事：置 cancelled 标记（供 doSynthesize 识别）+ interrupt 运行线程（provider 阻塞调用抛
	 * InterruptedException）。运行线程在虚拟线程任务内首行绑定，因此即使段刚入队、尚未下发也能被取消（跳过下发）。
	 * </p>
	 */
	private static final class InFlightSynthesis {

		private final AtomicBoolean cancelled = new AtomicBoolean(false);

		private final AtomicReference<Thread> runningThread = new AtomicReference<>();

		/** 绑定正在执行合成的虚拟线程（任务首行调用，保证取消时可中断阻塞式 provider.synthesize） */
		void bindRunningThread(Thread thread) {
			runningThread.set(thread);
		}

		void cancel() {
			cancelled.set(true);
			Thread thread = runningThread.get();
			if (thread != null) {
				thread.interrupt();
			}
		}

		boolean isCancelled() {
			return cancelled.get();
		}

	}

	/** 待下发合成请求：{@link #synthesize} 入队的载荷，含请求、回调与 in-flight 句柄 */
	private record PendingSynthesis(TtsSegmentRequest request, TtsCallback callback, InFlightSynthesis inflight) {
	}

	/**
	 * 获取（或创建）指定 provider 的令牌桶。
	 * <p>
	 * provider 由 defaultModel.provider 决定（synthesize 当前走默认 provider），令牌桶按 providerKey 隔离，
	 * 支持 per-provider 独立 QPS 限速。
	 * </p>
	 */
	private TokenBucket tokenBucketFor() {
		String providerKey = resolveProviderKey();
		return rateLimiters.computeIfAbsent(providerKey, k -> new TokenBucket(() -> rateLimitFor(providerKey)));
	}

	/** 解析当前默认 provider key（未配置时用兜底 key，避免空桶 key 冲突） */
	private String resolveProviderKey() {
		TtsDefaultModel defaultModel = providerRegistry.getDefaultModel();
		if (defaultModel != null && defaultModel.provider() != null && !defaultModel.provider().isBlank()) {
			return defaultModel.provider();
		}
		return "default";
	}

	/** 读取指定 provider 的每秒请求上限（未配置/未找到时用默认值，由 domain 侧集中兜底） */
	private int rateLimitFor(String providerKey) {
		TtsSettings settings = providerRegistry.currentSettings();
		if (settings != null) {
			TtsProviderDefinition def = settings.providers().get(providerKey);
			if (def != null) {
				return def.rateLimitOrDefault();
			}
		}
		return TtsProviderDefinition.DEFAULT_RATE_LIMIT_PER_SECOND;
	}

	/**
	 * 令牌桶限速器（控制每秒发起合成数，QPS 限速）。
	 * <p>
	 * 容量固定为 1（不允许突发），初始令牌满 → 队列为空时首个段立即下发（首音即时）； 令牌按 {@code rateSupplier} 提供的速率（每秒 rate
	 * 个）补充，每发送一个段消耗一个令牌， 不足时消费线程 park 等待。rate 通过 {@link IntSupplier} 动态读取，配置 reload
	 * 后即时生效。
	 * </p>
	 * <p>
	 * ponytail: 天花板——容量恒为 1，无法支持"令牌累积突发"；对 TTS 而言单令牌严格限速即为目标， 若未来需要突发能力，可把容量改为 rate（N
	 * 个令牌/s，最多累积 rate 个）。
	 * </p>
	 */
	private static final class TokenBucket {

		/** 桶容量：恒为 1（不放突发，严格按 rate 限速） */
		private static final double CAPACITY = 1.0;

		private final ReentrantLock lock = new ReentrantLock();

		private final Condition available = lock.newCondition();

		private final IntSupplier rateSupplier;

		/** 当前可用令牌数（初始满，保证首段立即获取） */
		private double tokens = CAPACITY;

		private long lastRefillNanos = System.nanoTime();

		TokenBucket(IntSupplier rateSupplier) {
			this.rateSupplier = rateSupplier;
		}

		/** 获取一个令牌；无令牌时阻塞等待（可被中断）。 */
		void acquire() throws InterruptedException {
			lock.lock();
			try {
				while (true) {
					refill();
					if (tokens >= 1.0) {
						tokens -= 1.0;
						return;
					}
					// 计算还需等待多久才有下一个令牌（多等 1ms 防时钟抖动）
					long waitNanos = (long) ((1.0 - tokens) / rate() * 1_000_000_000L);
					available.awaitNanos(Math.max(waitNanos, 1_000_000L));
				}
			}
			finally {
				lock.unlock();
			}
		}

		/** 按经过时间补充令牌（上限 CAPACITY）。 */
		private void refill() {
			long now = System.nanoTime();
			long elapsed = now - lastRefillNanos;
			if (elapsed > 0) {
				tokens = Math.min(CAPACITY, tokens + elapsed / 1_000_000_000.0 * rate());
				lastRefillNanos = now;
			}
		}

		/** 当前限速（每秒令牌数），非法值回退默认。 */
		private int rate() {
			int r = rateSupplier.getAsInt();
			return r > 0 ? r : TtsProviderDefinition.DEFAULT_RATE_LIMIT_PER_SECOND;
		}

	}

	/**
	 * 获取并发合成许可（阻塞等待直到活跃合成数低于上限）。
	 * <p>
	 * 上限动态读取 {@link TtsSettings#maxConcurrentSynthesisOrDefault()}，配置 reload 后即时生效。
	 * </p>
	 * @return true=已获取许可；false=等待期间被中断（调用方应通知失败）
	 */
	private boolean acquireLimit() {
		limitLock.lock();
		try {
			while (activeSynthesis >= maxConcurrentSynthesis()) {
				try {
					limitAvailable.await();
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					return false;
				}
			}
			activeSynthesis++;
			return true;
		}
		finally {
			limitLock.unlock();
		}
	}

	/** 释放一个并发合成许可，唤醒一个等待的虚拟线程 */
	private void releaseLimit() {
		limitLock.lock();
		try {
			activeSynthesis--;
			limitAvailable.signal();
		}
		finally {
			limitLock.unlock();
		}
	}

	/** 当前并发合成上限：从全局 TTS 配置读取，未配置时用 {@link TtsSettings} 默认值 */
	private int maxConcurrentSynthesis() {
		TtsSettings settings = providerRegistry.currentSettings();
		return settings == null ? TtsSettings.DEFAULT_MAX_CONCURRENT_SYNTHESIS
				: settings.maxConcurrentSynthesisOrDefault();
	}

	@Override
	public String audioFormat() {
		TtsProvider provider = providerRegistry.getDefaultProvider();
		if (provider == null) {
			return null;
		}
		return provider.audioFormat(providerRegistry.getDefaultModelKey());
	}

	/**
	 * 实际合成逻辑（运行在虚拟线程池中）。
	 */
	private void doSynthesize(TtsSegmentRequest request, TtsCallback callback) {
		SegmentId segmentId = request.segmentId();
		// 查询本段 in-flight 句柄（synthesize 已注册），取消时据此识别取消分支
		InFlightSynthesis inflight = inFlight.get(segmentId);
		try {
			TtsProvider provider = providerRegistry.getDefaultProvider();
			if (provider == null) {
				throw new IllegalStateException("未找到可用的 TTS provider，请先在 TTS 配置中添加");
			}
			String modelKey = providerRegistry.getDefaultModelKey();
			// 合成产出的真实音频格式（扩展名无前缀），落盘与时长估算均按此格式
			String format = provider.audioFormat(modelKey);

			// 从 request 显式获取合成上下文（workspace/session/turn/step，用于音频落盘路径）
			TtsSynthesisContext ctx = request.context();

			Path cwd = workspaceCwdResolver.cwdOf(ctx.workspaceId());
			Path audioRoot = WorkspaceLayout.ttsAudioDir(cwd, ctx.sessionId(), ctx.parentSessionId());

			// 累加所有音频 chunk，合成完成后一次性写入磁盘
			ByteArrayOutputStream audioAccumulator = new ByteArrayOutputStream(4096);

			provider.synthesize(new TtsSynthesisRequest(request.text()), modelKey, new TtsAudioConsumer() {
				@Override
				public void onChunk(byte[] audioData) {
					if (audioData != null && audioData.length > 0) {
						try {
							audioAccumulator.write(audioData);
						}
						catch (Exception e) {
							log.warn("[TTS] 音频 chunk 累加失败 | segmentId={} | error={}", segmentId, e.getMessage());
						}
						// 同时转发 live delta 事件（前端低延迟播放）
						callback.onAudioDelta(segmentId, audioData);
					}
				}

				@Override
				public void onComplete() {
					try {
						byte[] audioBytes = audioAccumulator.toByteArray();
						if (audioBytes.length == 0) {
							callback.onAudioFailed(segmentId,
									new ErrorInfo("TTS 返回空音频", "tts_empty_audio", null, false));
							return;
						}
						// 写音频文件 + 生成 audioRef（扩展名按 provider 真实 format，不写死 mp3）
						String audioRef = writeAudioFile(audioRoot, ctx, segmentId, audioBytes, format);
						// 估算音频时长（集中到 AudioDurationEstimator：wav/aiff 解析文件头精确计算，mp3
						// 按码率粗略估算）
						long durationMs = AudioDurationEstimator.estimateDurationMs(audioBytes, format);
						TtsSegmentMeta meta = new TtsSegmentMeta(segmentId, request.text(), audioRef, durationMs);
						callback.onAudioEnd(segmentId, meta);
					}
					catch (Exception e) {
						log.error("[TTS] 合成完成阶段异常 | segmentId={} | error={}", segmentId, e.getMessage(), e);
						callback.onAudioFailed(segmentId,
								new ErrorInfo("TTS 合成完成异常: " + e.getMessage(), "tts_synthesis_failed", null, false));
					}
				}

				@Override
				public void onError(Throwable error) {
					log.error("[TTS] provider 回调异常 | segmentId={} | error={}", segmentId, error.getMessage(), error);
					callback.onAudioFailed(segmentId,
							new ErrorInfo("TTS 合成失败: " + error.getMessage(), "tts_synthesis_failed", null, false));
				}
			});
		}
		catch (Exception e) {
			// 被取消（用户打断）时 provider 抛 InterruptedException，产出取消错误码而非通用合成失败
			if ((inflight != null && inflight.isCancelled()) || Thread.currentThread().isInterrupted()) {
				log.info("[TTS] 合成被取消 | segmentId={}", segmentId);
				callback.onAudioFailed(segmentId,
						new ErrorInfo("TTS 合成被取消（用户打断）", TtsRequester.CANCELLED_ERROR_CODE, null, false));
				return;
			}
			log.error("[TTS] 合成发起异常 | segmentId={} | error={}", segmentId, e.getMessage(), e);
			callback.onAudioFailed(segmentId,
					new ErrorInfo("TTS 合成发起失败: " + e.getMessage(), "tts_synthesis_failed", null, false));
		}
	}

	/**
	 * 将累加的音频字节写入 &lt;sessionDir&gt;/tts-audio/{turnId}/{stepId}/seg_{segmentId}.{format}，
	 * 返回 audioRef（相对会话 tts-audio 目录的路径）。
	 * @param format 音频格式（扩展名无前缀，如 mp3/wav/aiff），由 provider 决定，不写死 mp3
	 */
	private String writeAudioFile(Path audioRoot, TtsSynthesisContext ctx, SegmentId segmentId, byte[] audioBytes,
			String format) throws Exception {
		// audioPathPrefix() 返回 "{turn}/{step}"（会话目录已物理隔离），resolve 后得到
		// tts-audio/{turn}/{step}
		Path segDir = audioRoot.resolve(ctx.audioPathPrefix());
		Files.createDirectories(segDir);
		// SegmentId.value() 为 int 序号，拼接 "seg_" 前缀生成音频文件名（对齐 seg_{segmentId}.{format} 约定）
		String fileName = "seg_" + segmentId.value() + "." + format;
		Path audioFile = segDir.resolve(fileName);
		Files.write(audioFile, audioBytes);
		// audioRef = 相对会话 tts-audio 目录的路径（对齐设计文档 12.8）
		Path relative = audioRoot.relativize(audioFile);
		return relative.toString().replace('\\', '/');
	}

}
