package com.yuemo.ai.chat.domain.model.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link TtsProviderDefinition#effectiveBaseUrl()} 默认端点兜底单元测试。
 * <p>
 * 兑现「baseUrl 留空使用 type 默认端点」契约，作为 {@code TtsProviderFactory} 各 provider 实现的统一解析来源，
 * 防止未来新增消费方（如可达性探测）直接读 baseUrl 判空导致「一方兜底、一方判空」不一致。
 * </p>
 */
@DisplayName("TtsProviderDefinition 默认端点解析")
class TtsProviderDefinitionTest {

	@Test
	void volcengine留空baseUrl使用默认端点() {
		assertThat(def("volcengine", null).effectiveBaseUrl())
			.isEqualTo("https://openspeech.bytedance.com/api/v3/tts/unidirectional");
	}

	@Test
	void baidu留空baseUrl使用默认端点() {
		assertThat(def("baidu", "   ").effectiveBaseUrl()).isEqualTo("https://tsn.baidu.com/text2audio");
	}

	@Test
	void dashscope无默认返回null保持必填契约() {
		assertThat(def("dashscope", null).effectiveBaseUrl()).isNull();
	}

	@Test
	void 显式baseUrl原样返回() {
		assertThat(def("volcengine", "http://localhost:9880").effectiveBaseUrl()).isEqualTo("http://localhost:9880");
		assertThat(def("baidu", "http://127.0.0.1:8080").effectiveBaseUrl()).isEqualTo("http://127.0.0.1:8080");
	}

	@Test
	void 未知type留空baseUrl返回null() {
		assertThat(def("unknown", null).effectiveBaseUrl()).isNull();
	}

	@Test
	void rateLimit未配置用默认值() {
		assertThat(def("volcengine", null).rateLimitOrDefault()).isEqualTo(3);
		assertThat(def("volcengine", null, 10).rateLimitOrDefault()).isEqualTo(10);
	}

	/** 构造测试用 provider 定义（仅关注 type/baseUrl） */
	private TtsProviderDefinition def(String type, String baseUrl) {
		return new TtsProviderDefinition(type, baseUrl, null, null, null, Map.of());
	}

	private TtsProviderDefinition def(String type, String baseUrl, int rateLimit) {
		return new TtsProviderDefinition(type, baseUrl, null, null, rateLimit, Map.of());
	}

}
