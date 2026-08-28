package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.SerpEngineConfig;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.SerpEngineConfig.SerpSelectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link SerpParser} 单元测试。
 * <p>
 * 覆盖配置驱动解析器的核心逻辑：HTML 结果块抓取、验证码检测、extraBlockSelectors 检测、 canonical URL 解析 （属性在 a 标签 /
 * 祖先容器 / 空 / 非 http）、广告过滤、空内容兜底。 不启动 Spring 容器、不发网络请求。
 * </p>
 */
@DisplayName("SerpParser 配置驱动 SERP 解析器")
class SerpParserTest {

	/** 构造百度风格配置（含 mu canonical + timeout-button extra-block） */
	private static SerpEngineConfig baiduConfig() {
		SerpSelectors selectors = new SerpSelectors("div.passMod_dialog-wrapper",
				List.of("#content_left div.result.c-container"), "h3", "a[href]", "div.c-abstract",
				List.of("[class*='content-right_']"), List.of("[data-tuiguang]"), List.of("广告", "推广"));
		return new SerpEngineConfig("baidu", "百度", "https://www.baidu.com/s", "wd", Map.of("ie", "utf-8", "f", "8"),
				selectors, "mu", List.of("button.timeout-button"), 15000, null);
	}

	/** 构造必应风格配置（无 canonical、无 extra-block） */
	private static SerpEngineConfig bingConfig() {
		SerpSelectors selectors = new SerpSelectors("div#captcha, div.banUrlCaptcha", List.of("#b_results li.b_algo"),
				"h2", "a[href]", "div.b_caption p", List.of("div.b_caption"), List.of("li.b_ad"),
				List.of("Ad", "Sponsored"));
		return new SerpEngineConfig("bing", "必应", "https://cn.bing.com/search", "q", Map.of("setlang", "zh-CN"),
				selectors, null, null, 15000, null);
	}

	/** 构造 360 风格配置（canonical=data-mdurl，属性在 a 标签上） */
	private static SerpEngineConfig so360Config() {
		SerpSelectors selectors = new SerpSelectors("div.captcha", List.of("li.res-list"), "h3.res-title", "a[href]",
				"p.res-desc", List.of("span.res-list-summary"), List.of("div.g-mohe"), List.of("广告"));
		return new SerpEngineConfig("so360", "360搜索", "https://www.so.com/s", "q", Map.of("ie", "utf-8"), selectors,
				"data-mdurl", null, 15000, null);
	}

	@Nested
	@DisplayName("parse(html) 模板方法主流程")
	class ParseTest {

		@Test
		@DisplayName("百度 HTML：提取标题/URL/摘要，并使用 mu 属性作为 canonical URL 避开 baidu.com/link?url= 重定向")
		void parse_baiduHtmlWithMuCanonical() {
			// mu 属性放在结果块容器 .c-container 上，值是真实目标 URL（避开 baidu.com/link?url=... 重定向）
			String html = """
					<html><body>
					<div id="content_left">
						<div class="result c-container" mu="https://example.com/article/123">
							<h3><a href="https://www.baidu.com/link?url=abc">百度文章标题</a></h3>
							<div class="c-abstract">这是摘要内容</div>
						</div>
					</div>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(baiduConfig()).parse(html);

			assertThat(results).hasSize(1);
			assertThat(results.get(0).title()).isEqualTo("百度文章标题");
			assertThat(results.get(0).url()).isEqualTo("https://example.com/article/123");
			assertThat(results.get(0).snippet()).isEqualTo("这是摘要内容");
			assertThat(results.get(0).rank()).isEqualTo(1);
		}

		@Test
		@DisplayName("必应 HTML：无 canonical 属性时使用 href")
		void parse_bingHtmlWithoutCanonicalUsesHref() {
			String html = """
					<html><body>
					<ol id="b_results">
						<li class="b_algo">
							<h2><a href="https://example.com/page">必应标题</a></h2>
							<div class="b_caption"><p>必应摘要</p></div>
						</li>
					</ol>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(bingConfig()).parse(html);

			assertThat(results).hasSize(1);
			assertThat(results.get(0).title()).isEqualTo("必应标题");
			assertThat(results.get(0).url()).isEqualTo("https://example.com/page");
			assertThat(results.get(0).snippet()).isEqualTo("必应摘要");
		}

