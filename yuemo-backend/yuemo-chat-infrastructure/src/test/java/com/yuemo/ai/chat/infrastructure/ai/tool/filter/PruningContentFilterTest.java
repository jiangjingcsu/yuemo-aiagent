package com.yuemo.ai.chat.infrastructure.ai.tool.filter;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;

/**
 * {@link PruningContentFilter} 启发式剪枝单元测试。
 * <p>
 * 覆盖：excluded 标签整体移除、preserve 白名单无条件保留、高链接密度噪声容器按评分剪除、 minWordThreshold 删除短块、空输入不抛错。
 * </p>
 */
@DisplayName("Pruning 内容过滤")
class PruningContentFilterTest {

	private final PruningContentFilter filter = new PruningContentFilter();

	/** 默认配置（threshold=0.48 fixed，minWordThreshold=0，与 application.yml 默认一致） */
	private static final ToolConfigPort.Web.Fetch.Filter CFG = new ToolConfigPort.Web.Fetch.Filter("none",
			new ToolConfigPort.Web.Fetch.Filter.Pruning(0.48, "fixed", 0),
			new ToolConfigPort.Web.Fetch.Filter.Bm25(1.0, 10), 20_000);

	@Test
	void excluded标签与噪声容器被剪除且正文保留() {
		// comment-wrapper 为无文本的空容器：density=0 + class 命中"comment"扣分 → 评分 0.25 < 0.48 被剪除
		String html = """
				<html><body>
				  <nav><a href="/">首页</a><a href="/about">关于</a></nav>
				  <article><h1>核心标题</h1><p>这是正文第一段内容，用于验证正文被保留下来。</p></article>
				  <div class="comment-wrapper"><div class="comment-item"></div><div class="comment-item"></div></div>
				</body></html>
				""";

		String result = filter.filter(html, null, CFG);

		// article 命中 preserve 白名单，整体保留
		assertThat(result).contains("核心标题").contains("正文第一段");
		// nav 属 excluded 标签，整棵移除
		assertThat(result).doesNotContain("首页").doesNotContain("关于");
		// 空噪声容器评分低于阈值被剪除（结构断言：整块 HTML 消失）
		assertThat(result).doesNotContain("comment-wrapper");
	}

	@Test
	void minWordThreshold删除短块保留长块() {
		// 配置 minWordThreshold=4
		ToolConfigPort.Web.Fetch.Filter cfg = new ToolConfigPort.Web.Fetch.Filter("none",
				new ToolConfigPort.Web.Fetch.Filter.Pruning(0.48, "fixed", 4),
				new ToolConfigPort.Web.Fetch.Filter.Bm25(1.0, 10), 20_000);
		String html = """
				<html><body>
				  <div class="x"><p>tiny</p></div>
				  <div><p>alpha beta gamma delta epsilon zeta</p></div>
				</body></html>
				""";

		String result = filter.filter(html, null, cfg);

		// 短块（词数 1 < 4）被删除；长块保留
		assertThat(result).doesNotContain("tiny");
		assertThat(result).contains("epsilon");
	}

	@Test
	void 空输入与无body返回空串不抛错() {
		assertThat(filter.filter(null, null, CFG)).isEmpty();
		assertThat(filter.filter("   ", null, CFG)).isEmpty();
		assertThat(filter.filter("不包含 body 的裸文本", null, CFG)).isEmpty();
	}

	@Test
	void 策略名为pruning() {
		assertThat(filter.name()).isEqualTo("pruning");
	}

}
