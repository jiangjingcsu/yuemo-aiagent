package com.yuemo.ai.chat.infrastructure.asr.provider.dashscope;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.yuemo.ai.chat.domain.model.configuration.AsrProviderDefinition;
import com.yuemo.ai.chat.domain.model.configuration.TtsModelDefinition;
import com.yuemo.ai.chat.domain.port.asr.AsrProvider;
import com.yuemo.ai.chat.domain.port.asr.AsrRequest;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;
import com.yuemo.ai.chat.infrastructure.util.ProviderParamUtils;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

/**
 * 阿里云 DashScope ASR Provider 实现（Paraformer / Fun-ASR / Gummy 系列模型）。
 * <p>
 * 通过 DashScope WebSocket API 将音频文件转录为文字。流程：下载音频 → 二进制数据 → WebSocket
 * run-task/binary/finish-task → 收集转录结果 → 返回完整文本。
 * </p>
 * <p>
 * <b>多模型支持</b>：一个 provider 实例对应一个 {@link AsrProviderDefinition}（含多个
 * {@link TtsModelDefinition}）。{@link #transcribe} 时传入 modelKey， 从
 * {@code def.models().get(modelKey).params()} 取 {@code model/format/sample_rate}
 * 参数。modelKey 为 null 时取 provider 内第一个模型兜底。
 * </p>
 * <p>
 * <b>天花板</b>：当前使用同步 API（一次性下载完整音频后发送）， 后续可升级为 WebSocket 流式 API 以支持实时麦克风输入。
 * </p>
 */
@Slf4j
public class DashScopeAsrProvider implements AsrProvider {

	/** ASR 转录超时（等待结果的最长时间） */
	private static final Duration ASR_TIMEOUT = Duration.ofSeconds(60);

	/** params Map 中 DashScope ASR 模型参数的 key */
	private static final String PARAM_MODEL = "model";

	private static final String PARAM_FORMAT = "format";

	private static final String PARAM_SAMPLE_RATE = "sampleRate";

	private final AsrProviderDefinition def;

	private final ObjectStoragePort storage;

	public DashScopeAsrProvider(AsrProviderDefinition def, ObjectStoragePort storage) {
		this.def = def;
		this.storage = storage;
	}

	@Override
	public String transcribe(AsrRequest request, String modelKey) {
		if (!def.hasApiKey()) {
			throw new IllegalStateException("DashScope API Key 未配置");
		}

		TtsModelDefinition modelDef = resolveModel(modelKey);
		if (modelDef == null) {
			throw new IllegalStateException("未找到 ASR 模型: " + modelKey + "，请先在 provider 下添加模型");
		}

		try {
			// 1. 取音频字节：按模型 delivery 决定 base64 直接解码或 url 走对象存储
			byte[] audioData = ProviderParamUtils.loadAudioBytes(storage, request, modelDef.isBase64());
			ByteBuffer binaryData = ByteBuffer.wrap(audioData);

			// 2. 构造转录选项
			DashScopeAsrOptions options = buildOptions(modelDef);

			// 3. 创建 WebSocket API 并发送
			DashScopeAsrClient api = buildApi();
			Flux<String> resultFlux = api.stream(binaryData, options);

			// 4. 收集结果
			AtomicReference<String> result = new AtomicReference<>("");
			resultFlux.doOnNext(text -> {
				String prev = result.get();
				result.set(prev + text);
			}).blockLast(ASR_TIMEOUT);

			String transcription = result.get();
			if (transcription == null || transcription.isBlank()) {
				throw new IllegalStateException("ASR 转录结果为空，音频可能无有效语音内容");
			}
			log.info("[ASR] DashScope 转录完成: {} 字符", transcription.length());
			return transcription;
		}
		catch (IllegalStateException e) {
			throw e;
		}
		catch (Exception e) {
			throw new IllegalStateException("DashScope ASR 转录失败: " + e.getMessage(), e);
		}
	}

	/**
	 * 解析模型定义：优先按 modelKey 查找，为 null 时取第一个模型兜底。
	 */
	private TtsModelDefinition resolveModel(String modelKey) {
		return ProviderParamUtils.resolveModel(def.models(), modelKey);
	}

	/**
	 * 从模型定义的 params 构建转录选项。
	 * <p>
	 * ponytail: 使用默认 Paraformer 模型参数，用户可通过模型的 params 字段覆盖。 默认 format=pcm,
	 * sampleRate=16000 对齐 Paraformer 常用配置。
	 * </p>
	 */
	private DashScopeAsrOptions buildOptions(TtsModelDefinition modelDef) {
		Map<String, Object> params = modelDef.params();
		String model = ProviderParamUtils.getParamString(params, PARAM_MODEL, "paraformer-realtime-v2");
		String format = ProviderParamUtils.getParamString(params, PARAM_FORMAT, "pcm");
		int sampleRate = ProviderParamUtils.getParamInt(params, PARAM_SAMPLE_RATE, 16000);

		DashScopeAsrOptions options = DashScopeAsrOptions.builder()
			.model(model)
			.format(format)
			.sampleRate(sampleRate)
			.build();
		// ponytail: 默认启用标点预测，禁用翻译，对齐通用 ASR 场景
		options.setPunctuationPredictionEnabled(true);
		options.setTranscriptionEnabled(true);
		return options;
	}

	/**
	 * 构建 WebSocket API 客户端。
	 * <p>
	 * baseUrl 未配置时使用默认 DashScope WebSocket 端点.
	 * </p>
	 */
	private DashScopeAsrClient buildApi() {
		// baseUrl 留空时由领域模型按 type 使用默认 WebSocket 端点（AsrProviderDefinition.effectiveWsUrl）
		String wsUrl = def.effectiveWsUrl();
		DashScopeAsrClientOptions clientOptions = DashScopeAsrClientOptions.builder()
			.url(wsUrl)
			.apiKey(def.apiKey())
			.build();
		return DashScopeAsrClient.builder().options(clientOptions).build();
	}

}