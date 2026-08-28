package com.yuemo.ai.chat.infrastructure.tts.provider.baidu;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import lombok.extern.slf4j.Slf4j;

/**
 * 百度 access_token 管理器 -- 用 API Key + Secret Key 调百度 OAuth 换取 access_token 并缓存。
 * <p>
 * 百度 TTS API 鉴权与 DashScope 不同：不是直接用 API Key，而是先用 API Key + Secret Key 调 OAuth 端点换取
 * access_token（有效期 30 天），调 TTS API 时用 access_token 作为 tok 参数。 本类封装 token 获取 + 缓存 + 自动刷新，
 * 让 {@link BaiduTtsProvider} 只关心合成请求。
 * </p>
 * <p>
	 * <b>线程安全</b>：getAccessToken 加 {@link ReentrantLock}，避免多线程并发时重复换 token。 ponytail:
	 * 天花板——锁是粗粒度锁，但换 token 频率极低（30 天一次），无性能问题。选 {@link ReentrantLock} 而非
	 * {@code synchronized}：本服务运行在虚拟线程池上，{@code synchronized} 在持锁阻塞时会 pin 虚拟线程到载体线程。
	 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Provider as BaiduTtsProvider
 *     participant Mgr as BaiduAccessTokenManager
 *     participant OAuth as 百度 OAuth
 *
 *     Provider->>Mgr: getAccessToken()
 *     alt token 有效（剩余 > 60s）
 *         Mgr-->>Provider: 缓存的 access_token
 *     else token 过期/不存在
 *         Mgr->>OAuth: POST /oauth/2.0/token (apiKey+secretKey)
 *         OAuth-->>Mgr: {"access_token":"...","expires_in":2592000}
 *         Mgr->>Mgr: 缓存 token + 过期时间
 *         Mgr-->>Provider: 新 access_token
 *     end
 * ```
 * @formatter:on
 */
@Slf4j
class BaiduAccessTokenManager {

	/** 百度 OAuth 端点（固定，不支持 baseUrl 覆盖） */
	private static final String OAUTH_URL = "https://aip.baidubce.com/oauth/2.0/token";

	/** OAuth 请求 connect 超时 */
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

	/** OAuth 请求 read 超时 */
	private static final Duration READ_TIMEOUT = Duration.ofSeconds(15);

	/** token 提前刷新余量（到期前 60 秒即视为过期，避免边界过期） */
	private static final long REFRESH_MARGIN_MS = 60_000L;

	private final String apiKey;

	private final String secretKey;

	private final RestClient restClient;

	/** 缓存的 access_token（volatile 保证可见性，ReentrantLock 保证原子性） */
	private volatile String accessToken;

	/** token 过期时间（epoch millis） */
	private volatile long expiresAt;

	/** token 刷新互斥锁：避免并发下重复换 token */
	private final ReentrantLock refreshLock = new ReentrantLock();

	BaiduAccessTokenManager(String apiKey, String secretKey) {
		this.apiKey = apiKey;
		this.secretKey = secretKey;
		HttpClient httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
		ClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		((JdkClientHttpRequestFactory) requestFactory).setReadTimeout(READ_TIMEOUT);
		this.restClient = RestClient.builder().requestFactory(requestFactory).build();
	}

	/**
	 * 获取有效的 access_token，过期则自动刷新。
	 * @return access_token 字符串
	 * @throws IllegalStateException OAuth 换取失败或响应不含 access_token
	 */
	String getAccessToken() {
		refreshLock.lock();
		try {
			if (accessToken != null && System.currentTimeMillis() < expiresAt - REFRESH_MARGIN_MS) {
				return accessToken;
			}
			refresh();
			return accessToken;
		}
		finally {
			refreshLock.unlock();
		}
	}

	/** 调百度 OAuth 端点换取 access_token 并缓存 */
	@SuppressWarnings("unchecked")
	private void refresh() {
		// OAuth 用
		// form-urlencoded：grant_type=client_credentials&client_id=...&client_secret=...
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("grant_type", "client_credentials");
		form.add("client_id", apiKey);
		form.add("client_secret", secretKey);

		Map<String, Object> response;
		try {
			response = restClient.post()
				.uri(OAUTH_URL)
				.contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.body(form)
				.retrieve()
				.body(Map.class);
		}
		catch (Exception e) {
			throw new IllegalStateException("百度 OAuth 换取 access_token 失败: " + e.getMessage(), e);
		}

		if (response == null) {
			throw new IllegalStateException("百度 OAuth 返回空响应");
		}

		Object token = response.get("access_token");
		if (!(token instanceof String tokenStr) || tokenStr.isBlank()) {
			// OAuth 失败时百度返回 {"error":"invalid_client","error_description":"..."}
			Object error = response.get("error");
			Object errorDesc = response.get("error_description");
			throw new IllegalStateException(
					"百度 OAuth 未返回 access_token: error=" + error + ", desc=" + errorDesc + ", resp=" + response);
		}

		Object expiresInObj = response.get("expires_in");
		long expiresInSec = expiresInObj instanceof Number n ? n.longValue() : 2592000L;

		this.accessToken = tokenStr;
		this.expiresAt = System.currentTimeMillis() + expiresInSec * 1000L;
		log.info("[TTS-Baidu] access_token 刷新成功，有效期 {} 秒", expiresInSec);
	}

}
