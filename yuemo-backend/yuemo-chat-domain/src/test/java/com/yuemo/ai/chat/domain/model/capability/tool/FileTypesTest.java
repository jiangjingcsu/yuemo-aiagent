package com.yuemo.ai.chat.domain.model.capability.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link FileTypes} 文件类型判断单元测试（纯字符串判断，无 IO）。
 * <p>
 * 验证二进制扩展名黑名单（对齐 opencode read 工具的 extensions 集合）与 PDF/图片/文本分流互斥：
 * </p>
 * <ul>
 * <li>命中黑名单扩展名（如 .class/.zip/.exe）应判定为二进制</li>
 * <li>大小写不敏感（.CLASS 也应判定为二进制）</li>
 * <li>PDF/图片扩展名不应被误判为二进制（允许读取）</li>
 * <li>普通文本扩展名（.java/.txt/.md）不应判定为二进制</li>
 * </ul>
 * <p>
 * 纯字符串判断，不启动 Spring 容器。
 * </p>
 */
@DisplayName("FileTypes 文件类型判断")
class FileTypesTest {

	@Test
	void 命中二进制黑名单返回true() {
		assertThat(FileTypes.isBinary(Path.of("app.jar"))).isTrue();
		assertThat(FileTypes.isBinary(Path.of("data.zip"))).isTrue();
		assertThat(FileTypes.isBinary(Path.of("lib.dll"))).isTrue();
		assertThat(FileTypes.isBinary(Path.of("Main.class"))).isTrue();
	}

	@Test
	void 二进制判断大小写不敏感() {
		// 对齐 opencode：扩展名统一小写后匹配
		assertThat(FileTypes.isBinary(Path.of("App.JAR"))).isTrue();
		assertThat(FileTypes.isBinary(Path.of("DOC.DOCX"))).isTrue();
	}

	@Test
	void pdf和图片不被误判为二进制() {
		assertThat(FileTypes.isBinary(Path.of("report.pdf"))).isFalse();
		assertThat(FileTypes.isBinary(Path.of("photo.png"))).isFalse();
		assertThat(FileTypes.isBinary(Path.of("photo.jpg"))).isFalse();
	}

	@Test
	void 文本扩展名不被判定为二进制() {
		assertThat(FileTypes.isBinary(Path.of("Main.java"))).isFalse();
		assertThat(FileTypes.isBinary(Path.of("README.txt"))).isFalse();
		assertThat(FileTypes.isBinary(Path.of("index.md"))).isFalse();
		assertThat(FileTypes.isBinary(Path.of("no-extension"))).isFalse();
	}

	@Test
	void pdf判断不受二进制黑名单影响() {
		assertThat(FileTypes.isPdf(Path.of("report.pdf"))).isTrue();
		assertThat(FileTypes.isPdf(Path.of("report.PDF"))).isTrue();
	}

	@Test
	void 二进制扩展名不影响图片判断() {
		assertThat(FileTypes.isImage(Path.of("photo.png"))).isTrue();
		assertThat(FileTypes.isImage(Path.of("photo.jpg"))).isTrue();
	}

}