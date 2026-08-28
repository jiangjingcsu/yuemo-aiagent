package com.yuemo.ai.chat.infrastructure.asr.stream;

import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.audio.AudioRef;
import com.yuemo.ai.chat.domain.model.configuration.AsrProviderDefinition;
import com.yuemo.ai.chat.domain.model.configuration.TtsModelDefinition;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.storage.StorageRef;
import com.yuemo.ai.chat.domain.port.asr.AsrRequest;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamCallback;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamHandle;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamProvider;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;
import com.yuemo.ai.chat.infrastructure.asr.provider.dashscope.DashScopeAsrClient;
import com.yuemo.ai.chat.infrastructure.asr.provider.dashscope.DashScopeAsrClientOptions;
import com.yuemo.ai.chat.infrastructure.asr.provider.dashscope.DashScopeAsrOptions;
import com.yuemo.ai.chat.infrastructure.util.ProviderParamUtils;

import lombok.extern.slf4j.Slf4j;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

/**
 * 阿里云 DashScope 流式 ASR Provider 实现（语音模式专用）。
 * <p>
 * 复用 {@link DashScopeAsrClient#stream(ByteBuffer, DashScopeAsrOptions)} 一次性 API，但<b>不
 * blockLast</b>，而是订阅 Flux 拿增量结果推 partial 回调，实现流式增量识别。
 * </p>
 * <p>
 * <b>partial 全量替换语义</b>：stream 返回的每个 emit 是识别文本片段，累积后作为 partial 全量推送。 对齐设计文档 7.3 节——前端展示
 * partial 时直接替换文本框内容，比拼接 delta 更简单。
 * </p>
 * <p>
 * <b>取消能力</b>：{@code disposable.dispose()} 取消 Flux 订阅，关闭 WebSocket。
 * </p>
 */
@Slf4j
public class DashScopeAsrStreamProvider implements AsrStreamProvider {

	/** params Map 中 DashScope ASR 模型参数的 key */
	private static final String PARAM_MODEL = "model";

	private static final String PARAM_FORMAT = "format";

	private static final String PARAM_SAMPLE_RATE = "sampleRate";

	/** 转录结果为空错误码 */
	private static final String EMPTY_RESULT_CODE = "asr_empty_result";

	/** 转录流失败错误码 */
	private static final String STREAM_FAILED_CODE = "asr_stream_failed";

	private final AsrProviderDefinition def;

	private final ObjectStoragePort storage;

	public DashScopeAsrStreamProvider(AsrProviderDefinition def, ObjectStoragePort storage) {
		this.def = def;
		this.storage = storage;
	}

	@Override
	public AsrStreamHandle transcribe(AsrRequest request, String modelKey, AsrStreamCallback callback) {
		if (!def.hasApiKey()) {
			throw new IllegalStateException("DashScope API Key 未配置");
		}
		TtsModelDefinition modelDef = ProviderParamUtils.resolveModel(def.models(), modelKey);
		if (modelDef == null) {
			throw new IllegalStateException("未找到 ASR 模型: " + modelKey + "，请先在 provider 下添加模型");
		}

		byte[] audioData = resolveAudioBytes(request);
		ByteBuffer binaryData = ByteBuffer.wrap(audioData);
		DashScopeAsrOptions options = buildOptions(modelDef);
		DashScopeAsrClient api = buildApi();

		Flux<String> resultFlux = api.stream(binaryData, options);
		// 累积语义：每个 emit 是识别文本片段，累积后作为 partial 全量推送
		StringBuilder accumulated = new StringBuilder();
		Disposable disposable = resultFlux.doOnNext(text -> {
			accumulated.append(text);
			try {
				callback.onPartial(accumulated.toString());
			}
			catch (Exception e) {
				log.warn("[ASR] partial 回调异常: {}", e.getMessage(), e);
			}
		}).doOnComplete(() -> {
			String finalText = accumulated.toString();
			if (finalText.isBlank()) {
				callback.onFailed(new ErrorInfo("ASR 转录结果为空，音频可能无有效语音内容", EMPTY_RESULT_CODE, null, false));
			}
			else {
				callback.onFinal(finalText);
			}
		}).doOnError(e -> {
			log.warn("[ASR] 转录失败: {}", e.getMessage(), e);
			try {
				callback.onFailed(new ErrorInfo("ASR 转录失败: " + e.getMessage(), STREAM_FAILED_CODE, null, true));
			}
			catch (Exception ex) {
				log.warn("[ASR] failed 回调异常: {}", ex.getMessage(), ex);
			}
		}).subscribe();

		return new AsrStreamHandle(disposable::dispose);
	}

	/** 解析音频字节：base64 模式直接解码，url 模式走对象存储。 */
	private byte[] resolveAudioBytes(AsrRequest request) {
		if (request.audioBase64() != null && !request.audioBase64().isBlank()) {
			return Base64.getDecoder().decode(request.audioBase64());
		}
		return storage.loadBytes(toStorageRef(request.audioRef()));
	}

	/** 从模型定义的 params 构建转录选项（对齐 DashScopeAsrProvider）。 */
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
		options.setPunctuationPredictionEnabled(true);
		options.setTranscriptionEnabled(true);
		return options;
	}

	/** 构建 WebSocket API 客户端。 */
	private DashScopeAsrClient buildApi() {
		// baseUrl 留空时由领域模型按 type 使用默认 WebSocket 端点（AsrProviderDefinition.effectiveWsUrl）
		String wsUrl = def.effectiveWsUrl();
		DashScopeAsrClientOptions clientOptions = DashScopeAsrClientOptions.builder()
			.url(wsUrl)
			.apiKey(def.apiKey())
			.build();
		return DashScopeAsrClient.builder().options(clientOptions).build();
	}

	/** AudioRef → StorageRef 适配转换。 */
	private static StorageRef toStorageRef(AudioRef ref) {
		return new StorageRef(ref.objectKey(), ref.publicUrl());
	}

}