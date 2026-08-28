package com.yuemo.ai.chat.infrastructure.ai.tool.filter;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;

/**
 * {@link Bm25ContentFilter} 相关性过滤单元测试。
 * <p>
 * 覆盖：query 相关块保留 / 无关块剔除、无 query 时页面元数据兜底、CJK query 命中中文块、topK 截断。
 * </p>
 */
@DisplayName("BM25 内容过滤")
class Bm25ContentFilterTest {

	private final Bm25ContentFilter filter = new Bm25ContentFilter();

	/** 默认配置（threshold=1.0，topK=10，与 application.yml 默认一致） */
	private static final ToolConfigPort.Web.Fetch.Filter CFG = new ToolConfigPort.Web.Fetch.Filter("none",
			new ToolConfigPort.Web.Fetch.Filter.Pruning(0.48, "fixed", 0),
			new ToolConfigPort.Web.Fetch.Filter.Bm25(1.0, 10), 20_000);

	@Test
	void query相关块保留无关块剔除() {
		String html = """
				<html><head><title>Spring Docs</title></head><body>
				  <p>This page covers the core container and dependency injection concepts in detail.</p>
				  <p>Spring provides a comprehensive configuration model for Java enterprise applications.</p>
				  <p>The security module handles authentication and authorization for your application.</p>
				  <p>This unrelated paragraph talks about cooking recipes and kitchen equipment.</p>
				</body></html>
				""";

		String result = filter.filter(html, "Spring dependency injection", CFG);

		// 命中 query 的段落保留
		assertThat(result).contains("dependency injection").contains("configuration model");
		// 与 query 无关的段落剔除
		assertThat(result).doesNotContain("cooking").doesNotContain("kitchen");
	}

	@Test
	void 无query时用页面元数据兜底() {
		String html = """
				<html><head>
				  <title>Java Threading Guide</title>
				  <meta name="description" content="Thread safety and concurrency in Java">
				</head><body>
				  <p>Thread safety relies on synchronization and locks in Java.</p>
				  <p>The following recipe explains how to bake a chocolate cake at home.</p>
				</body></html>
				""";

		String result = filter.filter(html, null, CFG);

		// 元数据（title/description）兜底为 query → 相关块保留
		assertThat(result).contains("synchronization");
		// 无关块剔除
		assertThat(result).doesNotContain("cake").doesNotContain("bake");
	}

	@Test
	void CJK查询命中中文块() {
		String html = """
				<html><body>
				  <p>线程安全可以通过同步锁机制实现，保证多线程并发访问时的数据一致性。</p>
				  <p>这篇文章主要介绍烘焙面包的步骤和配方，与并发编程无关。</p>
				</body></html>
				""";

		String result = filter.filter(html, "线程安全", CFG);

		// CJK 单字补充分词使中文块命中 query
		assertThat(result).contains("线程安全");
		// 无关中文块剔除
		assertThat(result).doesNotContain("烘焙");
	}

	@Test
	void topK截断最多保留指定块数() {
		// 极低阈值下 4 块全部命中 query，topK=2 只保留文档原序前两块
		ToolConfigPort.Web.Fetch.Filter cfg = new ToolConfigPort.Web.Fetch.Filter("none",
				new ToolConfigPort.Web.Fetch.Filter.Pruning(0.48, "fixed", 0),
				new ToolConfigPort.Web.Fetch.Filter.Bm25(0.01, 2), 20_000);
		String html = """
				<html><body>
				  <p>Spring first paragraph with alpha marker.</p>
				  <p>Spring second paragraph with beta marker.</p>
				  <p>Spring third paragraph with gamma marker.</p>
				  <p>Spring fourth paragraph with delta marker.</p>
				</body></html>
				""";

		String result = filter.filter(html, "Spring", cfg);

		// 保留前两个分块
		assertThat(result).contains("alpha").contains("beta");
		// 后续分块被 topK 截断
		assertThat(result).doesNotContain("gamma").doesNotContain("delta");
	}

	@Test
	void 空输入与无query元数据均返回空串() {
		assertThat(filter.filter(null, "q", CFG)).isEmpty();
		assertThat(filter.filter("   ", "q", CFG)).isEmpty();
		// 无 query 且页面无任何元数据 → 空
		assertThat(filter.filter("<html><body><p>nothing here</p></body></html>", null, CFG)).isEmpty();
	}

	@Test
	void 策略名为bm25() {
		assertThat(filter.name()).isEqualTo("bm25");
	}

}
