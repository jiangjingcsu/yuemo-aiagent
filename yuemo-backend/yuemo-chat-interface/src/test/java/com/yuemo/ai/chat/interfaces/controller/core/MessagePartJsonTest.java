package com.yuemo.ai.chat.interfaces.controller.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.exc.InvalidTypeIdException;

import com.yuemo.ai.chat.domain.model.session.message.FilePart;
import com.yuemo.ai.chat.domain.model.session.message.MessagePart;
import com.yuemo.ai.chat.domain.model.session.message.SkillPart;
import com.yuemo.ai.chat.domain.model.session.message.TextPart;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link MessagePart} sealed interface 在 Jackson 3.x 下的反序列化契约测试。
 * <p>
 * 验证 {@code type=file} 能按 {@code @JsonTypeName} 反序列化为 {@link FilePart}，且既有类型
 * {@code type=skill}/{@code type=text} 行为不变（回归保护）。
 * </p>
 * <p>
 * MessagePart 是 sealed interface，Jackson 3.x 可通过 permits 子类型自动识别 {@code @JsonTypeName}
 * 映射，无需手动注册子类型。
 * </p>
 */
class MessagePartJsonTest {

	private final ObjectMapper mapper = new ObjectMapper();

	@Test
	@DisplayName("type=file 反序列化为 FilePart，type=skill/text 保持现状")
	void deserialize() throws Exception {
		MessagePart file = mapper.readValue(
				"{\"type\":\"file\",\"kind\":\"file\",\"path\":\"d:/workspace/src/Main.java\"}", MessagePart.class);
		assertThat(file).isInstanceOf(FilePart.class);
		assertThat(((FilePart) file).kind()).isEqualTo("file");

		MessagePart skill = mapper.readValue("{\"type\":\"skill\",\"name\":\"x\",\"source\":\"project\"}",
				MessagePart.class);
		assertThat(skill).isInstanceOf(SkillPart.class);

		MessagePart text = mapper.readValue("{\"type\":\"text\",\"content\":\"hi\"}", MessagePart.class);
		assertThat(text).isInstanceOf(TextPart.class);
	}

	@Test
	@DisplayName("type 未知时报 InvalidTypeIdException（防止误吞非法类型）")
	void unknownTypeRejected() {
		assertThatThrownBy(() -> mapper.readValue("{\"type\":\"unknown\"}", MessagePart.class))
			.isInstanceOf(InvalidTypeIdException.class);
	}

}
