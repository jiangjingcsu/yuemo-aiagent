package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.time.Duration;

import okhttp3.OkHttpClient;

/**
 * OkHttp 客户端构造工具类。
 * <p>
 * 统一 OkHttp 客户端构造逻辑，消除 {@link WebSearchProvider}/{@link SearchEngine} 接口中重复的
 * {@code createHttpClient} 静态方法和 {@code CONNECT_TIMEOUT_CAP_MS} 常量。 OkHttp 实例本身线程安全，
 * 构造一次单例复用即可。
 * </p>
 */
public final class OkHttpClients {

	/**
	 * connectTimeout 上限兜底默认值（毫秒）。
	 * <p>
	 * 避免搜索/fetch 超时配置过大时连接阶段等待过久，运行时实际生效值由调用方从 {@code ToolConfigPort} 传入。
	 * </p>
	 */
	public static final int CONNECT_TIMEOUT_CAP_MS = 10_000;

	private OkHttpClients() {
	}

	/**
	 * 创建配置好超时的 {@link OkHttpClient}（connectTimeout 上限由 {@code connectTimeoutCapMs} 控制，
	 * readTimeout=timeoutMs，callTimeout=timeoutMs×2）。
	 * @param timeoutMs 调用超时配置（毫秒）
	 * @param connectTimeoutCapMs 连接阶段超时上限（毫秒，从
	 * {@code yuemo.tools.web.search.connect-timeout-cap-ms} 读取）； 0/负值时回退到
	 * {@link #CONNECT_TIMEOUT_CAP_MS}
	 * @return 配置好超时的 OkHttpClient
	 */
	public static OkHttpClient create(int timeoutMs, int connectTimeoutCapMs) {
		int cap = connectTimeoutCapMs > 0 ? connectTimeoutCapMs : CONNECT_TIMEOUT_CAP_MS;
		return new OkHttpClient.Builder().connectTimeout(Duration.ofMillis(Math.min(timeoutMs, cap)))
			.readTimeout(Duration.ofMillis(timeoutMs))
			.callTimeout(Duration.ofMillis(timeoutMs * 2L))
			.build();
	}

}
