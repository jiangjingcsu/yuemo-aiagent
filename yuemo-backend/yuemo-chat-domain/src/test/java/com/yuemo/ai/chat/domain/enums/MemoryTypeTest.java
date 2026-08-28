package com.yuemo.ai.chat.domain.enums;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link MemoryType} 记忆类型枚举单元测试。
 * <p>
 * 对齐设计文档 §5.1：9 种类型各带默认重要性；会话历史类（SESSION_SUMMARY / SESSION_INSIGHT） 不参与自动召回。
 * </p>
 */
@DisplayName("MemoryType 记忆类型枚举")
class MemoryTypeTest {

	@Test
	void 用户画像类默认重要性最高() {
		assertThat(MemoryType.USER_PROFILE.defaultImportance()).isEqualTo(0.9f);
		assertThat(MemoryType.USER_PREFERENCE.defaultImportance()).isEqualTo(0.9f);
		assertThat(MemoryType.USER_FEEDBACK.defaultImportance()).isEqualTo(0.8f);
	}

	@Test
	void 项目知识类重要性区间() {
		assertThat(MemoryType.PROJECT_DECISION.defaultImportance()).isEqualTo(0.8f);
		assertThat(MemoryType.PROJECT_PITFALL.defaultImportance()).isEqualTo(0.7f);
		assertThat(MemoryType.PROJECT_BUSINESS_RULE.defaultImportance()).isEqualTo(0.8f);
	}

	@Test
	void 会话历史类重要性最低且标记为会话类型() {
		assertThat(MemoryType.SESSION_SUMMARY.defaultImportance()).isEqualTo(0.4f);
		assertThat(MemoryType.SESSION_INSIGHT.defaultImportance()).isEqualTo(0.5f);
		assertThat(MemoryType.SESSION_SUMMARY.isSessionType()).isTrue();
		assertThat(MemoryType.SESSION_INSIGHT.isSessionType()).isTrue();
	}

	@Test
	void 非会话历史类不标记为会话类型() {
		for (MemoryType type : MemoryType.values()) {
			boolean session = type == MemoryType.SESSION_SUMMARY || type == MemoryType.SESSION_INSIGHT;
			assertThat(type.isSessionType()).isEqualTo(session);
		}
	}

	@Test
	void 枚举共9种类型() {
		assertThat(MemoryType.values()).hasSize(9);
	}

}
