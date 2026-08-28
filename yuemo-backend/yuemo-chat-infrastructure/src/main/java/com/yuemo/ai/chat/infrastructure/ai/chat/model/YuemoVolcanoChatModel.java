package com.yuemo.ai.chat.infrastructure.ai.chat.model;

import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientAsync;
import com.openai.models.chat.completions.ChatCompletionChunk.Choice.Delta.ToolCall;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.util.StringUtils;

/**
 * 火山引擎专用 Chat Model —— 继承 {@link YuemoOpenAiChatModel}，仅覆写工具调用合并判定。
 * <p>
 * <b>为什么需要它</b>：火山引擎流式端点的<b>多工具调用续写 chunk</b> 与 OpenAI 协议不一致——续写 chunk 携带 <b>空字符串</b>
 * id/name（而非 OpenAI 的缺省 id）。父类 {@link YuemoOpenAiChatModel#isDistinctToolCall} 按
 * {@code id().isPresent()} 判断，空字符串 {@code isPresent()} 恒为 true，会把一个调用的续写误判为多个独立新调用， 产生空
 * id/空 name 的畸形 ToolCall，进而导致 {@code ToolCallId.of("")} 抛出「工具调用 ID 不能为空」。
 * </p>
 * <p>
 * <b>官方 DeepSeek 无此问题</b>：官方 DeepSeek 与 OpenAI 一致（续写 chunk 不携带 id），故正常走
 * {@link YuemoOpenAiChatModel} 即可。本类仅用于火山引擎（settings.json 中 apiFormat=volcano）。
 * </p>
 * <p>
 * <b>如何启用</b>：在 {@code ~/.yuemoagent/settings.json} 中把目标 provider 的 apiFormat 配为
 * {@code "volcano"}，由 {@link com.yuemo.ai.chat.infrastructure.ai.chat.ChatModelRegistry}
 * 分发到本类。
 * </p>
 */
public class YuemoVolcanoChatModel extends YuemoOpenAiChatModel {

	protected YuemoVolcanoChatModel(OpenAIClient openAiClient, OpenAIClientAsync openAiClientAsync,
			OpenAiChatOptions options, ObservationRegistry observationRegistry, ToolCallingManager toolCallingManager) {
		super(openAiClient, openAiClientAsync, options, observationRegistry, toolCallingManager);
	}

	/**
	 * 火山引擎续写 chunk 携带空字符串 id，按 {@code hasText} 判断：只有非空 id 才算新调用，空串视为对上一个调用的续写。
	 */
	@Override
	protected boolean isDistinctToolCall(ToolCall toolCall) {
		return StringUtils.hasText(toolCall.id().orElse(null));
	}

	public static Builder builder() {
		return new Builder();
	}

	/**
	 * 火山模型 Builder：复用父类 Builder 的 client 装配逻辑，覆写 {@link #createInstance} 返回本类实例。
	 */
	public static class Builder extends YuemoOpenAiChatModel.Builder {

		@Override
		protected YuemoVolcanoChatModel createInstance(OpenAIClient openAiClient, OpenAIClientAsync openAiClientAsync,
				OpenAiChatOptions options, ObservationRegistry observationRegistry,
				ToolCallingManager toolCallingManager) {
			return new YuemoVolcanoChatModel(openAiClient, openAiClientAsync, options, observationRegistry,
					toolCallingManager);
		}

	}

}