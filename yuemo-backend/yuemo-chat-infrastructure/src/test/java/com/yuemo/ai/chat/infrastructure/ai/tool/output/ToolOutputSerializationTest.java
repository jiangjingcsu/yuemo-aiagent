package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuemo.ai.chat.domain.enums.ReviewLevel;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ToolOutput} 序列化契约测试。
 * <p>
 * 验证 kind 判别字段由 {@link com.fasterxml.jackson.annotation.JsonTypeInfo} 注入后， 序列化输出的
 * {@code kind} 字段名和值与前端 {@code tool-structured.ts} 契约严格一致。 子类 record 不含 kind
 * component，调用方无法传入错误 kind（构造器签名编译期保证）。
 * </p>
 */
class ToolOutputSerializationTest {

	private final ObjectMapper mapper = new ObjectMapper();

	@Test
	@DisplayName("ReadOutput 序列化输出 kind=read 且字段对齐前端契约")
	void readOutputSerializesWithKind() throws Exception {
		String json = mapper.writeValueAsString(new ReadOutput("/tmp/a.txt"));

		assertThat(json).contains("\"kind\":\"read\"").contains("\"filePath\":\"/tmp/a.txt\"");
	}

	@Test
	@DisplayName("WriteOutput 序列化输出 kind=write")
	void writeOutputSerializesWithKind() throws Exception {
		String json = mapper.writeValueAsString(new WriteOutput("a.txt", "hi", 2, false, null));

		assertThat(json).contains("\"kind\":\"write\"");
	}

	@Test
	@DisplayName("EditOutput 序列化输出 kind=edit 且携带 fileChangeDiff（对齐前端汇总区契约）")
	void editOutputSerializesWithFileChangeDiff() throws Exception {
		FileChangeDiff diff = FileChangeDiff.compute("a.txt", FileChangeDiff.MODIFIED, "old\nkeep\n", "new\nkeep\n");

		String json = mapper.writeValueAsString(new EditOutput("a.txt", "old", "new", false, 1, diff));

		assertThat(json).contains("\"kind\":\"edit\"")
			.contains("\"fileChangeDiff\"")
			.contains("\"status\":\"modified\"")
			.contains("\"additions\":1")
			.contains("\"deletions\":1")
			.contains("\"oldStart\":1");
	}

	@Test
	@DisplayName("ShellOutput 序列化输出 kind=shell")
	void shellOutputSerializesWithKind() throws Exception {
		String json = mapper.writeValueAsString(new ShellOutput("out", "err", 0, false, false, false));

		assertThat(json).contains("\"kind\":\"shell\"");
	}

	@Test
	@DisplayName("ReportOutput 便捷构造器把 ReviewLevel 转为 code 字符串")
	void reportOutputConvertsReviewLevelToCode() {
		ReportOutput output = new ReportOutput(3, ReviewLevel.MEDIUM);

		assertThat(output.level()).isEqualTo(ReviewLevel.MEDIUM.code());
	}

	@Test
	@DisplayName("GrepOutput 序列化输出 kind=grep")
	void grepOutputSerializesWithKind() throws Exception {
		String json = mapper.writeValueAsString(new GrepOutput("foo", List.of("a.java")));

		assertThat(json).contains("\"kind\":\"grep\"");
	}

}
