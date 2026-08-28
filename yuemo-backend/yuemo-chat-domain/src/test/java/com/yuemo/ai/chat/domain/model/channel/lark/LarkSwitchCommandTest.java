package com.yuemo.ai.chat.domain.model.channel.lark;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@link LarkSwitchCommand} 单元测试：/yuemo 通用命令协议解析（无参精确匹配 + 带参前缀匹配 + 引号剥离 + 空白参数识别）。
 */
@DisplayName("LarkSwitchCommand /yuemo 通用命令解析")
class LarkSwitchCommandTest {

	@Nested
	@DisplayName("isCommand 指令判定")
	class IsCommand {

		@Test
		@DisplayName("null 不是指令")
		void nullIsNotCommand() {
			assertThat(LarkSwitchCommand.isCommand(null)).isFalse();
		}

		@Test
		@DisplayName("非 /yuemo 前缀不是指令")
		void nonPrefixIsNotCommand() {
			assertThat(LarkSwitchCommand.isCommand("你好，帮我看看项目")).isFalse();
			assertThat(LarkSwitchCommand.isCommand("/switch D:\\app")).isFalse();
		}

		@Test
		@DisplayName("恰好 /yuemo 无参是指令")
		void bareCommandIsCommand() {
			assertThat(LarkSwitchCommand.isCommand("/yuemo")).isTrue();
			assertThat(LarkSwitchCommand.isCommand("  /yuemo  ")).isTrue();
		}

		@Test
		@DisplayName("前缀 + 非空参数是指令")
		void prefixWithArgumentIsCommand() {
			assertThat(LarkSwitchCommand.isCommand("/yuemo D:\\projects\\my-app")).isTrue();
			assertThat(LarkSwitchCommand.isCommand("  /yuemo   D:\\app  ")).isTrue();
		}

		@Test
		@DisplayName("大小写不敏感")
		void caseInsensitive() {
			assertThat(LarkSwitchCommand.isCommand("/YUEMO")).isTrue();
			assertThat(LarkSwitchCommand.isCommand("/YuEmo D:\\app")).isTrue();
		}

	}

	@Nested
	@DisplayName("parseArgument 参数解析")
	class ParseArgument {

		@Test
		@DisplayName("非指令或 null 返回空")
		void nonCommandReturnsEmpty() {
			assertThat(LarkSwitchCommand.parseArgument("你好")).isEmpty();
			assertThat(LarkSwitchCommand.parseArgument(null)).isEmpty();
		}

		@Test
		@DisplayName("无参数 /yuemo 返回空（走通用卡片分支）")
		void noArgumentReturnsEmpty() {
			assertThat(LarkSwitchCommand.parseArgument("/yuemo")).isEmpty();
			assertThat(LarkSwitchCommand.parseArgument("  /yuemo  ")).isEmpty();
		}

		@Test
		@DisplayName("引号剥离后为空白返回空")
		void strippedBlankReturnsEmpty() {
			assertThat(LarkSwitchCommand.parseArgument("/yuemo \"\"")).isEmpty();
			assertThat(LarkSwitchCommand.parseArgument("/yuemo ''")).isEmpty();
		}

		@Test
		@DisplayName("返回去引号去空白的原始目录串")
		void returnsStrippedDirectory() {
			Optional<String> result = LarkSwitchCommand.parseArgument("/yuemo  \"D:\\projects\\my-app\"  ");
			assertThat(result).contains("D:\\projects\\my-app");
		}

		@Test
		@DisplayName("保留目录串原样（不做存在性校验与规范化）")
		void keepsRawDirectory() {
			assertThat(LarkSwitchCommand.parseArgument("/yuemo D:\\a\\b\\c")).contains("D:\\a\\b\\c");
		}

	}

}
