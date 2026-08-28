package com.yuemo.ai.chat.infrastructure.log;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

/**
 * {@link ExtraLogExecutor} 单元测试。
 * <p>
 * 验证异步落盘到按日文件（{@code ~/.yuemoagent/logs/extra-log/extra-<日期>.log}，与 llm-http
 * 同级）、记录包含「来源类#来源方法 + 内容」、多条记录由单写线程保序、destroy 后排空不丢尾部记录等核心行为。
 * </p>
 * <p>
 * 每个测试 {@code @BeforeEach} 重置 {@code WorkspaceLayout} 的 BASE_DIR 到独立子目录，隔离日志文件，避免跨测试污染。
 * </p>
 */
@DisplayName("ExtraLogExecutor 异步按日额外日志")
class ExtraLogExecutorTest {

	@TempDir
	static Path tempDir;

	/** 每个测试独立 BASE_DIR 的序号（日志为全局单文件，各测试需目录隔离） */
	private static int baseSeq = 0;

	@BeforeEach
	void isolateBaseDir() {
		WorkspaceLayout.resetBaseDirForTest(tempDir.resolve("log-base-" + (baseSeq++)));
	}

	@Test
	@DisplayName("record 后异步写入当天日期文件，含来源类#方法与内容")
	void should_write_record_to_daily_file() throws Exception {
		ExtraLogExecutor executor = new ExtraLogExecutor();
		try {
			executor.record(ExtraLogExecutorTest.class, "parseFacts", "LLM 提取 JSON 解析失败: error=x, raw=```json...```");

			Path file = logFile();
			assertThat(file.getFileName().toString()).startsWith("extra-").endsWith(".log");
			awaitContains(file, "ExtraLogExecutorTest#parseFacts");
			awaitContains(file, "LLM 提取 JSON 解析失败: error=x, raw=```json...```");
			awaitContains(file, "════════");
		}
		finally {
			executor.destroy();
		}
	}

	@Test
	@DisplayName("文件路径与 llm-http 同级：~/.yuemoagent/logs/extra-log/extra-<日期>.log")
	void should_locate_file_alongside_llm_http() throws Exception {
		ExtraLogExecutor executor = new ExtraLogExecutor();
		try {
			executor.record(ExtraLogExecutorTest.class, "locate", "hello");

			Path file = logFile();
			awaitContains(file, "hello");
			// 与 llm-http 同一 logs 根目录，各占一个子目录（extra-log/ 与 llm-http/ 并列）
			assertThat(file.getParent()).isEqualTo(WorkspaceLayout.baseDir().resolve("logs").resolve("extra-log"));
			assertThat(file.getParent().getParent()).isEqualTo(WorkspaceLayout.llmHttpLogsDir().getParent());
			assertThat(file.getParent()).isNotEqualTo(WorkspaceLayout.llmHttpLogsDir());
		}
		finally {
			executor.destroy();
		}
	}

	@Test
	@DisplayName("多条记录由单写线程保序写入")
	void should_preserve_order() throws Exception {
		ExtraLogExecutor executor = new ExtraLogExecutor();
		try {
			for (int i = 0; i < 5; i++) {
				executor.record(ExtraLogExecutorTest.class, "order", "record-" + i);
			}
			Path file = logFile();
			awaitContains(file, "record-4");
			String content = Files.readString(file);
			int last = -1;
			for (int i = 0; i < 5; i++) {
				int idx = content.indexOf("record-" + i);
				assertThat(idx).isGreaterThan(last);
				last = idx;
			}
		}
		finally {
			executor.destroy();
		}
	}

	@Test
	@DisplayName("指定 LLM_HTTP 目标：写入 logs/llm-http/llm-http-<日期>.log")
	void should_write_to_llm_http_target() throws Exception {
		ExtraLogExecutor executor = new ExtraLogExecutor();
		try {
			executor.record(WorkspaceLayout.LogTarget.LLM_HTTP, ExtraLogExecutorTest.class, "logRequest",
					"METHOD=POST URL=https://api.openai.com/v1/chat/completions");
			executor.destroy();

			// 落在 llm-http 子目录的按日文件，而非 extra 文件
			assertThat(WorkspaceLayout.llmHttpLogFile(LocalDate.now())).exists();
			assertThat(Files.readString(WorkspaceLayout.llmHttpLogFile(LocalDate.now())))
				.contains("ExtraLogExecutorTest#logRequest");
			assertThat(WorkspaceLayout.extraLogFile(LocalDate.now())).doesNotExist();
		}
		finally {
			executor.destroy();
		}
	}

	@Test
	@DisplayName("destroy 有界等待排空完成：返回时尾部记录已落盘（不丢尾部日志）")
	void should_drain_on_destroy() throws Exception {
		ExtraLogExecutor executor = new ExtraLogExecutor();
		executor.record(ExtraLogExecutorTest.class, "drain", "tail-record");
		executor.destroy();

		// destroy() 内部 join 等写线程排空：返回时记录已同步落盘，无需轮询
		assertThat(logFile()).exists();
		assertThat(Files.readString(logFile())).contains("tail-record");
	}

	/** 当前测试对应的额外日志文件：{@code <baseDir>/logs/extra-log/extra-<今天>.log} */
	private static Path logFile() {
		return WorkspaceLayout.extraLogFile(LocalDate.now());
	}

	/** 轮询等待文件内容包含期望片段（异步写入，需带超时） */
	private static void awaitContains(Path file, String fragment) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (System.nanoTime() < deadline) {
			if (Files.exists(file) && Files.readString(file).contains(fragment)) {
				return;
			}
			Thread.sleep(20);
		}
		assertThat(Files.exists(file) ? Files.readString(file) : "<文件不存在>").contains(fragment);
	}

}
