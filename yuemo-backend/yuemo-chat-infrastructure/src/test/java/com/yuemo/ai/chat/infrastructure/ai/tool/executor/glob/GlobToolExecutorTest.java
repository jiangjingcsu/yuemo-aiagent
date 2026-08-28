package com.yuemo.ai.chat.infrastructure.ai.tool.executor.glob;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.glob.GlobDecision;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.GlobOutput;

/**
 * {@link GlobToolExecutor} 输出路径基准单元测试。
 * <p>
 * 覆盖「相对 cwd」基准下越出 cwd（同盘符 {@code ../}）回退绝对路径的行为，对齐 {@code GrepToolExecutor}： 越出 cwd
 * 时返回绝对路径，保证 LLM/前端无需基准即可解析。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GlobToolExecutorTest {

	@Mock
	private ToolCallRequest<?> request;

	@Mock
	private ToolConfigPort toolConfigPort;

	@Mock
	private StreamCallbacks streamCallbacks;

	private final GlobToolExecutor executor = new GlobToolExecutor();

	/** cwd（输出路径的相对化基准） */
	@TempDir
	Path cwd;

	/** cwd 之外的搜索根（同盘符兄弟目录，触发 ../ 回退绝对路径） */
	@TempDir
	Path outside;

	private ToolExecutionContext ctx;

	@BeforeEach
	void setUp() throws IOException {
		ctx = new ToolExecutionContext(request, toolConfigPort, streamCallbacks);
		Files.writeString(cwd.resolve("root.md"), "hi");
		Files.writeString(outside.resolve("other.md"), "hi");
	}

	@Test
	void searchRootInsideCwdOutputsCwdRelativePath() {
		GlobDecision.SearchFiles d = new GlobDecision.SearchFiles(cwd, cwd, "*.md", null, Integer.MAX_VALUE);
		ToolExecutionResult result = executor.execute(d, ctx);

		assertThat(result.isSuccess()).isTrue();
		assertThat(((GlobOutput) result.structured()).files()).containsExactly("root.md");
	}

	@Test
	void searchRootOutsideCwdFallsBackToAbsolutePath() {
		GlobDecision.SearchFiles d = new GlobDecision.SearchFiles(cwd, outside, "*.md", null, Integer.MAX_VALUE);
		ToolExecutionResult result = executor.execute(d, ctx);

		String expectedAbs = outside.resolve("other.md").toString().replace('\\', '/');
		assertThat(result.isSuccess()).isTrue();
		// 越出 cwd → 绝对路径（正斜杠），LLM/前端无需基准即可解析
		assertThat(((GlobOutput) result.structured()).files()).containsExactly(expectedAbs);
	}

}