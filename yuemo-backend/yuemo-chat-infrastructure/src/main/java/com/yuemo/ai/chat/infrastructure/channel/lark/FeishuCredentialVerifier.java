package com.yuemo.ai.chat.infrastructure.channel.lark;

import java.time.Duration;
import java.util.Map;

import com.yuemo.ai.chat.domain.port.channel.LarkCredentialVerifier;
import com.yuemo.ai.chat.domain.port.channel.LarkCredentialVerifier.Result;

import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 飞书应用凭证校验器真实实现（基于官方 OpenAPI 换取 tenant_access_token）.
 * <p>
 * 用 {@code appId}/{@code appSecret} 调飞书「租户 Token 内网应用」接口（
 * {@code POST /open-apis/auth/v3/tenant_access_token/internal}），换取成功（响应 {@code code=0}）即视为凭证有效。
 * 该接口无需额外权限，仅需 appId/appSecret 即可换取 token，是最轻量的「凭证正确性」探测方式。
 * </p>
 * <p>
 * <b>失败语义</b>：凭证无效、网络异常、端点不可达均返回 {@link Result#fail}，不抛异常——供接口层转成可读的
 * 「验证失败：xxx」。换取成功返回 {@link Result#ok}。 「先验证后开启」在此闭环：只有 {@code valid=true}
 * 的凭证才允许前端开启飞书接入。
 * </p>
 * <p>
 * <b>JSON 处理</b>：项目使用 Jackson 3（{@code tools.jackson}），而 Spring RestClient 默认 JSON 消息转换器
 * 面向 Jackson 2，直接传 {@code Map} body 可能编码异常，故请求体用 {@link ObjectMapper} 手工序列化为字符串、
 * 响应再手工解析（对齐 {@code SessionEventMapper} 手工序列化的既有做法）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant C as LarkConfigController
 *     participant V as FeishuCredentialVerifier
 *     participant F as 飞书 OpenAPI
 *
 *     C->>V: verify(appId, appSecret)
 *     V->>F: POST auth/v3/tenant_access_token/internal
 *     alt code == 0
 *         F-->>V: {code:0, tenant_access_token:...}
 *         V-->>C: Result.ok()
 *     else code != 0
 *         F-->>V: {code:xxx, msg:...}
 *         V-->>C: Result.fail(msg)
 *     end
 * ```
 * @formatter:on
 */
@Slf4j
public class FeishuCredentialVerifier implements LarkCredentialVerifier {

	/** 飞书「租户只读 token」内网应用换取端点（固定，无 baseUrl 覆盖需求） */
	private static final String TOKEN_URL = "https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal";

	/** OpenAPI 响应中业务成功码（0 表示换取 token 成功） */
	private static final int CODE_SUCCESS = 0;

	/** 换取 token 请求 connect 超时（秒） */
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

	private final RestClient restClient;

	private final ObjectMapper objectMapper;

	public FeishuCredentialVerifier(ObjectMapper objectMapper) {
		this(RestClient.builder().requestFactory(new JdkClientHttpRequestFactory(httpClient(CONNECT_TIMEOUT))).build(),
				objectMapper);
	}

	/**
	 * 测试缝构造：显式注入 RestClient（配合 {@code MockRestServiceServer} 拦截飞书端点断言），不建真实连接。
	 * @param restClient 可被 mock 拦截的 RestClient
	 * @param objectMapper Jackson 3.x ObjectMapper
	 */
	FeishuCredentialVerifier(RestClient restClient, ObjectMapper objectMapper) {
		this.restClient = restClient;
		this.objectMapper = objectMapper;
	}

	/** 构造带 connect 超时的 JDK HttpClient（生产路径用） */
	private static java.net.http.HttpClient httpClient(Duration connectTimeout) {
		return java.net.http.HttpClient.newBuilder().connectTimeout(connectTimeout).build();
	}

	@Override
	public Result verify(String appId, String appSecret) {
		if (appId == null || appId.isBlank() || appSecret == null || appSecret.isBlank()) {
			return Result.fail("App ID / App Secret 不能为空");
		}
		String requestBody;
		try {
			requestBody = objectMapper.writeValueAsString(Map.of("app_id", appId, "app_secret", appSecret));
		}
		catch (Exception e) {
			return Result.fail("凭证请求序列化失败：" + e.getMessage());
		}
		String responseBody;
		try {
			responseBody = restClient.post()
				.uri(TOKEN_URL)
				.contentType(MediaType.APPLICATION_JSON)
				.body(requestBody)
				.retrieve()
				.body(String.class);
		}
		catch (Exception e) {
			log.warn("[Feishu] 凭证校验请求失败: {}", e.getMessage());
			return Result.fail("校验请求失败：" + e.getMessage());
		}
		return parse(verifyResult(responseBody));
	}

	/** 解析响应为业务结果（null / 非法 JSON 一律按失败处理） */
	private Result parse(JsonNode node) {
		if (node == null) {
			return Result.fail("飞书接口返回空响应");
		}
		JsonNode codeNode = node.get("code");
		if (codeNode != null && codeNode.isIntegralNumber() && codeNode.asLong() == CODE_SUCCESS) {
			log.info("[Feishu] 应用凭证验证通过");
			return Result.ok();
		}
		JsonNode msgNode = node.get("msg");
		return Result.fail("凭证无效（code=" + codeNode + (msgNode != null ? "，" + msgNode.asText() : "") + "）");
	}

	private JsonNode verifyResult(String responseBody) {
		if (responseBody == null || responseBody.isBlank()) {
			return null;
		}
		try {
			return objectMapper.readTree(responseBody);
		}
		catch (Exception e) {
			log.warn("[Feishu] 凭证校验响应解析失败: {}", e.getMessage());
			return null;
		}
	}

}