package com.yuemo.ai.chat.infrastructure.ai.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.log.ExtraLogExecutor;

/**
 * {@link LlmHttpTrafficLogger} 单元测试。
 * <p>
 * 验证统一异步执行器（{@link ExtraLogExecutor}）落盘的核心行为：logRequest/logResponse 组装段落并异步写入
 * {@code logs/llm-http/llm-http-<日期>.log}；以及总开关关闭短路、body 空短路、request/response 独立开关、
 * 并发提交不交错损坏、body 原样输出等场景。
 * </p>
 * <p>
 * 日志为异步写入，断言前先 {@code destroy()} 触发排空（join），使写线程同步落盘后再校验。
 * </p>
 */
@DisplayName("LlmHttpTrafficLogger 统一异步 LLM 流量日志")
class LlmHttpTrafficLoggerTest {

	/** 每个测试独立的异步执行器（统一落盘，测试结束销毁） */
	private ExtraLogExecutor executor;

	@TempDir
	static Path tempDir;

	/** 每个测试独立 BASE_DIR 的序号（日志为全局单文件，各测试需目录隔离） */
	private static int baseSeq = 0;

	@BeforeEach
	void setUp() {
		// 显式重置 BASE_DIR 到 tempDir 下的独立子目录，避免写污染真实目录
		WorkspaceLayout.resetBaseDirForTest(tempDir.resolve("log-base-" + (baseSeq++)));
		executor = new ExtraLogExecutor();
	}

	@AfterEach
	void tearDown() {
		executor.destroy();
	}

	@Test
	@DisplayName("logRequest ×2 + logResponse：单文件含 2 个 REQUEST 段 + 1 个 RESPONSE 段")
	void should_append_request_and_response_to_single_daily_file() throws IOException {
		LlmHttpTrafficLogger logger = newLogger(true);

		logger.logRequest("POST", URI.create("https://api.openai.com/v1/chat/completions"), "{\"model\":\"gpt-4\"}");
		logger.logRequest("POST", URI.create("https://api.deepseek.com/v1/chat/completions"),
				"{\"model\":\"deepseek-chat\"}");
		logger.logResponse(URI.create("https://api.openai.com/v1/chat/completions"),
				"{\"id\":\"chatcmpl-1\",\"choices\":[]}");
		executor.destroy(); // 排空，保证异步落盘完成

		Path file = logFile();
		assertThat(file).exists();
		String content = readAndNormalize(file);
		// 2 个 REQUEST 段 + 1 个 RESPONSE 段（split 后含首段共 N+1 段）
		assertThat(content.split("REQUEST", -1)).hasSize(3);
		assertThat(content.split("RESPONSE", -1)).hasSize(2);
		// 三个 URL 都出现
		assertThat(content).contains("https://api.openai.com/v1/chat/completions");
		assertThat(content).contains("https://api.deepseek.com/v1/chat/completions");
		// 三份 body 都被缩进输出
		assertThat(content).contains("\"gpt-4\"");
		assertThat(content).contains("\"deepseek-chat\"");
		assertThat(content).contains("\"chatcmpl-1\"");
	}

	@Test
	@DisplayName("enabled=false 时 logRequest/logResponse 立即返回，无文件产生")
	void should_short_circuit_when_disabled() throws IOException {
		LlmHttpTrafficLogger logger = newLogger(false);

		logger.logRequest("POST", URI.create("https://api.openai.com/v1/chat/completions"), "{\"model\":\"gpt-4\"}");
		logger.logResponse(URI.create("https://api.openai.com/v1/chat/completions"),
				"{\"id\":\"chatcmpl-1\",\"choices\":[]}");
		executor.destroy();

		// enabled=false 时所有方法立即返回，不产生文件
		assertThat(logFile()).doesNotExist();
		assertThat(logger.isEnabled()).isFalse();
	}

	@Test
	@DisplayName("body 为 null/空时 logRequest/logResponse 不写入（无文件产生）")
	void should_not_write_when_body_blank() throws IOException {
		LlmHttpTrafficLogger logger = newLogger(true);

		logger.logRequest("POST", URI.create("https://api.openai.com/v1/chat/completions"), null);
		logger.logRequest("POST", URI.create("https://api.openai.com/v1/chat/completions"), "");
		logger.logResponse(URI.create("https://api.openai.com/v1/chat/completions"), null);
		logger.logResponse(URI.create("https://api.openai.com/v1/chat/completions"), "");
		executor.destroy();

		assertThat(logFile()).doesNotExist();
	}

