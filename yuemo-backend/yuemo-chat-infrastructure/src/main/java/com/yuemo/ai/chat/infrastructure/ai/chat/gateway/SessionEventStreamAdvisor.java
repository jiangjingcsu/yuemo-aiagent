package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import java.util.Map;

import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepFailContext;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

import reactor.core.publisher.Flux;

/**
 * 会话事件流式 chunk 投影 StreamAdvisor —— 把 Spring AI 每一轮 LLM 调用的 chunk 流
 * 经 {@link StreamCallbacks} 转发到 application 层（MessageStreamHandler）， 由 Handler 产出
 * TextDelta/ReasoningDelta 等流式事件并编排 TTS。
 * <p>
 * <b>职责边界（重构后）</b>：本 advisor 只负责 chunk 级流式增量转发。step 边界事件
 * （StepStarted/StepEnded/StepFailed）与工具事件 drain 已移到
 * {@link YuemoToolCallingAdvisor} 的钩子（doBeforeStream 推 StepStarted，
 * doAfterStream 推 StepEnded），因为
 * {@link ToolCallingAdvisor} 的钩子有天然的 step 时机。
 * </p>
 *
 * <p>
 * <b>为什么仍需独立 advisor</b>：Spring AI 的 {@link ToolCallingAdvisor} 内部用
 * {@code ChatClientMessageAggregator} 把 chunk 流聚合，其钩子（doAfterStream）拿到的是
 * 聚合后的完整 response，无法逐 chunk 访问。而 TextDelta/ReasoningDelta 这类"逐字流式"
 * 事件必须逐 chunk 处理，故需要 order &gt; {@link ToolCallingAdvisor#DEFAULT_ORDER} 的内层
 * advisor，其 {@code adviseStream} 在「每一轮 LLM 调用」被触发一次，拿到该轮独立的 chunk 流。
 * </p>
 *
 * <p>
 * <b>advisor 位置</b>：order = {@link ToolCallingAdvisor#DEFAULT_ORDER} + 1000，落在
 * ToolCallingAdvisor 之后、ChatModelStreamAdvisor 之前。链路：
 * YuemoToolCallingAdvisor(ToolCallingAdvisor) -> <b>本 advisor</b> ->
 * ChatModelStreamAdvisor。ToolCallingAdvisor 每轮 {@code copy(this) + nextStream}
 * 会重新调用本 advisor，使其每轮各触发一次。
 * </p>
 *
 * <p>
 * <b>零依赖注入</b>：本类为无状态单例，chunk 转发通过 {@link StreamCallbacks}（从 advisor context
 * 获取），TTS 编排已由 application 层 MessageStreamHandler 内聚。 所有 per-round 状态都是
 * {@code adviseStream} 局部变量，天然按轮隔离。
 * </p>
 *
 * <p>
 * 每轮事件时序（以第 N 轮为例，step 边界事件由 YuemoToolCallingAdvisor 驱动）：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant TCA as ToolCallingAdvisor
 *     participant SEA as SessionEventStreamAdvisor
 *     participant Model as ChatModel
 *     participant CB as StreamCallbacks
 *     participant Handler as MessageStreamHandler
 *
 *     TCA->>TCA: doBeforeStream → callbacks.onStepStart → StepStarted_N
 *     TCA->>SEA: adviseStream（每轮1次）
 *     SEA->>Model: chain.nextStream
 *     loop 该轮 chunk
 *         Model-->>SEA: ChatClientResponse
 *         SEA->>CB: onTextDelta(text) / onReasoningDelta(reasoning)
 *         CB->>Handler: 产出 TextDelta/ReasoningDelta + TTS 触发判断
 *     end
 *     Model-->>SEA: 该轮 complete
 *     SEA->>CB: onReasoningComplete() 先 / onTextComplete() 后
 *     SEA-->>TCA: 透传（TCA 聚合判定是否继续工具调用）
 *     TCA->>TCA: doAfterStream → callbacks.onStepEnd → StepEnded_N
 * ```
 * @formatter:on
 *
 * <p>
 * <b>异常路径</b>：
 * </p>
 * <ul>
 * <li>可重试错误（StreamReset/Timeout/NetworkError/ServerError/RateLimit）→
 * {@link StreamCallbacks#onStreamReset()}：清空流式缓冲，不推 StepFailed， 由
 * LlmRetryStreamAdvisor 重新订阅触发重试（新 adviseStream 调用天然重建 per-round 状态）</li>
 * <li>不可重试错误（鉴权/余额不足/参数错误等）→
 * {@link StreamCallbacks#onStepFail(StepFailContext)}：终结 step， 由 application 层调
 * Session 聚合根产出 StepFailed 事件</li>
 * </ul>
 *
 * @author yuemo
 */
