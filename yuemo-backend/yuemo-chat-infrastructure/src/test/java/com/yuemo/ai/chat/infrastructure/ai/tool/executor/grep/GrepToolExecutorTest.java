package com.yuemo.ai.chat.infrastructure.ai.tool.executor.grep;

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
import com.yuemo.ai.chat.domain.model.capability.tool.grep.GrepDecision;
import com.yuemo.ai.chat.domain.model.capability.tool.grep.GrepInput;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.GrepOutput;

/**
 * {@link GrepToolExecutor} 输出路径基准单元测试。
 * <p>
 * 验证「双基准」契约（对齐 Glob 工具）：遍历基于 searchRoot，输出基于 cwd：
 * </p>
 * <ul>
 * <li>searchRoot 为 cwd 子目录 → 输出<b>相对 cwd</b> 的路径（含子目录前缀，不再退化为纯文件名—— 原 bug：LLM 搜 skill
 * 目录时拿到纯文件名，照抄后前端按 cwd 解析失败）。</li>
 * <li>searchRoot 等于 cwd → 输出纯文件名（此时文件恰在 cwd 直下，纯文件名即 cwd 相对路径，语义正确）。</li>
 * <li>searchRoot 越出 cwd（同盘符 {@code ../}）→ 回退<b>绝对路径</b>；同时验证 content 行
 * {@code 盘符:/绝对路径:行号:内容} 中盘符冒号不会破坏 matchedFiles 提取。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GrepToolExecutorTest {

	@Mock
	private ToolCallRequest<?> request;

	@Mock
	private ToolConfigPort toolConfigPort;

	@Mock
	private StreamCallbacks streamCallbacks;

	private final GrepToolExecutor executor = new GrepToolExecutor();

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
		Files.createDirectories(cwd.resolve("skill"));
		Files.writeString(cwd.resolve("skill").resolve("generate.mjs"), "const API_KEY = 1;\n");
		Files.writeString(cwd.resolve("root.md"), "API_KEY here\n");
		Files.writeString(outside.resolve("other.md"), "API_KEY outside\n");
	}

	/** content 模式最小输入（仅 pattern + output_mode，行号默认开启） */
	private static GrepInput contentInput() {
		return new GrepInput("API_KEY", null, null, null, "content", null, null, null, null, null, null, null, null,
				null, null);
	}

	private ToolExecutionResult execute(Path cwdBase, Path searchRoot) {
		return executor.execute(new GrepDecision.SearchContent(cwdBase, searchRoot, "API_KEY", contentInput()), ctx);
	}

	@Test
	void searchRootIsCwdSubdirectoryOutputsCwdRelativePath() {
		ToolExecutionResult result = execute(cwd, cwd.resolve("skill"));

		assertThat(result.isSuccess()).isTrue();
		// 关键断言：带子目录前缀（原实现输出 generate.mjs:1: 纯文件名）
		assertThat(result.text()).startsWith("skill/generate.mjs:1:const API_KEY = 1;");
		assertThat(result.structured()).isInstanceOf(GrepOutput.class);
		assertThat(((GrepOutput) result.structured()).files()).containsExactly("skill/generate.mjs");
	}

	@Test
	void searchRootEqualsCwdOutputsBareFileName() {
		ToolExecutionResult result = execute(cwd, cwd);

		assertThat(result.isSuccess()).isTrue();
		// 文件在 cwd 直下，纯文件名即 cwd 相对路径，语义正确（cwd 下另有 skill/ 子目录文件，用 contains 断言避免遍历顺序不确定性）
		assertThat(result.text()).contains("root.md:1:API_KEY here");
		assertThat(((GrepOutput) result.structured()).files()).contains("root.md");
	}

	@Test
	void searchRootOutsideCwdFallsBackToAbsolutePath() {
		ToolExecutionResult result = execute(cwd, outside);

		String expectedAbs = outside.resolve("other.md").toString().replace('\\', '/');
		assertThat(result.isSuccess()).isTrue();
		// 越出 cwd → 绝对路径（正斜杠），LLM/前端无需基准即可解析
		assertThat(result.text()).startsWith(expectedAbs + ":1:API_KEY outside");
		// 盘符路径（D:/...）首个冒号是盘符分隔符，matchedFiles 提取须跳过（Windows 上验证）
		assertThat(((GrepOutput) result.structured()).files()).containsExactly(expectedAbs);
	}

}
