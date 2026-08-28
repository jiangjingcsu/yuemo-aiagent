package com.yuemo.ai.chat.infrastructure.ai.tool.executor;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link FileReadStateRegistry} read-before-write 校验逻辑单元测试。
 * <p>
 * 验证判定规则各分支：未读取已存在文件（NOT_READ）、未读取不存在文件（OK）、mtime 未变且内容一致（OK）、 mtime 未变但内容不一致（STALE，Bash
 * 保留 mtime 改内容）、mtime 变新 （全文读取内容一致兜底 OK / 不一致或部分读取 STALE）、写入后自视为已读取（OK）。
 * </p>
 *
 * <p>
 * ponytail: 模拟「外部修改导致 mtime 变新」时，采用 sleep + 重写文件内容刷新 mtime，而非
 * {@code Files.setLastModifiedTime} —— 本机 JDK 裁剪缺少 {@code java.nio.file.FileTime} 类，需绕开。
 * </p>
 */
class FileReadStateRegistryTest {

	@TempDir
	Path dir;

	private Path file;

	/** 文件内容（setUp 写入，作为读取/校验基准） */
	private static final String CONTENT = "line1\nline2\n";

	@BeforeEach
	void setUp() throws Exception {
		file = dir.resolve("target.txt");
		Files.writeString(file, CONTENT);
	}

	@Test
	void notReadExistingFileIsNotRead() throws Exception {
		assertThat(FileReadStateRegistry.verify(file, Files.readString(file)))
			.isEqualTo(FileReadStateRegistry.VerifyResult.NOT_READ);
	}

	@Test
	void notReadMissingFileIsOk() {
		Path missing = dir.resolve("missing.txt");
		assertThat(FileReadStateRegistry.verify(missing, null)).isEqualTo(FileReadStateRegistry.VerifyResult.OK);
	}

	@Test
	void fullReadThenUnchangedContentIsOk() throws Exception {
		FileReadStateRegistry.recordFullRead(file, CONTENT);
		// 外部仅误改 mtime 未改内容（Windows 云同步/杀毒场景）：sleep + 重写相同内容刷新 mtime，内容兜底放行
		rewriteWithAdvancingMtime(CONTENT);
		assertThat(FileReadStateRegistry.verify(file, CONTENT)).isEqualTo(FileReadStateRegistry.VerifyResult.OK);
	}

	@Test
	void fullReadThenExternalModificationIsStale() throws Exception {
		FileReadStateRegistry.recordFullRead(file, CONTENT);
		rewriteWithAdvancingMtime("changed\n");
		assertThat(FileReadStateRegistry.verify(file, "changed\n")).isEqualTo(FileReadStateRegistry.VerifyResult.STALE);
	}

	@Test
	void partialReadThenMtimeChangeIsStale() throws Exception {
		FileReadStateRegistry.recordPartialRead(file);
		// 部分读取无内容基准，mtime 变新即判定被改（即使内容未变）
		rewriteWithAdvancingMtime(CONTENT);
		assertThat(FileReadStateRegistry.verify(file, CONTENT)).isEqualTo(FileReadStateRegistry.VerifyResult.STALE);
	}

	@Test
	void recordWriteThenEditIsOk() throws Exception {
		// 写入工具语义：先落盘再 recordWrite（记录内容必须与磁盘一致，方案 D 下两者不一致会被判 STALE）
		Files.writeString(file, "new content\n");
		FileReadStateRegistry.recordWrite(file, "new content\n");
		assertThat(FileReadStateRegistry.verify(file, Files.readString(file)))
			.isEqualTo(FileReadStateRegistry.VerifyResult.OK);
	}

	@Test
	void mtimeUnchangedButContentMismatchIsStale() throws Exception {
		// Bash 用 cp -p / touch -r 保留 mtime 改内容：磁盘 mtime 未变新，但调用方读到的内容与记录基准不一致
		FileReadStateRegistry.recordFullRead(file, CONTENT);
		assertThat(FileReadStateRegistry.verify(file, "changed\n")).isEqualTo(FileReadStateRegistry.VerifyResult.STALE);
	}

	@Test
	void mtimeUnchangedAndContentSameIsOk() throws Exception {
		// 防误伤对照：mtime 未变且内容一致（正常读取后自校验）仍应放行
		FileReadStateRegistry.recordFullRead(file, CONTENT);
		assertThat(FileReadStateRegistry.verify(file, CONTENT)).isEqualTo(FileReadStateRegistry.VerifyResult.OK);
	}

	/** sleep 后再写文件内容，确保新 mtime 严格晚于已记录 mtime（规避文件系统时间粒度与裁剪 JDK 限制） */
	private void rewriteWithAdvancingMtime(String content) throws Exception {
		Thread.sleep(1_500L);
		Files.writeString(file, content);
	}

}