		@Test
		@DisplayName("360 HTML：data-mdurl 属性在 a 标签上时也能正确读取")
		void parse_so360DataMdurlOnAnchor() {
			String html = """
					<html><body>
					<ul>
						<li class="res-list">
							<h3 class="res-title"><a href="https://www.so.com/link?jump=xyz" data-mdurl="https://target.com/page">360 标题</a></h3>
							<p class="res-desc">360 摘要</p>
						</li>
					</ul>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(so360Config()).parse(html);

			assertThat(results).hasSize(1);
			assertThat(results.get(0).url()).isEqualTo("https://target.com/page");
		}

		@Test
		@DisplayName("广告条目（命中 [data-tuiguang] 选择器）应被跳过")
		void parse_adItemStrippedByAdMarkerSelector() {
			String html = """
					<html><body>
					<div id="content_left">
						<div class="result c-container" data-tuiguang="1" mu="https://ad.com/promo">
							<h3><a href="https://ad.com/promo">广告条目</a></h3>
							<div class="c-abstract">广告内容</div>
						</div>
						<div class="result c-container" mu="https://organic.com/page">
							<h3><a href="https://www.baidu.com/link?url=ok">正常条目</a></h3>
							<div class="c-abstract">正常内容</div>
						</div>
					</div>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(baiduConfig()).parse(html);

			assertThat(results).hasSize(1);
			assertThat(results.get(0).title()).isEqualTo("正常条目");
		}

		@Test
		@DisplayName("广告条目（span 文本命中广告标记列表）应被跳过")
		void parse_adItemStrippedByAdTextMarker() {
			// [data-tuiguang] 不命中，但 span 文本是"广告"
			String html = """
					<html><body>
					<div id="content_left">
						<div class="result c-container" mu="https://ad2.com/p">
							<h3><a href="https://ad2.com/p">推广条目</a></h3>
							<span>广告</span>
							<div class="c-abstract">推广内容</div>
						</div>
						<div class="result c-container" mu="https://real.com/p">
							<h3><a href="https://real.com/p">真实条目</a></h3>
							<div class="c-abstract">真实内容</div>
						</div>
					</div>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(baiduConfig()).parse(html);

			assertThat(results).hasSize(1);
			assertThat(results.get(0).title()).isEqualTo("真实条目");
		}

		@Test
		@DisplayName("去重：同一 URL 多次出现只保留首次，rank 重新分配为 1..N")
		void parse_dedupSameUrlKeepsFirstReranksSequentially() {
			String html = """
					<html><body>
					<div id="content_left">
						<div class="result c-container" mu="https://dup.com/page">
							<h3><a href="https://dup.com/link?url=1">重复条目1</a></h3>
							<div class="c-abstract">摘要1</div>
						</div>
						<div class="result c-container" mu="https://unique.com/page">
							<h3><a href="https://unique.com/page">唯一条目</a></h3>
							<div class="c-abstract">摘要2</div>
						</div>
						<div class="result c-container" mu="https://dup.com/page">
							<h3><a href="https://dup.com/link?url=2">重复条目2</a></h3>
							<div class="c-abstract">摘要3</div>
						</div>
					</div>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(baiduConfig()).parse(html);

			assertThat(results).hasSize(2);
			assertThat(results.get(0).url()).isEqualTo("https://dup.com/page");
			assertThat(results.get(0).title()).isEqualTo("重复条目1");
			assertThat(results.get(0).rank()).isEqualTo(1);
			assertThat(results.get(1).url()).isEqualTo("https://unique.com/page");
			assertThat(results.get(1).rank()).isEqualTo(2);
		}