@Slf4j
@Component
public final class SessionEventStreamAdvisor implements StreamAdvisor {

	@Override
	public String getName() {
		return "SessionEventStreamAdvisor";
	}

	@Override
	public int getOrder() {
		return AdvisorConstants.SESSION_EVENT_STREAM_ADVISOR_ORDER;
	}

	@Override
	public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
		Map<String, Object> ctx = request.context();
		StreamCallbacks callbacks = AdvisorConstants.streamCallbacks(ctx);

		// per-round 状态隔离：adviseStream 每轮调用一次，局部变量天然 per-round 隔离；
		// 重试时 LlmRetryStreamAdvisor 重新订阅会触发新的 adviseStream 调用，天然重置。
		// 只读副作用：处理 chunk 提取 text/reasoning delta 经 callbacks 转发到 application 层，
		// 原样透传给上游 ToolCallingAdvisor（它要靠聚合后的响应判定 hasToolCalls 与构造下一轮 instructions）
		return chain.nextStream(request).doOnNext(ccr -> {
			ChatResponseProcessor.ChunkDelta delta = ChatResponseProcessor.extractDelta(ccr.chatResponse());
			// 保持与原 handleChatResponse 一致的处理顺序：先 text 后 reasoning
			// （主流思考模型先 reasoning 后 text 单向切换，同一 chunk 不会同时含两者；
			// reasoning→text 切换检测由 application 层 MessageStreamHandler 内聚）
			if (delta.hasText()) {
				callbacks.onTextDelta(delta.text());
			}
			if (delta.hasReasoning()) {
				callbacks.onReasoningDelta(delta.reasoningKey(), delta.reasoning());
			}
		}).doOnComplete(() -> {
			// LLM 输出结束：先闭合推理段，再闭合正文段，与主流思考模型的自然流序（先推理后正文）一致。
			// 落盘顺序 ReasoningEnded 先于 TextEnded：MessageStore 在 TextEnded 分支消费该 step 暂存的
			// reasoning（stepReasoning.remove+withReasoning），故必须先拿到 ReasoningEnded 才能挂接；
			// （Handler 内部判断是否曾有 delta，决定是否产出 TextEnded/ReasoningEnded）
			callbacks.onReasoningComplete();
			callbacks.onTextComplete();
		}).doOnError(e -> {
			log.error("[SESSION] step 流式调用失败: {}", e.getMessage(), e);
			// 错误分类：可重试错误由 LlmRetryStreamAdvisor 拦截后重新订阅重试；
			// 不可重试错误才是终态错误，调 callbacks.onStepFail 终结 step。
			if (LlmStreamErrorClassifier.isRetryable(e)) {
				// 可重试错误：onStreamReset 清空流式缓冲（不推 TextEnded/ReasoningEnded，
				// 避免 finalize 不完整内容），使重试后 LLM 推新 chunk 时重新创建新 textId/reasoningId。
				// 不推 StepFailed —— step 仍由 LlmRetryStreamAdvisor 重试或最终 onStepFail 终结。
				callbacks.onStreamReset();
				return;
			}
			// 不可重试错误：调 onStepFail 让 application 层调 Session 聚合根产出 StepFailed
			// 终结 step，让前端进入 error 状态。
			callbacks.onStepFail(new StepFailContext(LlmStreamErrorClassifier.classify(e)));
		});
	}

}
