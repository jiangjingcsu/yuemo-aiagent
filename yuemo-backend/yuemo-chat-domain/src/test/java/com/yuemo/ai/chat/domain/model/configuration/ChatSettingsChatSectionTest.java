package com.yuemo.ai.chat.domain.model.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.PermissionMode;

/**
 * {@link ChatSettings.ChatSection#permissionMode()} 新会话默认权限模式字段单元测试。
 * <p>
 * 验证字段透传语义：settings.json 未配置（null）时返回 null（由 {@code BusinessConfigHolder} 合并时回退 yml
 * 默认值）；显式配置时原样返回，供 createSession 作为初始权限模式来源。
 * </p>
 */
@DisplayName("ChatSection.permissionMode 新会话默认权限模式")
class ChatSettingsChatSectionTest {

	@Test
	void 未配置时返回null由yml默认兜底() {
		assertThat(section(null).permissionMode()).isNull();
	}

	@Test
	void 显式配置时原样返回() {
		assertThat(section(PermissionMode.ACCEPT_EDITS).permissionMode()).isEqualTo(PermissionMode.ACCEPT_EDITS);
		assertThat(section(PermissionMode.BYPASS_PERMISSIONS).permissionMode())
			.isEqualTo(PermissionMode.BYPASS_PERMISSIONS);
	}

	private ChatSettings.ChatSection section(PermissionMode permissionMode) {
		return new ChatSettings.ChatSection(null, null, null, null, null, null, null, null, null, null, null, null,
				null, permissionMode);
	}

}
