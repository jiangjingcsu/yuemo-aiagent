package com.yuemo.ai.chat.domain.model.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link AsrProviderDefinition#effectiveApiUrl()}/{@link AsrProviderDefinition#effectiveWsUrl()}
 * 默认端点兜底 单元测试。
 * <p>
 * 火山同一 provider 的 HTTP 与 WS 用途默认端点不同，故拆两个用途维度；作为各 provider 实现的统一解析来源， 防止未来新增消费方直接读
 * baseUrl 判空导致不一致。
 * </p>
 */
@DisplayName("AsrProviderDefinition 默认端点解析")
class AsrProviderDefinitionTest {

	@Test
	void volcengine留空apiUrl使用默认HTTP端点() {
		assertThat(def("volcengine", null).effectiveApiUrl()).isEqualTo("https://openspeech.bytedance.com/api/v1/asr");
	}

	@Test
	void volcengine留空wsUrl使用默认WebSocket端点() {
		assertThat(def("volcengine", null).effectiveWsUrl())
			.isEqualTo("wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async");
	}

	@Test
	void dashscope留空wsUrl使用默认WebSocket端点() {
		assertThat(def("dashscope", "   ").effectiveWsUrl())
			.isEqualTo("wss://dashscope.aliyuncs.com/api-ws/v1/inference");
	}

	@Test
	void dashscope无HTTP默认返回null() {
		assertThat(def("dashscope", null).effectiveApiUrl()).isNull();
	}

	@Test
	void 显式baseUrl原样返回() {
		assertThat(def("volcengine", "http://localhost:9000").effectiveApiUrl()).isEqualTo("http://localhost:9000");
		assertThat(def("dashscope", "ws://localhost:9000").effectiveWsUrl()).isEqualTo("ws://localhost:9000");
	}

	@Test
	void 未知type留空均返回null() {
		assertThat(def("unknown", null).effectiveApiUrl()).isNull();
		assertThat(def("unknown", null).effectiveWsUrl()).isNull();
	}

	/** 构造测试用 provider 定义（仅关注 type/baseUrl） */
	private AsrProviderDefinition def(String type, String baseUrl) {
		return new AsrProviderDefinition(type, baseUrl, null, null, Map.of());
	}

}
