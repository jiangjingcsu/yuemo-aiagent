package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.io.Serial;

/**
 * SERP 搜索异常(配置驱动引擎统一异常,合并原各引擎独立异常类)。
 * <p>
 * 通过 {@link Reason} 字段区分错误场景,取代原
 * {@code BaiduSearchException}/{@code BaiduBlockedException}/
 * {@code BaiduCaptchaException}/{@code BingSearchException}/{@code SogouSearchException}/{@code So360SearchException}
 * 等多个独立异常类。 调用方按 {@link #reason()} 判断错误场景,无需 catch 多个异常类型。
 * </p>
 * <p>
 * 所有场景均视为不可重试(验证码/封锁/IP 声誉问题,重试只会撞同一面墙)。
 * </p>
 */
public class SerpSearchException extends RuntimeException {

	@Serial
	private static final long serialVersionUID = 1L;

	/** 错误场景枚举 */
	private final Reason reason;

	/**
	 * 构造异常。
	 * @param reason 错误场景
	 * @param message 错误消息
	 */
	public SerpSearchException(Reason reason, String message) {
		super(message);
		this.reason = reason;
	}

	/** 获取错误场景 */
	public Reason reason() {
		return reason;
	}

	/**
	 * SERP 错误场景枚举。
	 * <p>
	 * 合并原各引擎独立异常类的语义:百度三档异常(BaiduSearchException/BaiduBlockedException/BaiduCaptchaException)
	 * 映射到 BLOCKED/CAPTCHA/TIMEOUT/HTTP_ERROR,其他引擎单一异常映射到 HTTP_ERROR 或对应场景。
	 * </p>
	 */
	public enum Reason {

		/** 被封锁(HTTP 401/403/429/5xx,IP 被封等) */
		BLOCKED,
		/** 验证码页(命中 captcha 选择器) */
		CAPTCHA,
		/** 超时页(命中 extraBlockSelectors,如百度超时页) */
		TIMEOUT,
		/** HTTP 错误(其他非封锁类 HTTP 状态码错误,如 302/400/404) */
		HTTP_ERROR

	}

}
