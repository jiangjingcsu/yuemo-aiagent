package com.yuemo.ai.chat.infrastructure.asr.stream;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.asr.AsrProvider;
import com.yuemo.ai.chat.domain.port.asr.AsrRequest;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamCallback;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamHandle;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamProvider;

import lombok.extern.slf4j.Slf4j;

/**
 * 流式 ASR 降级包装 —— 把同步 {@link AsrProvider} 包装为流式回调语义。
 * <p>
 * 供不支持流式的 provider（Volcengine HTTP / Windows System.Speech）接入语音模式： 转写完成后一次性调
 * {@code onPartial} + {@code onFinal}。
 * </p>
 * <p>
 * ponytail: cancel 无法中断同步 HTTP 调用（返回 NO_OP 句柄）。升级方向：改用 WebClient 异步调用，使 cancel 能中断。当前 v1
 * 各 provider 均为同步，属可接受天花板。
 * </p>
 */
@Slf4j
public class FallbackAsrStreamProvider implements AsrStreamProvider {

	private final AsrProvider delegate;

	public FallbackAsrStreamProvider(AsrProvider delegate) {
		this.delegate = delegate;
	}

	@Override
	public AsrStreamHandle transcribe(AsrRequest request, String modelKey, AsrStreamCallback callback) {
		// 异步执行同步转写，避免阻塞调用方（Orchestrator 的 HTTP 线程）；虚拟线程轻量，on-demand 创建即可
		Thread.ofVirtual().start(() -> {
			try {
				String text = delegate.transcribe(request, modelKey);
				callback.onPartial(text);
				callback.onFinal(text);
			}
			catch (Exception e) {
				log.warn("[ASR] 降级转写失败: {}", e.getMessage(), e);
				callback.onFailed(new ErrorInfo("ASR 转写失败: " + e.getMessage(), "asr_fallback_failed", null, true));
			}
		});
		return AsrStreamHandle.NO_OP;
	}

}