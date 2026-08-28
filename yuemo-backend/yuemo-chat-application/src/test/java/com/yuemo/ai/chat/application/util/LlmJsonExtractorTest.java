package com.yuemo.ai.chat.application.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link LlmJsonExtractor} 单元测试 —— 验证 LLM 输出的各种「非纯 JSON」形态都能被正确清洗出 JSON。
 */
class LlmJsonExtractorTest {

	@Test
	@DisplayName("纯 JSON 原样返回")
	void plainJson() {
		String json = "{\"facts\":[{\"content\":\"你好\"}]}";
		assertThat(LlmJsonExtractor.extract(json)).isEqualTo(json);
	}

	@Test
	@DisplayName("markdown 代码围栏 ```json ... ``` 被剥离")
	void codeFenceJson() {
		String raw = "```json\n{\"facts\":[{\"content\":\"韩立\"}]}\n```";
		assertThat(LlmJsonExtractor.extract(raw)).isEqualTo("{\"facts\":[{\"content\":\"韩立\"}]}");
	}

	@Test
	@DisplayName("无语言标注的代码围栏 ``` ... ``` 被剥离")
	void bareCodeFence() {
		String raw = "```\n{\"facts\":[]}\n```";
		assertThat(LlmJsonExtractor.extract(raw)).isEqualTo("{\"facts\":[]}");
	}

	@Test
	@DisplayName("JSON 前后夹带说明性文字时截取 { } 区间")
	void proseAroundJson() {
		String raw = "好的，以下是提取结果：\n{\"facts\":[{\"content\":\"x\"}]}\n希望有帮助。";
		assertThat(LlmJsonExtractor.extract(raw)).isEqualTo("{\"facts\":[{\"content\":\"x\"}]}");
	}

	@Test
	@DisplayName("数组形态 JSON 截取 [ ] 区间")
	void arrayJson() {
		String raw = "结果如下 [1, 2, 3] 完毕";
		assertThat(LlmJsonExtractor.extract(raw)).isEqualTo("[1, 2, 3]");
	}

	@Test
	@DisplayName("null 输入返回 null")
	void nullInput() {
		assertThat(LlmJsonExtractor.extract(null)).isNull();
	}

	@Test
	@DisplayName("完全非 JSON 文本原样返回（由调用方兜底）")
	void noJsonFound() {
		String raw = "抱歉，无法提取任何记忆。";
		assertThat(LlmJsonExtractor.extract(raw)).isEqualTo(raw);
	}

}
