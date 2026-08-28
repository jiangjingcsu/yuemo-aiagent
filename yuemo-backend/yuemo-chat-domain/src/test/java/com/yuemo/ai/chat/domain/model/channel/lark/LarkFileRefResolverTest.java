package com.yuemo.ai.chat.domain.model.channel.lark;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link LarkFileRefResolver} 单元测试：从 markdown 正文提取候选本地文件/图片路径。
 * <p>
 * 覆盖：Windows 盘符 / file:/// / POSIX 绝对 / 相对路径+cwd 解析 / 无扩展名不识别 / 去重保序。 本策略只提取候选（不做 IO
 * 存在性校验——那由应用层 {@code Files.isRegularFile} 过滤）。
 * </p>
 */
@DisplayName("LarkFileRefResolver 本地文件路径识别")
class LarkFileRefResolverTest {

	private final LarkFileRefResolver resolver = new LarkFileRefResolver();

	@Test
	@DisplayName("识别 Windows 盘符绝对路径（带扩展名），不含扩展名的不识别")
	void extractsWindowsAbsoluteWithExtension() {
		List<String> out = resolver.extractCandidates("输出到 D:\\proj\\out\\tiger.png 完成", null);
		assertThat(out).containsExactly("D:/proj/out/tiger.png");

		// 无扩展名（目录/无类型词）不识别
		assertThat(resolver.extractCandidates("见 D:\\proj\\out\\ 目录", null)).isEmpty();
	}

	@Test
	@DisplayName("识别 file:/// 前缀绝对路径并剥离前缀")
	void extractsFilePrefixPath() {
		List<String> out = resolver.extractCandidates("见 file:///D:/a/b.txt 和 file:////tmp/x.png", null);
		assertThat(out).containsExactly("D:/a/b.txt", "/tmp/x.png");
	}

	@Test
	@DisplayName("识别 POSIX 绝对路径（带扩展名）")
	void extractsPosixAbsolute() {
		List<String> out = resolver.extractCandidates("读取 /tmp/output/logo.png", null);
		assertThat(out).containsExactly("/tmp/output/logo.png");
	}

	@Test
	@DisplayName("相对路径结合 cwd 解析为绝对路径；无 cwd 时跳过")
	void resolvesRelativeWithCwd() {
		String cwd = "D:/proj";
		List<String> out = resolver.extractCandidates("参见 src/utils/foo.ts:12", cwd);
		assertThat(out).containsExactly("D:/proj/src/utils/foo.ts");

		// 无 cwd：相对路径无法解析，跳过
		assertThat(resolver.extractCandidates("参见 src/utils/foo.ts", null)).isEmpty();
	}

	@Test
	@DisplayName("去重保序：同一路径出现多次只保留首次")
	void deduplicatesAndKeepsOrder() {
		List<String> out = resolver.extractCandidates("a.txt D:\\x\\a.txt 再 D:\\x\\a.txt D:\\x\\b.png", null);
		assertThat(out).containsExactly("D:/x/a.txt", "D:/x/b.png");
	}

	@Test
	@DisplayName("正文为空或纯文本时不提取任何路径")
	void emptyOrPlainTextReturnsEmpty() {
		assertThat(resolver.extractCandidates(null, null)).isEmpty();
		assertThat(resolver.extractCandidates("", null)).isEmpty();
		assertThat(resolver.extractCandidates("你好世界", null)).isEmpty();
	}

	@Test
	@DisplayName("识别深层 Windows 临时路径（含数字/连字符/~ 短名）")
	void extractsDeepWindowsTempPath() {
		String body = "生成文件：C:\\Users\\ADMINI~1\\AppData\\Local\\Temp\\yuemo-fileview-123.txt 完成";
		List<String> out = resolver.extractCandidates(body, null);
		assertThat(out).containsExactly("C:/Users/ADMINI~1/AppData/Local/Temp/yuemo-fileview-123.txt");
	}

	@Test
	@DisplayName("识别反引号包裹的本地路径（LLM 常用 `` `path`` 表示文件路径，markdown 渲染为代码块）")
	void extractsBacktickWrappedWindowsPath() {
		// 单反引号包裹（markdown 行内代码）
		assertThat(resolver.extractCandidates("图片已保存到 `D:\\proj\\out\\tiger.png`", null))
			.containsExactly("D:/proj/out/tiger.png");
		assertThat(resolver.extractCandidates("见 `C:/Users/x/a.txt` 内容", null)).containsExactly("C:/Users/x/a.txt");
		// 围栏代码块（独立一行 ``` 包裹路径）
		assertThat(resolver.extractCandidates("输出路径：\n```\nD:\\proj\\out\\logo.png\n```", null))
			.containsExactly("D:/proj/out/logo.png");
		// file:/// 反引号包裹
		assertThat(resolver.extractCandidates("见 `file:///D:/a/b.png`", null)).containsExactly("D:/a/b.png");
	}

	@Test
	@DisplayName("识别含下划线/破折号/点目录的复杂 Windows 路径（Agnes Image 等工具产出的真实路径形态）")
	void extractsComplexWindowsPathWithUnderscoresAndDashes() {
		// 围栏代码块：真实 Agnes Image 工具生成的海报路径（含 _ 下划线、- 破折号、.yuemoagent 点目录）
		String body = "## 任务完成报告\n\n### 生成的海报\n\n**图片路径**：\n```\n"
				+ "D:\\anti_workspace\\yuemo-agenttest\\.yuemoagent\\skills\\agnes-image-flash\\output\\20260819-033926-Professional-cosplay.png"
				+ "\n```\n\n**图片信息**：PNG 格式，4.0 MB";
		List<String> out = resolver.extractCandidates(body, null);
		assertThat(out).containsExactly(
				"D:/anti_workspace/yuemo-agenttest/.yuemoagent/skills/agnes-image-flash/output/20260819-033926-Professional-cosplay.png");
	}

}
