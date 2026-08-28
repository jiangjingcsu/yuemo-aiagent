package com.yuemo.ai.chat.domain.model.channel.lark;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.port.channel.LarkInboundMessage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@link LarkWhitelistPolicy} 单元测试：用户/会话白名单触发边界。
 */
@DisplayName("LarkWhitelistPolicy 白名单")
class LarkWhitelistPolicyTest {

	private final LarkWhitelistPolicy policy = new LarkWhitelistPolicy();

	/** 构造入站消息（chatId / userId 参数化）。 */
	private static LarkInboundMessage message(String chatId, String userId) {
		return new LarkInboundMessage(chatId, userId, "hello", false);
	}

	@Nested
	@DisplayName("空白名单 = 不限制")
	class Open {

		@Test
		@DisplayName("用户/会话白名单均为空时放行任意来源")
		void openAllowsAny() {
			assertThat(policy.isAllowed(LarkConfig.empty(), message("chat-x", "user-x"))).isTrue();
		}

	}

	@Nested
	@DisplayName("用户白名单")
	class UserWhitelist {

		private final LarkConfig config = new LarkConfig(true, "appId", "secret", List.of("u1", "u2"), List.of(), 50L,
				"");

		@Test
		@DisplayName("命中用户白名单放行")
		void allowedUserPasses() {
			assertThat(policy.isAllowed(config, message("chat-1", "u1"))).isTrue();
		}

		@Test
		@DisplayName("未命中用户白名单拒绝")
		void unknownUserRejected() {
			assertThat(policy.isAllowed(config, message("chat-1", "u3"))).isFalse();
		}

	}

	@Nested
	@DisplayName("会话白名单")
	class ChatWhitelist {

		private final LarkConfig config = new LarkConfig(true, "appId", "secret", List.of(), List.of("c1", "c2"), 50L,
				"");

		@Test
		@DisplayName("命中会话白名单放行")
		void allowedChatPasses() {
			assertThat(policy.isAllowed(config, message("c1", "user-x"))).isTrue();
		}

		@Test
		@DisplayName("未命中会话白名单拒绝")
		void unknownChatRejected() {
			assertThat(policy.isAllowed(config, message("c9", "user-x"))).isFalse();
		}

	}

	@Nested
	@DisplayName("用户与会话白名单同时配置")
	class BothWhitelist {

		private final LarkConfig config = new LarkConfig(true, "appId", "secret", List.of("u1"), List.of("c1"), 50L,
				"");

		@Test
		@DisplayName("两者同时命中才放行")
		void bothHitPasses() {
			assertThat(policy.isAllowed(config, message("c1", "u1"))).isTrue();
		}

		@Test
		@DisplayName("会话命中但用户未命中拒绝")
		void chatHitButUserMissRejected() {
			assertThat(policy.isAllowed(config, message("c1", "u9"))).isFalse();
		}

		@Test
		@DisplayName("用户命中但会话未命中拒绝")
		void userHitButChatMissRejected() {
			assertThat(policy.isAllowed(config, message("c9", "u1"))).isFalse();
		}

	}

}