	@Test
	@DisplayName("文件格式：统一头（来源#段）+ METHOD/URL + body 原样单行 + 段间空行")
	void should_format_file_with_unified_header_and_raw_body() throws IOException {
		LlmHttpTrafficLogger logger = newLogger(true);

		logger.logRequest("POST", URI.create("https://api.openai.com/v1/chat/completions"), "{\"model\":\"gpt-4\"}");
		logger.logResponse(URI.create("https://api.openai.com/v1/chat/completions"),
				"{\"id\":\"chatcmpl-1\",\"choices\":[]}");
		executor.destroy();

		Path file = logFile();
		String content = readAndNormalize(file);
		// 统一异步执行器格式：来源#段 + METHOD/URL + 原样 body
		assertThat(content).contains("LlmHttpTrafficLogger#REQUEST");
		assertThat(content).contains("LlmHttpTrafficLogger#RESPONSE");
		assertThat(content).contains("METHOD=POST URL=https://api.openai.com/v1/chat/completions");
		// body 原样输出：原始单行 JSON 不被展开为多行（无缩进空白，直接以原格式落盘）
		assertThat(content).contains("{\"model\":\"gpt-4\"}");
		assertThat(content).contains("{\"id\":\"chatcmpl-1\",\"choices\":[]}");
		// 段间空行：文件中存在连续两个换行符（REQUEST 段后、RESPONSE 段后均有空行）
		assertThat(content).contains("\n\n");
	}

	@Test
	@DisplayName("request/response 独立开关：总开关开启 + request 关时仅写 RESPONSE，不写 REQUEST")
	void should_respect_request_switch_independently() throws IOException {
		LlmHttpTrafficLogger logger = newLogger(true, Boolean.FALSE, Boolean.TRUE);

		logger.logRequest("POST", URI.create("https://api.openai.com/v1/chat/completions"), "{\"model\":\"gpt-4\"}");
		logger.logResponse(URI.create("https://api.openai.com/v1/chat/completions"),
				"{\"id\":\"chatcmpl-1\",\"choices\":[]}");
		executor.destroy();

		Path file = logFile();
		String content = readAndNormalize(file);
		// 只写 RESPONSE 段，REQUEST 段被 request 独立开关拦截
		assertThat(content).contains("LlmHttpTrafficLogger#RESPONSE");
		assertThat(content).doesNotContain("LlmHttpTrafficLogger#REQUEST");
		assertThat(content).contains("chatcmpl-1");
	}

	@Test
	@DisplayName("request/response 独立开关：总开关开启 + response 关时仅写 REQUEST，不写 RESPONSE")
	void should_respect_response_switch_independently() throws IOException {
		LlmHttpTrafficLogger logger = newLogger(true, Boolean.TRUE, Boolean.FALSE);

		logger.logRequest("POST", URI.create("https://api.openai.com/v1/chat/completions"), "{\"model\":\"gpt-4\"}");
		logger.logResponse(URI.create("https://api.openai.com/v1/chat/completions"),
				"{\"id\":\"chatcmpl-1\",\"choices\":[]}");
		executor.destroy();

		Path file = logFile();
		String content = readAndNormalize(file);
		// 只写 REQUEST 段，RESPONSE 段被 response 独立开关拦截
		assertThat(content).contains("LlmHttpTrafficLogger#REQUEST");
		assertThat(content).doesNotContain("LlmHttpTrafficLogger#RESPONSE");
		assertThat(content).contains("gpt-4");
	}

	@Test
	@DisplayName("总开关关闭时即使单方向开关开启也不写（request/response 均受总开关约束）")
	void should_respect_master_switch_even_when_direction_on() throws IOException {
		LlmHttpTrafficLogger logger = newLogger(false, Boolean.TRUE, Boolean.TRUE);

		logger.logRequest("POST", URI.create("https://api.openai.com/v1/chat/completions"), "{\"model\":\"gpt-4\"}");
		logger.logResponse(URI.create("https://api.openai.com/v1/chat/completions"),
				"{\"id\":\"chatcmpl-1\",\"choices\":[]}");
		executor.destroy();

		assertThat(logFile()).doesNotExist();
	}

	@Test
	@DisplayName("body 非 JSON 时仍原样写入（不解析、不美化）")
	void should_write_raw_body_when_not_json() throws IOException {
		LlmHttpTrafficLogger logger = newLogger(true);

		// 非合法 JSON body（厂商私有协议文本）
		logger.logRequest("POST", URI.create("https://api.example.com/v1/chat"), "not-a-json-body");
		logger.logResponse(URI.create("https://api.example.com/v1/chat"), "raw-not-json");
		executor.destroy();

		Path file = logFile();
		String content = readAndNormalize(file);
		assertThat(content).contains("not-a-json-body");
		assertThat(content).contains("raw-not-json");
	}

