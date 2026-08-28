package com.yuemo.ai.chat.domain.model.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link EmbeddingProviderDefinition#effectiveBaseUrl()} 默认端点兜底单元测试。
 * <p>
 * 兑现前端「baseUrl 留空使用 type 默认端点」契约，且作为 {@code EmbeddingProviderFactory} 与
 * {@code ToolReachabilityAnalyser} 的统一解析来源，防止两处校验不一致（工厂已兜底、探测却判空）。
 * </p>
 */
@DisplayName("EmbeddingProviderDefinition 默认端点解析")
class EmbeddingProviderDefinitionTest {

	@Test
	void openai留空baseUrl使用默认端点() {
		EmbeddingProviderDefinition def = def("openai", null);
		assertThat(def.effectiveBaseUrl()).isEqualTo("https://api.openai.com/v1");
	}

	@Test
	void ollama留空baseUrl使用默认端点() {
		EmbeddingProviderDefinition def = def("ollama", "   ");
		assertThat(def.effectiveBaseUrl()).isEqualTo("http://localhost:11434");
	}

	@Test
	void 显式baseUrl原样返回() {
		assertThat(def("openai", "https://dashscope.aliyuncs.com/compatible-mode/v1").effectiveBaseUrl())
			.isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1");
		assertThat(def("ollama", "http://127.0.0.1:8080").effectiveBaseUrl()).isEqualTo("http://127.0.0.1:8080");
	}

	@Test
	void 未知type留空baseUrl返回null() {
		assertThat(def("unknown", null).effectiveBaseUrl()).isNull();
	}

	/** 构造测试用 provider 定义（仅关注 type/baseUrl） */
	private EmbeddingProviderDefinition def(String type, String baseUrl) {
		return new EmbeddingProviderDefinition(type, baseUrl, null, null, Map.of(), Map.of());
	}

}