		@Test
		@DisplayName("多结果块选择器合并：逗号分隔后一次性抓取，保留 DOM 顺序")
		void parse_multipleResultBlockSelectorsMergedInOrder() {
			SerpSelectors selectors = new SerpSelectors("div#captcha",
					List.of("#content_left div.result.c-container", "#content_left div.result-op.c-container"), "h3",
					"a[href]", "div.c-abstract", List.of(), List.of("[data-tuiguang]"), List.of("广告"));
			SerpEngineConfig cfg = new SerpEngineConfig("baidu", "百度", "https://www.baidu.com/s", "wd",
					Map.of("ie", "utf-8"), selectors, "mu", null, 15000, null);
			String html = """
					<html><body>
					<div id="content_left">
						<div class="result c-container" mu="https://a.com/1">
							<h3><a href="https://a.com/1">A 标题</a></h3>
							<div class="c-abstract">A 摘要</div>
						</div>
						<div class="result-op c-container" mu="https://b.com/2">
							<h3><a href="https://b.com/2">B 标题</a></h3>
							<div class="c-abstract">B 摘要</div>
						</div>
					</div>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(cfg).parse(html);

			assertThat(results).hasSize(2);
			assertThat(results.get(0).title()).isEqualTo("A 标题");
			assertThat(results.get(1).title()).isEqualTo("B 标题");
		}

		@Test
		@DisplayName("内部跳转链接（href 以 / 开头）应被跳过，canonical 缺失时不返回该条目")
		void parse_relativeHrefWithoutCanonicalSkipped() {
			// mu 属性缺失，href 是相对路径，应被跳过
			String html = """
					<html><body>
					<div id="content_left">
						<div class="result c-container">
							<h3><a href="/s?wd=subquery">相对链接条目</a></h3>
							<div class="c-abstract">相对摘要</div>
						</div>
						<div class="result c-container" mu="https://real.com/p">
							<h3><a href="https://real.com/p">真实条目</a></h3>
							<div class="c-abstract">真实摘要</div>
						</div>
					</div>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(baiduConfig()).parse(html);

			assertThat(results).hasSize(1);
			assertThat(results.get(0).title()).isEqualTo("真实条目");
		}

		@Test
		@DisplayName("无结果页面（HTML 不含任何结果块）返回空列表")
		void parse_emptyResultPageReturnsEmptyList() {
			String html = "<html><body><div>无搜索结果</div></body></html>";

			List<SearchResult> results = new SerpParser(baiduConfig()).parse(html);

			assertThat(results).isEmpty();
		}

		@Test
		@DisplayName("null HTML 抛 IllegalArgumentException")
		void parse_nullThrowsIllegalArgument() {
			assertThatThrownBy(() -> new SerpParser(baiduConfig()).parse(null))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("HTML 内容为空");
		}

		@Test
		@DisplayName("空白 HTML 抛 IllegalArgumentException")
		void parse_blankThrowsIllegalArgument() {
			assertThatThrownBy(() -> new SerpParser(baiduConfig()).parse("   "))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("HTML 内容为空");
		}

	}

	@Nested
	@DisplayName("classifyExtra: extraBlockSelectors 检测")
	class ClassifyExtraTest {

		@Test
		@DisplayName("命中 extraBlockSelectors（如百度 button.timeout-button）抛 SerpSearchException(reason=TIMEOUT)")
		void classifyExtra_hitTimeoutButtonThrowsTimeoutException() {
			String html = """
					<html><body>
					<button class="timeout-button">超时</button>
					</body></html>
					""";

			assertThatThrownBy(() -> new SerpParser(baiduConfig()).parse(html)).isInstanceOf(SerpSearchException.class)
				.satisfies(e -> {
					SerpSearchException se = (SerpSearchException) e;
					assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.TIMEOUT);
					assertThat(se.getMessage()).contains("百度搜索超时");
					assertThat(se.getMessage()).contains("button.timeout-button");
				});
		}

		@Test
		@DisplayName("extraBlockSelectors 为 null 时不抛异常（必应配置无 extra-block）")
		void classifyExtra_nullExtraBlockSelectorsNoThrow() {
			String html = """
					<html><body>
					<button class="timeout-button">超时</button>
					</body></html>
					""";

			// 必应 config 的 extraBlockSelectors 为 null，即使有 button.timeout-button 也不应抛异常
			List<SearchResult> results = new SerpParser(bingConfig()).parse(html);

			assertThat(results).isEmpty();
		}

