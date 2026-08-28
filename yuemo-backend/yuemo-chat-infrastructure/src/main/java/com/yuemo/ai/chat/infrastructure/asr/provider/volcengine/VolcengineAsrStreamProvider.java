package com.yuemo.ai.chat.infrastructure.asr.provider.volcengine;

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
import com.yuemo.ai.chat.infrastructure.asr.provider.volcengine.VolcengineV3WsClient.VolcengineAsrCallback;
import com.yuemo.ai.chat.infrastructure.util.ProviderParamUtils;

import lombok.extern.slf4j.Slf4j;

/**
 * 火山引擎 ASR v3 流式 Provider 实现（语音模式专用，走 WebSocket v3 协议）。
 * <p>
 * 复用 {@link VolcengineV3WsClient} 二进制协议：建连后发 full client request，将完整音频分块 （约 200ms/包）推为
 * audio only request，最后发负包触发最终结果，把 partial/final 转发给 {@link AsrStreamCallback}。
 * </p>
 * <p>
 * <b>鉴权配置</b>：apiKey（X-Api-Key，新版控制台获取）在 Provider 级 {@code apiKey}，
 * resourceId（X-Api-Resource-Id）在 Model 级 {@code params.resourceId}。
 * </p>
 */
@Slf4j
public class VolcengineAsrStreamProvider implements AsrStreamProvider {

	/**
	 * 音频格式元数据（format/rate/bits/channel）硬编码，不从用户配置读取： 批式链路前端固定上传 WAV 容器（vad-web
	 * utils.encodeWAV，RIFF 头 + 16kHz 16bit 单声道 PCM）， 声明格式由前端代码决定，用户配置 format 只会造成声明与实际不符。
	 */
	private static final String BATCH_FORMAT = "wav";

	/** 火山 v3 采样率固定 16000 */
	private static final int DEFAULT_RATE = 16000;

	/** 采样位数固定 16 */
	private static final int DEFAULT_BITS = 16;

	/** 声道数默认单声道 */
	private static final int DEFAULT_CHANNEL = 1;

	/** 每包音频字节数：200ms @16k 16bit mono = 16000*2*0.2 */
	private static final int CHUNK_BYTES = 6400;

	/** Model 级 params 中 resourceId 的 key */
	private static final String PARAM_RESOURCE_ID = "resourceId";

	private final AsrProviderDefinition def;

	private final ObjectStoragePort storage;

	/** 客户端实例（供句柄 cancel 关闭） */
	private volatile VolcengineV3WsClient activeClient;

	public VolcengineAsrStreamProvider(AsrProviderDefinition def, ObjectStoragePort storage) {
		this.def = def;
		this.storage = storage;
	}

	@Override
	public AsrStreamHandle transcribe(AsrRequest request, String modelKey, AsrStreamCallback callback) {
		if (!def.hasApiKey()) {
			throw new IllegalStateException("火山引擎 API Key 未配置");
		}
		TtsModelDefinition modelDef = ProviderParamUtils.resolveModel(def.models(), modelKey);
		if (modelDef == null) {
			throw new IllegalStateException("未找到 ASR 模型: " + modelKey + "，请先在 provider 下添加模型");
		}

		byte[] audioData;
		try {
			audioData = resolveAudioBytes(request);
		}
		catch (Exception e) {
			callback.onFailed(new ErrorInfo("读取音频数据失败: " + e.getMessage(), "asr_stream_failed", null, true));
			return AsrStreamHandle.NO_OP;
		}
		// 诊断日志：确认音频数据长度与来源（base64/url），用于排查"60s 无响应"类问题
		log.info("[火山ASR] 开始转写 | audioBytes={} | source={} | modelKey={}", audioData.length,
				request.audioBase64() != null ? "base64" : "url", modelKey);

		VolcengineV3WsClient client = buildClient(modelDef, callback);
		activeClient = client;
		client.connect();
		pushAudio(client, audioData);
		client.sendAudioEnd();
		log.info("[火山ASR] 音频推送完成，已发负包，等待服务端响应");
		return new AsrStreamHandle(() -> {
			VolcengineV3WsClient c = activeClient;
			if (c != null) {
				c.close();
			}
		});
	}

	/** 建连后分块推送音频，每块约 200ms。 */
	private void pushAudio(VolcengineV3WsClient client, byte[] audio) {
		for (int offset = 0; offset < audio.length;) {
			int len = Math.min(CHUNK_BYTES, audio.length - offset);
			byte[] chunk = new byte[len];
			System.arraycopy(audio, offset, chunk, 0, len);
			client.sendAudio(chunk);
			offset += len;
		}
	}

	/** 解析音频字节：base64 直接解码，url 走对象存储。 */
	private byte[] resolveAudioBytes(AsrRequest request) {
		if (request.audioBase64() != null && !request.audioBase64().isBlank()) {
			return Base64.getDecoder().decode(request.audioBase64());
		}
		StorageRef storageRef = toStorageRef(request.audioRef());
		return storage.loadBytes(storageRef);
	}

	/** 构建火山 v3 客户端（鉴权来自配置，音频元数据硬编码为前端实际投递的 WAV）。 */
	private VolcengineV3WsClient buildClient(TtsModelDefinition modelDef, AsrStreamCallback callback) {
		Map<String, Object> params = modelDef.params();
		String resourceId = ProviderParamUtils.getParamString(params, PARAM_RESOURCE_ID, "");

		return new VolcengineV3WsClient(def.effectiveWsUrl(), def.apiKey(), resourceId, BATCH_FORMAT, DEFAULT_RATE,
				DEFAULT_BITS, DEFAULT_CHANNEL, new VolcengineAsrCallback() {
					@Override
					public void onPartial(String partialText) {
						callback.onPartial(partialText);
					}

					@Override
					public void onFinal(String finalText) {
						if (finalText.isBlank()) {
							callback.onFailed(new ErrorInfo("ASR 转录结果为空，音频可能无有效语音内容", "asr_empty_result", null, false));
							return;
						}
						callback.onFinal(finalText);
					}

					@Override
					public void onError(ErrorInfo error) {
						callback.onFailed(error);
					}
				});
	}

	/** AudioRef → StorageRef 适配转换。 */
	private static StorageRef toStorageRef(AudioRef ref) {
		return new StorageRef(ref.objectKey(), ref.publicUrl());
	}

}