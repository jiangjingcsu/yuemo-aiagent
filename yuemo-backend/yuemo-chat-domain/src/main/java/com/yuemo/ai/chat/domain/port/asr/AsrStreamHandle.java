package com.yuemo.ai.chat.domain.port.asr;

import java.util.Objects;

/**
 * 流式 ASR 句柄。
 * <p>
 * {@link AsrStreamProvider#transcribe} 启动异步转写后立即返回，调用方（Orchestrator）持有句柄，
 * 在打断（TRANSCRIBING 阶段）时调用 {@link #cancel()} 取消转写。
 * </p>
 */
public record AsrStreamHandle(Runnable canceller) {

	public AsrStreamHandle {
		Objects.requireNonNull(canceller, "canceller 不能为空");
	}

	/** 取消转写（幂等）。 */
	public void cancel() {
		canceller.run();
	}

	/** NoOp 句柄（取消无操作，用于不支持取消的降级实现兜底）。 */
	public static final AsrStreamHandle NO_OP = new AsrStreamHandle(() -> {
		// noop：不支持取消的降级实现
	});

}