package com.yuemo.ai.chat.domain.enums;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 记忆配置三枚举（{@link MemoryStorageMode} / {@link VectorStoreEngine} /
 * {@link DocumentFormat}）单元测试。
 * <p>
 * 覆盖三件事：
 * </p>
 * <ul>
 * <li>code 契约 —— code() 与 yml 默认值（storage-mode: vector / engine: file / format:
 * markdown）保持一致，前端 PATCH 与 yml 绑定共用同一套字符串；</li>
 * <li>合法往返 —— {@code fromCode(code())} 幂等还原；</li>
 * <li>fail-fast —— 非法/大小写/null/空串 code 一律抛
 * {@link IllegalArgumentException}（配置写盘/加载时快速失败，杜绝静默落脏值）。</li>
 * </ul>
 */
@DisplayName("记忆配置三枚举")
class MemoryConfigEnumsTest {

	// ==================== code 契约（对齐 yml 默认值） ====================

	@Test
	@DisplayName("存储范式 code 契约：document/vector 与 yml storage-mode 对齐")
	void storageMode_code_contract() {
		assertThat(MemoryStorageMode.DOCUMENT.code()).isEqualTo("document");
		assertThat(MemoryStorageMode.VECTOR.code()).isEqualTo("vector");
	}

	@Test
	@DisplayName("向量引擎 code 契约：file/chroma 与 yml engine 对齐")
	void vectorStoreEngine_code_contract() {
		assertThat(VectorStoreEngine.FILE.code()).isEqualTo("file");
		assertThat(VectorStoreEngine.CHROMA.code()).isEqualTo("chroma");
		assertThat(VectorStoreEngine.MILVUS.code()).isEqualTo("milvus");
	}

	@Test
	@DisplayName("文档格式 code 契约：markdown 与 yml format 对齐")
	void documentFormat_code_contract() {
		assertThat(DocumentFormat.MARKDOWN.code()).isEqualTo("markdown");
	}

	// ==================== 合法往返 ====================

	@ParameterizedTest
	@MethodSource("storageModeCases")
	@DisplayName("存储范式合法 code 解析往返")
	void storageMode_roundtrip(String code, MemoryStorageMode expected) {
		assertThat(MemoryStorageMode.fromCode(code)).isEqualTo(expected);
		assertThat(MemoryStorageMode.fromCode(expected.code())).isEqualTo(expected);
	}

	@ParameterizedTest
	@MethodSource("vectorEngineCases")
	@DisplayName("向量引擎合法 code 解析往返")
	void vectorEngine_roundtrip(String code, VectorStoreEngine expected) {
		assertThat(VectorStoreEngine.fromCode(code)).isEqualTo(expected);
		assertThat(VectorStoreEngine.fromCode(expected.code())).isEqualTo(expected);
	}

	@ParameterizedTest
	@MethodSource("documentFormatCases")
	@DisplayName("文档格式合法 code 解析往返")
	void documentFormat_roundtrip(String code, DocumentFormat expected) {
		assertThat(DocumentFormat.fromCode(code)).isEqualTo(expected);
		assertThat(DocumentFormat.fromCode(expected.code())).isEqualTo(expected);
	}

	// ==================== 非法值 fail-fast ====================

	@ParameterizedTest
	@ValueSource(strings = { "milvus", "VECTOR", "vector ", "Document", "", " " })
	@DisplayName("非法存储范式 code：抛 IAE 快速失败")
	void storageMode_invalid_code_fails_fast(String code) {
		assertThatThrownBy(() -> MemoryStorageMode.fromCode(code)).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("未知的存储范式 code")
			.hasMessageContaining("vector")
			.hasMessageContaining("document");
	}

	@ParameterizedTest
	@ValueSource(strings = { "qdrant", "CHROMA", "chroma ", "File", "" })
	@DisplayName("非法向量引擎 code：抛 IAE 快速失败")
	void vectorEngine_invalid_code_fails_fast(String code) {
		assertThatThrownBy(() -> VectorStoreEngine.fromCode(code)).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("未知的向量引擎 code")
			.hasMessageContaining("file")
			.hasMessageContaining("chroma");
	}

	@ParameterizedTest
	@ValueSource(strings = { "txt", "html", "MARKDOWN", "md", "" })
	@DisplayName("非法文档格式 code：抛 IAE 快速失败")
	void documentFormat_invalid_code_fails_fast(String code) {
		assertThatThrownBy(() -> DocumentFormat.fromCode(code)).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("未知的文档格式 code")
			.hasMessageContaining("markdown");
	}

	@Test
	@DisplayName("null code：抛 IAE 快速失败（空指针语义转为配置错误）")
	void null_code_fails_fast() {
		assertThatThrownBy(() -> MemoryStorageMode.fromCode(null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> VectorStoreEngine.fromCode(null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> DocumentFormat.fromCode(null)).isInstanceOf(IllegalArgumentException.class);
	}

	static Stream<Arguments> storageModeCases() {
		return Stream.of(Arguments.of("document", MemoryStorageMode.DOCUMENT),
				Arguments.of("vector", MemoryStorageMode.VECTOR));
	}

	static Stream<Arguments> vectorEngineCases() {
		return Stream.of(Arguments.of("file", VectorStoreEngine.FILE),
				Arguments.of("chroma", VectorStoreEngine.CHROMA));
	}

	static Stream<Arguments> documentFormatCases() {
		return Stream.of(Arguments.of("markdown", DocumentFormat.MARKDOWN));
	}

}
