package com.yuemo.ai.chat.domain.port.gateway;

import java.util.concurrent.CompletableFuture;

/**
 * chatStream 调用句柄 —— 持有完成信号与中断能力。
 * <p>
 * {@code SessionEventGateway.chatStream} 返回本句柄，调用方据 {@link #completion()} 感知流结束 （正常完成时
 * future 完成 null 值，异常完成时 future 异常完成并携带失败原因）， 据 {@link #cancel()} 中断 LLM 调用并释放上游资源。cancel
 * 幂等，多次调用无副作用。
 * </p>
 * <p>
 * 选 final class 而非 record：record 自动生成的 {@code cancel()} accessor 与本类新增的便捷方法签名冲突， 故使用
 * final class 显式定义方法。
 * </p>
 *
 * @author yuemo
 */
public final class ChatStreamHandle {

	private final CompletableFuture<Void> completion;

	private final Runnable cancel;

	/**
	 * 构造句柄。
	 * @param completion 完成信号（null 表示正常结束，异常表示 LLM 流失败）
	 * @param cancel 中断回调（幂等，多次调用无副作用）
	 */
	public ChatStreamHandle(CompletableFuture<Void> completion, Runnable cancel) {
		this.completion = completion;
		this.cancel = cancel;
	}

	/** 完成信号 future（调用方通过 whenComplete 等挂载后续逻辑） */
	public CompletableFuture<Void> completion() {
		return completion;
	}

	/** 中断 LLM 调用并释放上游资源（幂等） */
	public void cancel() {
		cancel.run();
	}

}