	@Test
	@DisplayName("isLlmChatEndpoint：chat/messages 端点判定")
	void should_classify_llm_chat_endpoint() {
		assertThat(LlmHttpTrafficLogger.isLlmChatEndpoint(URI.create("https://api.openai.com/v1/chat/completions")))
			.isTrue();
		assertThat(LlmHttpTrafficLogger.isLlmChatEndpoint(URI.create("http://localhost:11434/api/chat"))).isTrue();
		assertThat(LlmHttpTrafficLogger.isLlmChatEndpoint(URI.create("https://api.anthropic.com/v1/messages")))
			.isTrue();
		assertThat(LlmHttpTrafficLogger.isLlmChatEndpoint(URI.create("https://api.example.com/v1/embeddings")))
			.isFalse();
		assertThat(LlmHttpTrafficLogger.isLlmChatEndpoint(null)).isFalse();
	}

	@Test
	@DisplayName("并发多线程提交到共享执行器：各段完整不交错损坏，REQUEST/RESPONSE 段计数正确")
	void should_append_concurrent_sections_to_single_file_without_corruption() throws Exception {
		int threadCount = 8;
		LlmHttpTrafficLogger logger = newLogger(true);
		ExecutorService pool = Executors.newFixedThreadPool(threadCount);
		CountDownLatch ready = new CountDownLatch(threadCount);
		CountDownLatch start = new CountDownLatch(1);
		try {
			IntStream.range(0, threadCount).forEach(i -> pool.submit(() -> {
				ready.countDown();
				try {
					start.await();
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					return;
				}
				logger.logRequest("POST", URI.create("https://api.example.com/v1/chat/completions"),
						"{\"model\":\"ses_c" + i + "\"}");
				logger.logResponse(URI.create("https://api.example.com/v1/chat/completions"),
						"{\"id\":\"resp_c" + i + "\"}");
			}));
			ready.await(5, TimeUnit.SECONDS);
			start.countDown();
			pool.shutdown();
			assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			pool.shutdownNow();
		}
		executor.destroy();

		// 单写线程串行落盘：所有线程的 body 都完整写入（无交错损坏）
		Path file = logFile();
		String content = readAndNormalize(file);
		for (int i = 0; i < threadCount; i++) {
			assertThat(content).contains("\"ses_c" + i + "\"");
			assertThat(content).contains("\"resp_c" + i + "\"");
		}
		// REQUEST / RESPONSE 各出现 threadCount 次（段边界完整闭合）
		assertThat(content.split("REQUEST", -1)).hasSize(threadCount + 1);
		assertThat(content.split("RESPONSE", -1)).hasSize(threadCount + 1);
	}

	/** 构造测试用 logger 实例：request/response 独立开关默认均开启（对齐 yml 默认），仅传总开关 */
	private LlmHttpTrafficLogger newLogger(boolean enabled) {
		return newLogger(enabled, Boolean.TRUE, Boolean.TRUE);
	}

	/** 构造测试用 logger 实例（mock 配置快照使总开关与 request/response 独立开关返回指定值，复用当前测试的异步执行器） */
	private LlmHttpTrafficLogger newLogger(boolean enabled, Boolean request, Boolean response) {
		BusinessConfigHolder holder = mock(BusinessConfigHolder.class);
		BusinessConfigSnapshot snapshot = mock(BusinessConfigSnapshot.class);
		ChatSettings.ChatSection chat = mock(ChatSettings.ChatSection.class);
		ChatSettings.Debug debug = mock(ChatSettings.Debug.class);
		when(holder.current()).thenReturn(snapshot);
		when(snapshot.chat()).thenReturn(chat);
		when(chat.debug()).thenReturn(debug);
		when(debug.llmHttpEnabled()).thenReturn(enabled);
		when(debug.llmHttpRequestEnabled()).thenReturn(request);
		when(debug.llmHttpResponseEnabled()).thenReturn(response);
		return new LlmHttpTrafficLogger(holder, executor);
	}

	/** 计算当前测试对应的全局日志文件：{@code <baseDir>/logs/llm-http/llm-http-<今天>.log} */
	private static Path logFile() {
		return WorkspaceLayout.llmHttpLogFile(LocalDate.now());
	}

	/** 读取文件并归一化换行符为 \n，便于跨平台断言 */
	private static String readAndNormalize(Path file) throws IOException {
		return Files.readString(file).replace("\r\n", "\n");
	}

}
