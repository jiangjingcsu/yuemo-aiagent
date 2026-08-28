package com.yuemo.ai.chat.domain.model.channel.lark;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.port.channel.LarkInboundMessage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@link LarkDirectoryResolver} 单元测试：会话绑定优先、私聊默认目录兜底的目录解析规则。
 */
@DisplayName("LarkDirectoryResolver 目录解析")
class LarkDirectoryResolverTest {

	private final LarkDirectoryResolver resolver = new LarkDirectoryResolver();

	/** 有默认私聊目录的配置。 */
	private final LarkConfig withDefault = new LarkConfig(true, "appId", "secret", List.of(), List.of(), 50L,
			"D:\\default");

	private static LarkInboundMessage message(String chatId, boolean privateChat) {
		return new LarkInboundMessage(chatId, "user-1", "hello", privateChat);
	}

	@Nested
	@DisplayName("会话绑定优先")
	class GroupBindingWins {

		@Test
		@DisplayName("已绑定会话返回绑定目录（忽略私聊默认目录）")
		void boundGroupWins() {
			Optional<String> result = resolver.resolve(message("chat-1", false), withDefault,
					chatId -> Optional.of("D:\\bound"));
			assertThat(result).contains("D:\\bound");
		}

		@Test
		@DisplayName("私聊且已绑定会话时仍以绑定目录为准")
		void boundPrivateChatStillUsesBinding() {
			Optional<String> result = resolver.resolve(message("chat-1", true), withDefault,
					chatId -> Optional.of("D:\\bound"));
			assertThat(result).contains("D:\\bound");
		}

	}

	@Nested
	@DisplayName("无会话绑定时的兜底")
	class Fallback {

		@Test
		@DisplayName("未绑定 + 群聊 + 无默认目录 -> 空（提示先绑定）")
		void unboundGroupChatEmpty() {
			LarkConfig noDefault = new LarkConfig(true, "appId", "secret", List.of(), List.of(), 50L, "");
			Optional<String> result = resolver.resolve(message("chat-1", false), noDefault, chatId -> Optional.empty());
			assertThat(result).isEmpty();
		}

		@Test
		@DisplayName("未绑定 + 私聊 + 配置默认目录 -> 使用默认目录")
		void unboundPrivateChatUsesDefault() {
			Optional<String> result = resolver.resolve(message("chat-1", true), withDefault,
					chatId -> Optional.empty());
			assertThat(result).contains("D:\\default");
		}

		@Test
		@DisplayName("未绑定 + 群聊 + 配置默认目录 -> 空（默认目录仅私聊生效）")
		void unboundGroupChatIgnoresDefault() {
			Optional<String> result = resolver.resolve(message("chat-1", false), withDefault,
					chatId -> Optional.empty());
			assertThat(result).isEmpty();
		}

	}

}
