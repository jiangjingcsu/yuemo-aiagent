package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepFailContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepRetryContext;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * LLM 流式调用重试 advisor：包住内层 chain（{@link SessionEventStreamAdvisor} → ChatModelStreamAdvisor），
 * 对可重试的瞬时错误（StreamReset/Timeout/NetworkError/ServerError/RateLimit）自动重试，永久错误透传。
 * <p>
 * 从 {@link org.springframework.ai.chat.client.advisor.ToolCallingAdvisor} 拆出，实现关注点分离：工具调用循环不感知重试，重试不感知工具调用。
 * 重试范围仅覆盖 LLM 流式调用（chain.nextStream 下游），不覆盖 aggregate / 工具执行（ToolCallingManager 内部逻辑）。
 * </p>
 *
 * <p>
 * <b>位置约束</b>：order = {@link AdvisorConstants#LLM_RETRY_STREAM_ADVISOR_ORDER}，介于
 * YuemoToolCallingAdvisor 与 SessionEventStreamAdvisor 之间。重试时重新订阅内层 chain，
 * {@link SessionEventStreamAdvisor#adviseStream} 会被重新调用（重建 textState/reasoningState），
 * 避免重试后 chunk 重复。
 * </p>
 *
 * <p>
 * <b>per-step 重试计数器</b>：ToolCallingAdvisor 每轮工具调用通过
 * {@code chainCopy.nextStream} 重新进入内层 → 本 advisor 的 adviseStream 被重新调用 →
 * 新建重试 Flux + 计数器从 0 开始，等价于 per-step 重试。
 * </p>
 *
 * <p>
 * <b>StepFailed 推送分工</b>（经 {@link StreamCallbacks} 回调 application 层，事件产出权归 Session 聚合根）：
 * </p>
 * <ul>
 * <li>不可重试错误：本 advisor 直接 Flux.error 透传，由 SessionEventStreamAdvisor.doOnError 调
 * {@link StreamCallbacks#onStepFail} 推 StepFailed</li>
 * <li>可重试错误但超过重试次数：SessionEventStreamAdvisor.doOnError 判断 isRetryable=true 只做 reset 不推
 * StepFailed，由本 advisor 调 {@link StreamCallbacks#onStepFail} 终结 step 后 Flux.error 透传</li>
 * </ul>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant TCA as ToolCallingAdvisor
 *     participant Retry as LlmRetryStreamAdvisor
 *     participant SEA as SessionEventStreamAdvisor
 *     participant CB as StreamCallbacks
 *     participant Model as ChatModelStreamAdvisor
 *
 *     TCA->>Retry: chainCopy.nextStream
 *     Retry->>SEA: chain.nextStream
 *     SEA->>Model: chatModel.stream
 *     alt chunk 超时 / 可重试错误
 *         Model-->>SEA: onError
 *         SEA->>SEA: doOnError: isRetryable → reset（不推 StepFailed）
 *         SEA-->>Retry: onError 透传
 *         Retry->>CB: onStepRetry(StepRetryContext)
 *         Retry->>Retry: 指数退避
 *         Retry->>SEA: 重新 chain.nextStream（状态重置）
 *     else 可重试但超过重试次数
 *         Model-->>SEA: onError
 *         SEA->>SEA: doOnError: isRetryable → reset（不推 StepFailed）
 *         SEA-->>Retry: onError 透传
 *         Retry->>CB: onStepFail(StepFailContext)
 *         Retry-->>TCA: Flux.error 透传
 *     else 不可重试错误
 *         Model-->>SEA: onError
 *         SEA->>CB: onStepFail(StepFailContext)
 *         SEA-->>Retry: onError 透传
 *         Retry-->>TCA: Flux.error 透传
 *     else 正常完成
 *         Model-->>SEA: chunk 流
 *         SEA-->>Retry: 透传
 *         Retry-->>TCA: 透传
 *     end
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class LlmRetryStreamAdvisor implements StreamAdvisor {

	/**
	 * SSE chunk 间隔超时（秒），来自
	 * {@code BusinessConfigPort.current().chat().llmHttp().chunkTimeoutSeconds()}。
	 * <p>
	 * 0 表示不超时。正值时检测流式响应中两个 chunk 之间的最大空闲间隔，首 token 等待也被覆盖。 触发的 TimeoutException 由
	 * {@link LlmStreamErrorClassifier} 归到 timeout 错误码（可重试）。
	 * </p>
	 * <p>
	 * <b>volatile</b>：运行时可由 {@code ChatConfigChangedEvent} 监听器调用
	 * {@link #updateChunkTimeoutSecond(long)} 更新。
	 * </p>
	 */
	private volatile long chunkTimeoutSecond;

	/**
	 * 最大重试次数（每个 step 独立计数）。仅对可重试的瞬时错误生效，永久错误不重试。 重试成功后计数随 Flux 完成自动释放。
	 */
	private volatile int maxRetryAttempts;

	/** 首次退避时长（毫秒），指数退避（倍数固定为 2）：initial, initial*2, initial*4... */
	private volatile long backoffInitialMs;

	/** 单次退避上限（毫秒），避免单次重试等待过久 */
	private volatile long backoffMaxMs;

	public LlmRetryStreamAdvisor(BusinessConfigPort businessConfigPort) {
		var chat = businessConfigPort.current().chat();
		this.chunkTimeoutSecond = Math.max(0, chat.llmHttp().chunkTimeoutSeconds());
		var retry = chat.retry();
		updateRetryConfig(retry != null ? retry.maxAttempts() : 3, retry != null ? retry.backoffInitialMs() : 1000L,
				retry != null ? retry.backoffMaxMs() : 30_000L);
	}

	@Override
	public String getName() {
		return "LlmRetryStreamAdvisor";
	}

	@Override
	public int getOrder() {
		return AdvisorConstants.LLM_RETRY_STREAM_ADVISOR_ORDER;
	}

	@Override
	public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
		// 每个 step 独立的重试计数器：adviseStream 每轮被调用一次，局部变量天然 per-step 隔离
		AtomicInteger retryCount = new AtomicInteger(0);

		// chain.nextStream 会 pop Deque 且不可重入：第二次调用会 pop 到错误的 advisor。
		// 每次重试必须 chain.copy(this) 从原始不可变快照创建新 chain（含完整的内层 advisors），
		// 再 nextStream，确保 SessionEventStreamAdvisor → ChatModelStreamAdvisor 完整链被重新执行。
		Supplier<Flux<ChatClientResponse>> baseFluxSupplier = () -> Flux.defer(() -> {
			StreamAdvisorChain chainCopy = chain.copy(this);
			Flux<ChatClientResponse> flux = chainCopy.nextStream(request);
			if (this.chunkTimeoutSecond > 0) {
				flux = flux.timeout(Duration.ofSeconds(this.chunkTimeoutSecond));
			}
			return flux;
		});

		return retryableOnErrorResume(baseFluxSupplier, retryCount, request);
	}

	/**
	 * 对 baseFlux 包装可重试的 onErrorResume：可重试错误触发递归重新订阅，不可重试错误透传。
	 * <p>
	 * 递归实现。每次重试重新调用 baseFluxSupplier.get() 拿到一份新的 Flux， 由于 responseFlux 是 cold
	 * Flux（重订阅会重新发起 LLM 调用），递归 = 重新发起一次 LLM 流式调用。
	 * </p>
	 */
	private Flux<ChatClientResponse> retryableOnErrorResume(Supplier<Flux<ChatClientResponse>> baseFluxSupplier,
			AtomicInteger retryCount, ChatClientRequest request) {
		return baseFluxSupplier.get().onErrorResume(e -> {
			// 不可重试错误：直接透传，由 SessionEventStreamAdvisor.doOnError 调 callbacks.onStepFail
			if (!LlmStreamErrorClassifier.isRetryable(e)) {
				return Flux.error(e);
			}
			int attempt = retryCount.incrementAndGet();
			StreamCallbacks callbacks = AdvisorConstants.streamCallbacks(request.context());
			ErrorInfo errorInfo = LlmStreamErrorClassifier.classify(e);
			if (attempt > this.maxRetryAttempts) {
				// 超过最大重试次数：SessionEventStreamAdvisor.doOnError 判断 isRetryable=true 只做了
				// reset
				// 不调 onStepFail，故由本 advisor 调 callbacks.onStepFail 终结 step，然后透传错误
				callbacks.onStepFail(new StepFailContext(errorInfo));
				return Flux.error(e);
			}
			// 调 callbacks.onStepRetry 让 Session 聚合根产出 StepRetrying 事件给前端
			// （让前端清空已显示的 chunk + 显示重试中状态）
			callbacks.onStepRetry(new StepRetryContext(attempt, errorInfo));
			// 指数退避后递归重新订阅（重新发起 LLM 调用）
			long backoffMs = computeBackoffMs(attempt);
			return Mono.delay(Duration.ofMillis(backoffMs))
				.thenMany(retryableOnErrorResume(baseFluxSupplier, retryCount, request))
				.subscribeOn(Schedulers.boundedElastic());
		});
	}

	/**
	 * 计算第 {@code attempt} 次重试的退避时长（毫秒）。
	 * <p>
	 * 指数退避：initial * 2^(attempt-1)，并 clamp 到 maxMs。用位移避免 Math.pow 浮点开销。
	 * </p>
	 */
	private long computeBackoffMs(int attempt) {
		long delay = this.backoffInitialMs << (attempt - 1);
		return Math.min(delay, this.backoffMaxMs);
	}

	/**
	 * 运行时更新 chunk 超时阈值（由 {@code ChatConfigChangedEvent} 监听器调用）。
	 * @param newSecond 新的 chunk 超时秒数，负值会被归零（=不超时）
	 */
	public void updateChunkTimeoutSecond(long newSecond) {
		this.chunkTimeoutSecond = Math.max(0, newSecond);
	}

	/**
	 * 运行时更新 LLM 流式重试参数（由配置变更监听器调用）。
	 * @param maxAttempts 最大重试次数，&lt;=0 视为 1（不重试）
	 * @param initialMs 首次退避毫秒，&lt;=0 视为 0（立即重试）
	 * @param maxMs 单次退避上限毫秒，&lt;initialMs 时取 initialMs
	 */
	public void updateRetryConfig(int maxAttempts, long initialMs, long maxMs) {
		this.maxRetryAttempts = Math.max(1, maxAttempts);
		this.backoffInitialMs = Math.max(0, initialMs);
		this.backoffMaxMs = Math.max(this.backoffInitialMs, maxMs);
	}

}
