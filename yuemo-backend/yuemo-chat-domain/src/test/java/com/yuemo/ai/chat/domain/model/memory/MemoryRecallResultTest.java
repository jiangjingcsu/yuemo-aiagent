package com.yuemo.ai.chat.domain.model.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;

/**
 * {@link MemoryRecallResult} 召回格式单元测试。
 * <p>
 * 对齐设计文档 GAP-1 新鲜度标注：
 * <ul>
 * <li>&lt;7 天无提示</li>
 * <li>7~30 天「已有 N 天，使用前请验证」</li>
 * <li>&gt;30 天「较旧（N 天）可能已过时，务必验证」</li>
 * <li>末尾追加漂移验证提示</li>
 * </ul>
 * </p>
 * <p>
 * 纯单元测试，无 IO、无 Spring 容器。
 * </p>
 */
@DisplayName("MemoryRecallResult 召回格式与新鲜度标注")
class MemoryRecallResultTest {

	private static final MemoryMetadata META = MemoryMetadata.create(Map.of("tag1", "tag1"), "MANUAL", null, null,
			Map.of());

	/** 构造指定「更新时间距今天数」的 ACTIVE 记忆 */
	private Memory memoryWithAge(int updatedDaysAgo, String content) {
		Instant updatedAt = Instant.now().minusSeconds((long) updatedDaysAgo * 86_400L);
		return Memory.rebuild(MemoryId.generate(), content, MemoryType.USER_PREFERENCE, MemoryScope.GLOBAL, META,
				updatedAt, updatedAt, updatedAt, 0, MemoryStatus.ACTIVE, 0.5f, null);
	}

	@Test
	void 空列表返回null() {
		assertThat(MemoryRecallResult.formatMemories(null)).isNull();
		assertThat(MemoryRecallResult.formatMemories(List.of())).isNull();
	}

	@Test
	void 七天内记忆无新鲜度注释但追加验证提示() {
		String text = MemoryRecallResult.formatMemories(List.of(memoryWithAge(0, "用户喜欢中文注释")));

		assertThat(text).contains("[USER_PREFERENCE] 用户喜欢中文注释");
		assertThat(text).doesNotContain("（已有").doesNotContain("较旧");
		// GAP-1：末尾追加「引用前验证」提示
		assertThat(text).contains("引用前请验证");
	}

	@Test
	void 十天记忆提示使用前请验证() {
		String text = MemoryRecallResult.formatMemories(List.of(memoryWithAge(10, "用户偏好 bun 运行时")));

		assertThat(text).contains("已有 10 天，使用前请验证");
		assertThat(text).doesNotContain("较旧");
	}

	@Test
	void 三十天前记忆提示可能已过时务必验证() {
		// 40 天 > 30 天阈值，命中「较旧」分支
		String text = MemoryRecallResult.formatMemories(List.of(memoryWithAge(40, "本项目用 Jackson 3.x")));

		assertThat(text).contains("较旧（40 天）可能已过时，务必验证");
		assertThat(text).contains("引用前请验证");
	}

	@Test
	void 多条记忆各带独立新鲜度标注() {
		String text = MemoryRecallResult.formatMemories(List.of(memoryWithAge(2, "短期偏好"), memoryWithAge(20, "中期决策")));

		assertThat(text).contains("[USER_PREFERENCE] 短期偏好");
		assertThat(text).contains("（已有 20 天，使用前请验证）");
		assertThat(text).contains("引用前请验证");
	}

	@Test
	void 每条记忆带ID供delete_memory直接引用() {
		String text = MemoryRecallResult.formatMemories(List.of(memoryWithAge(0, "用户喜欢中文注释")));

		// MemoryId.generate() = mem_ + 16 位十六进制
		assertThat(text).containsPattern("\\[ID: mem_[0-9a-f]{16}\\]");
		assertThat(text).contains("[USER_PREFERENCE] 用户喜欢中文注释");
	}

}