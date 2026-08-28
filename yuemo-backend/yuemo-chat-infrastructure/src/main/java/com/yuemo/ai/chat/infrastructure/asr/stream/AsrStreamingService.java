package com.yuemo.ai.chat.infrastructure.asr.stream;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.yuemo.ai.chat.domain.model.audio.AudioRef;
import com.yuemo.ai.chat.domain.model.configuration.AsrProviderDefinition;
import com.yuemo.ai.chat.domain.model.configuration.AsrSettings;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.asr.AsrRequest;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamCallback;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamHandle;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamProvider;
import com.yuemo.ai.chat.domain.port.asr.AsrTranscriber;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;
import com.yuemo.ai.chat.infrastructure.asr.registry.AsrProviderRegistry;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * ASR 转写服务 -- 实现 {@link AsrTranscriber} 端口，生产路径与测试路径的统一入口。
 * <p>
 * <b>与生产同一套机制</b>：本服务不直接调老版同步 {@code VolcengineAsrProvider}，而是复用
 * {@link AsrStreamProviderFactory} 的按 provider 类型统一分发（volcengine→新版 WS v3、dashscope→流式、
 * 其余→降级同步），与语音模式 {@code AsrStreamProvider} 链路逐字一致。测试走这里才能鉴别真实功能是否可用。
 * </p>
 * <p>
 * <b>同步桥接</b>：{@link AsrStreamProvider} 是异步回调语义，而 {@link AsrTranscriber}（REST 测试入口）要求
 * 同步返回 String，故用 {@link CountDownLatch} 阻塞等待 final/failed 回调，带超时与打断取消。
 * </p>
 * <p>
 * <b>超时兜底</b>：流式转写未在 {@link #TIMEOUT_SECONDS} 内返回 final 时主动 {@code cancel()} 并抛异常， 避免
 * REST 请求无限挂起。
 * </p>
 */
@Slf4j
@Component
public class AsrStreamingService implements AsrTranscriber {

	/** 同步桥接等待流式结果的超时上限（秒） */
	private static final long TIMEOUT_SECONDS = 60;

	private final AsrProviderRegistry providerRegistry;

	private final AsrStreamProviderFactory streamFactory;

	private final ObjectStoragePort storage;

	public AsrStreamingService(AsrProviderRegistry providerRegistry, AsrStreamProviderFactory streamFactory,
			ObjectStoragePort storage) {
		this.providerRegistry = providerRegistry;
		this.streamFactory = streamFactory;
		this.storage = storage;
	}

	@Override
	public String transcribe(AudioRef audioRef, String providerKey, String modelKey) {
		return transcribeBlocking(AsrRequest.ofRef(audioRef), providerKey, modelKey);
	}

	@Override
	public String transcribeBase64(String audioBase64, String providerKey, String modelKey) {
		return transcribeBlocking(AsrRequest.ofBase64(audioBase64), providerKey, modelKey);
	}

	/**
	 * 统一转写入口：按 provider 类型创建流式 provider，发起异步转写并同步阻塞等待结果。
	 * @param request 转录请求（url 或 base64）
	 * @param providerKey 指定 provider key；为 null 时用 defaultModel.provider
	 * @param modelKey 指定模型 key；为 null 时用 defaultModel.model
	 * @return 转录后的完整文本
	 */
	private String transcribeBlocking(AsrRequest request, String providerKey, String modelKey) {
		String resolvedProviderKey = resolveProviderKey(providerKey);
		AsrProviderDefinition definition = loadDefinition(resolvedProviderKey);
		String resolvedModelKey = providerRegistry.resolveModelKey(resolvedProviderKey, modelKey);

		// 与生产同一套分发：按 provider type 创建对应流式实现（火山→新版 WS v3）
		AsrStreamProvider provider = streamFactory.create(definition, storage);

		CountDownLatch latch = new CountDownLatch(1);
		AtomicReference<String> result = new AtomicReference<>();
		AtomicReference<ErrorInfo> error = new AtomicReference<>();

		AsrStreamHandle handle;
		try {
			handle = provider.transcribe(request, resolvedModelKey, new AsrStreamCallback() {
				@Override
				public void onPartial(String partialText) {
					// 同步桥接模式忽略 partial，仅等 final
				}

				@Override
				public void onFinal(String finalText) {
					result.set(finalText);
					latch.countDown();
				}

				@Override
				public void onFailed(ErrorInfo err) {
					error.set(err);
					latch.countDown();
				}
			});
		}
		catch (Exception e) {
			throw new IllegalStateException("ASR 转写启动失败: " + e.getMessage(), e);
		}

		boolean completed;
		try {
			completed = latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			handle.cancel();
			throw new IllegalStateException("ASR 转写被中断", e);
		}
		if (!completed) {
			handle.cancel();
			throw new IllegalStateException("ASR 转写超时（" + TIMEOUT_SECONDS + "s）未返回结果");
		}
		ErrorInfo err = error.get();
		if (err != null) {
			throw new IllegalStateException("ASR 转写失败: " + err.message());
		}
		String text = result.get();
		log.debug("[ASR] 转写完成: textLength={}", text == null ? 0 : text.length());
		return text;
	}

	/** 解析 provider key：优先用入参，为空时取 defaultModel.provider。 */
	private String resolveProviderKey(String providerKey) {
		if (providerKey != null && !providerKey.isBlank()) {
			return providerKey;
		}
		AsrSettings settings = providerRegistry.currentSettings();
		return settings == null || settings.defaultModel() == null ? null : settings.defaultModel().provider();
	}

	/** 加载并校验 provider 定义。 */
	private AsrProviderDefinition loadDefinition(String providerKey) {
		AsrSettings settings = providerRegistry.currentSettings();
		if (settings == null || settings.providers() == null || settings.providers().isEmpty()) {
			throw new IllegalStateException("未配置任何 ASR provider，请先在 ASR 配置中添加");
		}
		AsrProviderDefinition definition = settings.providers().get(providerKey);
		if (definition == null) {
			throw new IllegalStateException("指定的 ASR provider 不存在: " + providerKey);
		}
		return definition;
	}

}