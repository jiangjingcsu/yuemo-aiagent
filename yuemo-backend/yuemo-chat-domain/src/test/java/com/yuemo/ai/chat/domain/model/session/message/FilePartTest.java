package com.yuemo.ai.chat.domain.model.session.message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FilePartTest {

	@Test
	@DisplayName("合法文件 part：kind=file + 绝对路径")
	void validFile() {
		FilePart part = new FilePart("file", "d:\\workspace\\src\\Main.java");
		assertThat(part.kind()).isEqualTo("file");
		assertThat(part.path()).isEqualTo("d:\\workspace\\src\\Main.java");
	}

	@Test
	@DisplayName("合法目录 part：kind=directory")
	void validDirectory() {
		FilePart part = new FilePart("directory", "d:\\workspace\\docs");
		assertThat(part.kind()).isEqualTo("directory");
	}

	@Test
	@DisplayName("kind 非 file/directory 抛异常")
	void invalidKind() {
		assertThatThrownBy(() -> new FilePart("skill", "d:\\x.java")).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("path 空白抛异常")
	void blankPath() {
		assertThatThrownBy(() -> new FilePart("file", "  ")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new FilePart("directory", null)).isInstanceOf(IllegalArgumentException.class);
	}

}
