package com.yuemo.ai.chat.domain.model.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * {@link ReasoningKeys} 推理键解析与映射工具单元测试。
 * <p>
 * 验证「用什么 key 收，就用什么 key 推」的核心约定：
 * <ul>
 * <li>候选 metadata key 探测（驼峰优先，兼容 snake_case/reasoning/thinking）</li>
 * <li>提取返回 key + 内容成对，无命中返回空结果</li>
 * <li>metadata key → wire 字段名映射（默认驼峰 key 映射为 {@code reasoning_content}，其余原样）</li>
 * <li>null 或空白 key 归一化为默认 key</li>
 * </ul>
 * </p>
 */
class ReasoningKeysTest {

	@Test
	void should_pick_camelCase_key_with_highest_priority() {
		// 同时存在多个候选键时，按 CANDIDATE_METADATA_KEYS 顺序取首个（驼峰优先）
		Map<String, Object> props = Map.of("reasoning", "a", "reasoningContent", "b", "thinking", "c");
		assertThat(ReasoningKeys.findMetadataKey(props)).isEqualTo("reasoningContent");
		ReasoningKeys.ReasoningExtraction extraction = ReasoningKeys.extract(props);
		assertThat(extraction.key()).isEqualTo("reasoningContent");
		assertThat(extraction.content()).isEqualTo("b");
		assertThat(extraction.hasContent()).isTrue();
	}

	@Test
	void should_extract_snake_case_key_as_fallback() {
		Map<String, Object> props = Map.of("reasoning_content", "snake 思考");
		ReasoningKeys.ReasoningExtraction extraction = ReasoningKeys.extract(props);
		assertThat(extraction.key()).isEqualTo("reasoning_content");
		assertThat(extraction.content()).isEqualTo("snake 思考");
	}

	@Test
	void should_extract_thinking_key_as_fallback() {
		Map<String, Object> props = Map.of("thinking", "kimi 思考");
		ReasoningKeys.ReasoningExtraction extraction = ReasoningKeys.extract(props);
		assertThat(extraction.key()).isEqualTo("thinking");
		assertThat(extraction.content()).isEqualTo("kimi 思考");
	}

	@Test
	void should_return_empty_when_no_candidate_key_present() {
		assertThat(ReasoningKeys.extract(Map.of("other", "x")).hasContent()).isFalse();
		assertThat(ReasoningKeys.extract(Map.of()).hasContent()).isFalse();
		assertThat(ReasoningKeys.extract(null).hasContent()).isFalse();
	}

	@Test
	void should_map_default_camelCase_metadata_key_to_snakeCase_wire_key() {
		// 默认驼峰 key reasoningContent → wire 字段 reasoning_content
		assertThat(ReasoningKeys.toWireKey("reasoningContent")).isEqualTo("reasoning_content");
		// 未知/已是 snake_case 的 key 原样返回（映射表未覆盖则透传）
		assertThat(ReasoningKeys.toWireKey("reasoning_content")).isEqualTo("reasoning_content");
		assertThat(ReasoningKeys.toWireKey("thinking")).isEqualTo("thinking");
		// null 归一化为 null
		assertThat(ReasoningKeys.toWireKey(null)).isNull();
	}

	@Test
	void should_resolve_null_or_blank_key_to_default() {
		assertThat(ReasoningKeys.resolveMetadataKey(null)).isEqualTo("reasoningContent");
		assertThat(ReasoningKeys.resolveMetadataKey("  ")).isEqualTo("reasoningContent");
		assertThat(ReasoningKeys.resolveMetadataKey("thinking")).isEqualTo("thinking");
	}

	@Test
	void should_verify_reasoning_keys_consistency_with_candidates() {
		// 兜底默认 key 必须是候选集合的第一个（解析与回传的最终落点一致）
		assertThat(ReasoningKeys.CANDIDATE_METADATA_KEYS.get(0)).isEqualTo(ReasoningKeys.DEFAULT_METADATA_KEY);
	}

}