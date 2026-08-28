package com.yuemo.ai.chat.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link AtomicFileWriter} 覆盖前备份行为测试。
 * <p>
 * 验证 ```` .json`` 结构化配置覆盖前生成同名 ```` .bak`` 备份（修复/找回依赖），且不污染新文件与流式文件。
 * </p>
 */
@DisplayName("AtomicFileWriter 覆盖前备份")
class AtomicFileWriterTest {

	@TempDir
	Path tempDir;

	@Test
	@DisplayName("覆盖已存在的 .json 文件时生成同名 .bak，内容为覆盖前的上一版本")
	void should_backup_existing_json() throws Exception {
		Path target = tempDir.resolve("settings.json");
		Files.writeString(target, "{\"old\":1}");

		AtomicFileWriter.atomicWrite(target, "{\"new\":1}");

		assertThat(target).exists();
		assertThat(Files.readString(target)).isEqualTo("{\"new\":1}");
		Path backup = tempDir.resolve("settings.json.bak");
		assertThat(backup).exists();
		assertThat(Files.readString(backup)).isEqualTo("{\"old\":1}");
	}

	@Test
	@DisplayName("首次写入新 .json 文件（目标不存在）不生成备份")
	void should_not_backup_new_json() throws Exception {
		Path target = tempDir.resolve("mcp.json");

		AtomicFileWriter.atomicWrite(target, "{}");

		assertThat(Files.readString(target)).isEqualTo("{}");
		assertThat(tempDir.resolve("mcp.json.bak")).doesNotExist();
	}

	@Test
	@DisplayName("流式 .jsonl 文件覆盖不生成备份（避免高频全量复制）")
	void should_not_backup_jsonl() throws Exception {
		Path target = tempDir.resolve("events.jsonl");
		AtomicFileWriter.atomicWrite(target, "line1");
		AtomicFileWriter.atomicWrite(target, "line2");

		assertThat(Files.readString(target)).isEqualTo("line2");
		assertThat(tempDir.resolve("events.jsonl.bak")).doesNotExist();
	}

}