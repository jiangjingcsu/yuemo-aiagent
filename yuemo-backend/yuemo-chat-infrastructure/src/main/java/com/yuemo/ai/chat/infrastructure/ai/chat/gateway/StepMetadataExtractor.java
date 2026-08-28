package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import java.util.Map;

import com.yuemo.ai.chat.domain.constants.UsageMetadataKeys;
import com.yuemo.ai.chat.domain.model.session.usage.Cost;
import com.yuemo.ai.chat.domain.model.session.usage.FinishReason;
import com.yuemo.ai.chat.domain.model.session.usage.TokenUsage;

import com.openai.models.completions.CompletionUsage;
import com.openai.models.completions.CompletionUsage.CompletionTokensDetails;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;

/**
 * 从聚合后的 {@link ChatClientResponse} 提取 step 级元数据（finishReason/usage）。
 * <p>
 * 用于 {@link YuemoToolCallingAdvisor#doAfterStream} 推送
 * {@link com.yuemo.ai.chat.domain.model.event.StepEnded} 时，从聚合 response（而非逐 chunk） 提取该
 * step 的 usage 与 finishReason。与 {@link ChatResponseProcessor.StepMetadata} 的区别：后者在流式过程中逐
 * chunk 累积，本类一次性从聚合 response 读取。
 * </p>
 *
 * @param finish 结束原因
 * @param cost 费用，可 null（当前不计算实际费用）
 * @param tokens Token 用量，可 null
 */
public record StepMetadataExtractor(FinishReason finish, Cost cost, TokenUsage tokens) {

	/** 从聚合 ChatClientResponse 提取 finishReason 与 usage */
	public static StepMetadataExtractor from(ChatClientResponse response) {
		if (response == null || response.chatResponse() == null) {
			return new StepMetadataExtractor(null, null, null);
		}
		return from(response.chatResponse());
	}

	/** 从聚合 ChatResponse 提取 finishReason 与 usage（供 ParallelToolCallingManager 使用） */
	public static StepMetadataExtractor from(ChatResponse chatResponse) {
		if (chatResponse == null) {
			return new StepMetadataExtractor(null, null, null);
		}
		FinishReason finish = extractFinishReason(chatResponse);
		TokenUsage tokens = extractTokens(chatResponse);
		return new StepMetadataExtractor(finish, null, tokens);
	}

	private static FinishReason extractFinishReason(ChatResponse chatResponse) {
		if (chatResponse.getResult() == null) {
			return null;
		}
		String reason = chatResponse.getResult().getMetadata().getFinishReason();
		return reason != null ? FinishReason.fromApiReason(reason) : null;
	}

	private static TokenUsage extractTokens(ChatResponse chatResponse) {
		Usage usage = chatResponse.getMetadata().getUsage();
		Long inputTokens = usage.getPromptTokens().longValue();
		Long outputTokens = usage.getCompletionTokens().longValue();
		Long totalTokens = usage.getTotalTokens().longValue();
		// 流式链路经 MessageAggregator 聚合时只保留 prompt/completion/total，cache/reasoning 明细由
		// YuemoOpenAiChatModel 经消息 metadata 穿透保留，此处优先读 metadata 兜底；非流式链路 usage 明细
		// 完整，直接从 usage 读（metadata 无对应 key 时兜底为 null）
		Map<String, Object> msgMetadata = chatResponse.getResult().getOutput().getMetadata();
		Long cacheRead = firstNonNull(usage.getCacheReadInputTokens(),
				asLong(msgMetadata.get(UsageMetadataKeys.CACHE_READ)));
		Long cacheWrite = firstNonNull(usage.getCacheWriteInputTokens(),
				asLong(msgMetadata.get(UsageMetadataKeys.CACHE_WRITE)));
		Long reasoning = firstNonNull(extractReasoning(usage), asLong(msgMetadata.get(UsageMetadataKeys.REASONING)));
		return TokenUsage.estimate(inputTokens, outputTokens, totalTokens, cacheRead, cacheWrite, reasoning);
	}

	/** 取第一个非 null 值（usage 直接字段 → metadata 穿透兜底） */
	private static Long firstNonNull(Long primary, Long fallback) {
		return primary != null ? primary : fallback;
	}

	/** metadata 值转 Long（Number 直接取值，非 Number 返回 null） */
	private static Long asLong(Object value) {
		return value instanceof Number number ? number.longValue() : null;
	}

	/**
	 * 从 provider 原生 usage 提取显式推理 token。
	 * <p>
	 * OpenAI（o1 系）/ DeepSeek 均在 {@code completion_tokens_details.reasoning_tokens} 上报推理
	 * token； 第三方兼容 provider 缺失该字段（或 nativeUsage 非 {@link CompletionUsage}）时返回 null， 由
	 * {@link TokenUsage#estimate} 回退到 total 差值估算，不影响既有语义。
	 * </p>
	 * @param usage Spring AI Usage 元数据
	 * @return 推理 token 数，不可用时为 null
	 */
	private static Long extractReasoning(Usage usage) {
		if (usage.getNativeUsage() instanceof CompletionUsage nativeUsage) {
			return nativeUsage.completionTokensDetails().flatMap(CompletionTokensDetails::reasoningTokens).orElse(null);
		}
		return null;
	}

}