		@Test
		@DisplayName("extraBlockSelectors 为空列表时不抛异常")
		void classifyExtra_emptyExtraBlockSelectorsNoThrow() {
			SerpEngineConfig cfg = new SerpEngineConfig("baidu", "百度", "https://www.baidu.com/s", "wd",
					Map.of("ie", "utf-8"), baiduConfig().selectors(), "mu", List.of(), 15000, null);
			String html = """
					<html><body>
					<button class="timeout-button">超时</button>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(cfg).parse(html);

			assertThat(results).isEmpty();
		}

	}

	@Nested
	@DisplayName("classifyDocument: 验证码检测")
	class ClassifyDocumentTest {

		@Test
		@DisplayName("命中 captcha 选择器抛 SerpSearchException(reason=CAPTCHA)")
		void classifyDocument_captchaSelectorThrowsCaptchaException() {
			String html = """
					<html><body>
					<div class="passMod_dialog-wrapper">请输入验证码</div>
					</body></html>
					""";

			assertThatThrownBy(() -> new SerpParser(baiduConfig()).parse(html)).isInstanceOf(SerpSearchException.class)
				.satisfies(e -> {
					SerpSearchException se = (SerpSearchException) e;
					assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.CAPTCHA);
				});
		}

		@Test
		@DisplayName("必应多 captcha 选择器：div#captcha 或 div.banUrlCaptcha 任一命中即抛")
		void classifyDocument_bingMultipleCaptchaSelectorsAnyMatch() {
			String html = """
					<html><body>
					<div class="banUrlCaptcha">验证码</div>
					</body></html>
					""";

			assertThatThrownBy(() -> new SerpParser(bingConfig()).parse(html)).isInstanceOf(SerpSearchException.class)
				.satisfies(e -> {
					SerpSearchException se = (SerpSearchException) e;
					assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.CAPTCHA);
				});
		}

	}

	@Nested
	@DisplayName("resolveCanonicalUrl: canonical URL 属性解析")
	class ResolveCanonicalUrlTest {

		@Test
		@DisplayName("属性在 a 标签自身（360 data-mdurl）")
		void resolveCanonicalUrl_attributeOnSelf() {
			// 通过 parse 入口间接验证：data-mdurl 在 a 标签上
			String html = """
					<html><body>
					<ul><li class="res-list">
						<h3 class="res-title"><a href="https://www.so.com/link?jump=xyz" data-mdurl="https://target.com/self">标题</a></h3>
						<p class="res-desc">摘要</p>
					</li></ul>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(so360Config()).parse(html);

			assertThat(results.get(0).url()).isEqualTo("https://target.com/self");
		}

		@Test
		@DisplayName("属性在祖先容器上（百度 mu 在 .c-container 上）")
		void resolveCanonicalUrl_attributeOnAncestor() {
			String html = """
					<html><body>
					<div id="content_left">
						<div class="result c-container" mu="https://ancestor.com/page">
							<h3><a href="https://www.baidu.com/link?url=xyz">标题</a></h3>
							<div class="c-abstract">摘要</div>
						</div>
					</div>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(baiduConfig()).parse(html);

			assertThat(results.get(0).url()).isEqualTo("https://ancestor.com/page");
		}

		@Test
		@DisplayName("属性值非 http/https 开头时返回 null，使用 href")
		void resolveCanonicalUrl_nonHttpReturnsNull() {
			// mu 值是相对路径，不应被采用，应回退到 href
			String html = """
					<html><body>
					<div id="content_left">
						<div class="result c-container" mu="/relative/path">
							<h3><a href="https://fallback.com/page">标题</a></h3>
							<div class="c-abstract">摘要</div>
						</div>
					</div>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(baiduConfig()).parse(html);

			assertThat(results.get(0).url()).isEqualTo("https://fallback.com/page");
		}

		@Test
		@DisplayName("canonicalUrlAttribute 配置为空时（必应）不读取属性，使用 href")
		void resolveCanonicalUrl_blankAttributeReturnsNull() {
			String html = """
					<html><body>
					<ol id="b_results">
						<li class="b_algo">
							<h2><a href="https://example.com/bing">必应标题</a></h2>
							<div class="b_caption"><p>摘要</p></div>
						</li>
					</ol>
					</body></html>
					""";

			List<SearchResult> results = new SerpParser(bingConfig()).parse(html);

			assertThat(results.get(0).url()).isEqualTo("https://example.com/bing");
		}

	}

}
