package com.yuemo.ai.chat.domain.model.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link MemoryId} 值对象单元测试。
 * <p>
 * 对齐设计文档 §5.3：MemoryId 为带 "mem_" 前缀的 branded string（UUID 前 16 位）。
 * </p>
 */
@DisplayName("MemoryId 值对象")
class MemoryIdTest {

	@Test
	void generate产生mem前缀唯一ID() {
		MemoryId a = MemoryId.generate();
		MemoryId b = MemoryId.generate();
		assertThat(a.value()).startsWith("mem_");
		assertThat(b.value()).startsWith("mem_");
		assertThat(a).isNotEqualTo(b);
	}

	@Test
	void of接受合法mem前缀() {
		MemoryId id = MemoryId.of("mem_abc123");
		assertThat(id.value()).isEqualTo("mem_abc123");
	}

	@Test
	void of拒绝空值() {
		assertThatThrownBy(() -> MemoryId.of(" ")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> MemoryId.of(null)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void of拒绝非mem前缀() {
		assertThatThrownBy(() -> MemoryId.of("abc_123")).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void toString返回原始值() {
		assertThat(MemoryId.of("mem_x").toString()).isEqualTo("mem_x");
	}

}
