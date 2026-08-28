package com.yuemo.ai.chat.infrastructure.asr.provider.volcengine;

import java.util.Map;

import com.yuemo.ai.chat.domain.model.configuration.AsrDefaultModel;
import com.yuemo.ai.chat.domain.model.configuration.AsrProviderDefinition;
import com.yuemo.ai.chat.domain.model.configuration.AsrSettings;
import com.yuemo.ai.chat.domain.model.configuration.TtsModelDefinition;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.asr.AsrEventListener;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamGateway;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamSession;
import com.yuemo.ai.chat.infrastructure.asr.provider.volcengine.VolcengineV3WsClient.VolcengineAsrCallback;
import com.yuemo.ai.chat.infrastructure.asr.registry.AsrProviderRegistry;
import com.yuemo.ai.chat.infrastructure.util.ProviderParamUtils;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 火山引擎 v3 双向流式 ASR 网关 —— 实现 {@link AsrStreamGateway} 端口，供后端 WebSocket 端点转发前端音频分片到 火山 v3。
 * <p>
 * 与 {@link VolcengineAsrStreamProvider#transcribe}（整段音频投递）不同，本网关按"一次 utterance"打开一条 火山 v3
 * 会话（{@link AsrStreamSession}），调用方（WS 端点）可逐帧 {@link AsrStreamSession#sendAudio} 推音频、 在闭嘴时
 * {@link AsrStreamSession#sendAudioEnd} 发负包触发最终结果，并把 partial/final/error 桥接给
 * {@link AsrEventListener}。
 * </p>
 * <p>
 * <b>鉴权配置</b>：apiKey（X-Api-Key，新版控制台获取）在 Provider 级 {@code apiKey}，
 * resourceId（X-Api-Resource-Id）在 Model 级 {@code params.resourceId}。
 * </p>
 */
@Slf4j
@Component
public class VolcengineAsrStreamGateway implements AsrStreamGateway {

	/** 火山引擎 provider type 标识 */
	private static final String TYPE_VOLCENGINE = "volcengine";

	/** Model 级 params 中 resourceId 的 key */
	private static final String PARAM_RESOURCE_ID = "resourceId";

	/**
	 * 音频格式元数据（format/rate/bits/channel）硬编码，不从用户配置读取： 流式链路前端固定推送裸 PCM s16le 16kHz 单声道（VAD
	 * onFrameProcessed → floatToPCM16）， 声明格式由前端代码决定，用户配置 format（如 mp3）只会造成声明与实际不符 →
	 * 火山零识别。
	 */
	private static final String STREAM_FORMAT = "pcm";

	/** 火山 v3 采样率固定 16000 */
	private static final int DEFAULT_RATE = 16000;

	/** 采样位数固定 16 */
	private static final int DEFAULT_BITS = 16;

	/** 声道数默认单声道 */
	private static final int DEFAULT_CHANNEL = 1;

	private final AsrProviderRegistry registry;

	public VolcengineAsrStreamGateway(AsrProviderRegistry registry) {
		this.registry = registry;
	}

	@Override
	public AsrStreamSession open(String providerKey, String modelKey, AsrEventListener listener) {
		String resolvedProviderKey = resolveProviderKey(providerKey);
		AsrProviderDefinition definition = loadDefinition(resolvedProviderKey);
		String resolvedModelKey = registry.resolveModelKey(resolvedProviderKey, modelKey);
		TtsModelDefinition modelDef = ProviderParamUtils.resolveModel(definition.models(), resolvedModelKey);
		if (modelDef == null) {
			throw new IllegalStateException("未找到 ASR 模型: " + resolvedModelKey + "，请先在 provider 下添加模型");
		}

		Map<String, Object> params = modelDef.params();
		String resourceId = ProviderParamUtils.getParamString(params, PARAM_RESOURCE_ID, "");

		VolcengineV3WsClient client = new VolcengineV3WsClient(definition.effectiveWsUrl(), definition.apiKey(),
				resourceId, STREAM_FORMAT, DEFAULT_RATE, DEFAULT_BITS, DEFAULT_CHANNEL, new VolcengineAsrCallback() {
					@Override
					public void onPartial(String partialText) {
						listener.onPartial(partialText);
					}

					@Override
					public void onFinal(String finalText) {
						listener.onFinal(finalText);
					}

					@Override
					public void onError(ErrorInfo error) {
						listener.onError(error);
					}
				});
		client.connect();
		log.debug("[火山V3] 双向流式会话已建立: providerKey={}, modelKey={}", resolvedProviderKey, resolvedModelKey);
		return new VolcengineStreamSession(client);
	}

	/** 解析 provider key：优先用入参，为空时取 defaultModel.provider。 */
	private String resolveProviderKey(String providerKey) {
		if (providerKey != null && !providerKey.isBlank()) {
			return providerKey;
		}
		AsrSettings settings = registry.currentSettings();
		AsrDefaultModel defaultModel = settings == null ? null : settings.defaultModel();
		return defaultModel == null ? null : defaultModel.provider();
	}

	/** 加载并校验 provider 定义为火山 v3（含鉴权配置）。 */
	private AsrProviderDefinition loadDefinition(String providerKey) {
		AsrSettings settings = registry.currentSettings();
		if (settings == null || settings.providers() == null || settings.providers().isEmpty()) {
			throw new IllegalStateException("未配置任何 ASR provider，请先在 ASR 配置中添加");
		}
		AsrProviderDefinition definition = settings.providers().get(providerKey);
		if (definition == null) {
			throw new IllegalStateException("指定的 ASR provider 不存在: " + providerKey);
		}
		if (!TYPE_VOLCENGINE.equals(definition.type())) {
			throw new IllegalStateException("火山 v3 双向流式仅适用于火山引擎 provider，当前 provider 类型: " + definition.type());
		}
		if (!definition.hasApiKey()) {
			throw new IllegalStateException("火山引擎 API Key 未配置");
		}
		return definition;
	}

	/** 包一层火山客户端为 {@link AsrStreamSession}。 */
	private record VolcengineStreamSession(VolcengineV3WsClient client) implements AsrStreamSession {

		@Override
		public void sendAudio(byte[] chunk) {
			client.sendAudio(chunk);
		}

		@Override
		public void sendAudioEnd() {
			client.sendAudioEnd();
		}

		@Override
		public void close() {
			client.close();
		}
	}

}