package com.yuemo.ai.chat.infrastructure.event;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.yuemo.ai.chat.domain.model.session.identity.AskId;

import lombok.extern.slf4j.Slf4j;

/**
 * 询问阻塞-回复工具类。
 * <p>
 * 抽取 {@link YuemoPermissionAskCoordinator} 与 {@link YuemoUserQuestionCoordinator} 共用的「生成
 * askId + 阻塞等待 future」逻辑，消除两处 90% 重复代码。两个 Coordinator 各自维护 pendingAsks map（返回类型不同），但
 * askId 生成与 future 阻塞等待逻辑统一走本工具类。
 * </p>
 * <p>
 * ponytail: 不抽抽象基类（Java 单继承约束 + Port 接口已固定），改用静态工具方法，组合优于继承。
 * </p>
 */
@Slf4j
public final class AskAwaiter {

	private AskAwaiter() {
	}

	/** 生成 askId */
	public static AskId newAskId() {
		return AskId.create();
	}

	/**
	 * 阻塞等待 future 完成，统一处理超时/异常完成/中断。
	 * @param askId 询问 ID（用于日志定位）
	 * @param future 待等待的 future
	 * @param timeoutSeconds 超时秒数
	 * @param logPrefix 日志前缀（如 "[PERMISSION-ASK]" 或 "[USER-QUESTION]"）
	 * @param <T> 回复类型
	 * @return 用户回复
	 * @throws TimeoutException 超时
	 * @throws InterruptedException 被中断
	 */
	public static <T> T awaitReply(AskId askId, CompletableFuture<T> future, long timeoutSeconds, String logPrefix)
			throws TimeoutException, InterruptedException {
		try {
			T reply = future.get(timeoutSeconds, TimeUnit.SECONDS);
			log.info("{} 收到回复: askId={}", logPrefix, askId);
			return reply;
		}
		catch (TimeoutException e) {
			log.warn("{} 询问超时: askId={} timeout={}s", logPrefix, askId, timeoutSeconds);
			throw e;
		}
		catch (ExecutionException e) {
			log.error("{} 询问 future 异常完成: askId={}", logPrefix, askId, e);
			throw new IllegalStateException("询问 future 异常完成: " + askId, e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			log.warn("{} 询问被中断: askId={}", logPrefix, askId);
			throw e;
		}
	}

}
