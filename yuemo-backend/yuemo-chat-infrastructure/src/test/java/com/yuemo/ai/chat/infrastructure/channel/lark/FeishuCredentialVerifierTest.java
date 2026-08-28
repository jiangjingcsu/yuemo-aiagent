package com.yuemo.ai.chat.infrastructure.channel.lark;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.yuemo.ai.chat.domain.port.channel.LarkCredentialVerifier.Result;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * {@link FeishuCredentialVerifier} 凭证校验行为测试。
 * <p>
 * 通过 {@link MockRestServiceServer} 拦截飞书换取 token 端点，验证三类结果：
 * </p>
 * <ul>
 * <li><b>凭证有效</b>：响应 {@code code=0} → {@link Result#ok()}</li>
 * <li><b>凭证无效</b>：响应非 0 code → {@code valid=false} 且带失败原因</li>
 * <li><b>空凭证</b>：appId/appSecret 为空 → {@code valid=false}（不发请求）</li>
 * </ul>
 */
@DisplayName("FeishuCredentialVerifier 凭证校验")
class FeishuCredentialVerifierTest {

	/** 测试用 Jackson 3.x ObjectMapper */
	private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();

	@Test
	@DisplayName("凭证有效：飞书返回 code=0 时校验通过")
	void verifyReturnsOkWhenTokenExchangeSucceeds() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		RestClient restClient = builder.build();
		FeishuCredentialVerifier verifier = new FeishuCredentialVerifier(restClient, OBJECT_MAPPER);

		server.expect(requestTo("https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal"))
			.andExpect(method(org.springframework.http.HttpMethod.POST))
			.andExpect(content().contentType(MediaType.APPLICATION_JSON))
			.andRespond(withSuccess("{\"code\":0,\"msg\":\"ok\",\"tenant_access_token\":\"t-xxx\"}",
					MediaType.APPLICATION_JSON));

		Result result = verifier.verify("cli_abc", "secret123");

		assertThat(result.valid()).isTrue();
		server.verify();
	}

	@Test
	@DisplayName("凭证无效：飞书返回非 0 code 时校验失败并带原因")
	void verifyFailsWhenCodeNotZero() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		RestClient restClient = builder.build();
		FeishuCredentialVerifier verifier = new FeishuCredentialVerifier(restClient, OBJECT_MAPPER);

		server.expect(requestTo("https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal"))
			.andRespond(withSuccess(
					"{\"code\":99991663,\"msg\":\"client_auth_failed\",\"error\":\"\",\"client_secret\":[]}",
					MediaType.APPLICATION_JSON));

		Result result = verifier.verify("cli_bad", "wrong");

		assertThat(result.valid()).isFalse();
		assertThat(result.message()).contains("凭证无效");
		server.verify();
	}

	@Test
	@DisplayName("空凭证：appId 或 appSecret 为空时直接失败且不发请求")
	void verifyFailsOnEmptyCredential() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		RestClient restClient = builder.build();
		FeishuCredentialVerifier verifier = new FeishuCredentialVerifier(restClient, OBJECT_MAPPER);

		Result result = verifier.verify("cli_abc", "");

		assertThat(result.valid()).isFalse();
		assertThat(result.message()).contains("不能为空");
		server.verify(); // 无任何请求被发送
	}

}