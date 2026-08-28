package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link UserAgentPool} 单元测试。
 * <p>
 * 仅测试无副作用的纯函数：UA 池不变量、Sec-Ch-Ua 生成 {@link UserAgentPool#buildSecChUa(String)}、 URL origin
 * 提取 {@link UserAgentPool#originFromUrl(String)}、随机选取 {@link UserAgentPool#random()}。
 * </p>
 * <p>
 * 测试目标原属 {@link AbstractSearchEngine} 的 static 成员，抽离到 {@link UserAgentPool} 后由本类承接（ 原
 * {@code AbstractSearchEngineTest} 已废弃删除）。
 * </p>
 */
@DisplayName("UserAgentPool 浏览器伪装工具")
class UserAgentPoolTest {

	@Nested
	@DisplayName("originFromUrl: 从 URL 提取 Referer origin")
	class OriginFromUrlTest {

		@Test
		@DisplayName("百度搜索 URL 提取 origin 为 https://www.baidu.com/")
		void originFromUrl_baiduSearchUrl() {
			assertThat(UserAgentPool.originFromUrl("https://www.baidu.com/s?wd=test"))
				.isEqualTo("https://www.baidu.com/");
		}

		@Test
		@DisplayName("必应搜索 URL 提取 origin 为 https://cn.bing.com/")
		void originFromUrl_bingSearchUrl() {
			assertThat(UserAgentPool.originFromUrl("https://cn.bing.com/search?q=test"))
				.isEqualTo("https://cn.bing.com/");
		}

		@Test
		@DisplayName("非法 URL 返回空串")
		void originFromUrl_invalidUrlReturnsEmpty() {
			assertThat(UserAgentPool.originFromUrl("not-a-url")).isEmpty();
		}

	}

	@Nested
	@DisplayName("buildSecChUa: 根据 UA 的 Chrome 版本号生成匹配的 Sec-Ch-Ua")
	class BuildSecChUaTest {

		@Test
		@DisplayName("Chrome 138 UA 生成 v=138")
		void buildSecChUa_chrome138() {
			String ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36";

			assertThat(UserAgentPool.buildSecChUa(ua)).isEqualTo("\"Chromium\";v=\"138\", \"Not;A=Brand\";v=\"99\"");
		}

		@Test
		@DisplayName("Edge 137 UA 取 Chrome 主版本号 v=137")
		void buildSecChUa_edge137TakesChromeVersion() {
			String ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36 Edg/137.0.0.0";

			assertThat(UserAgentPool.buildSecChUa(ua)).isEqualTo("\"Chromium\";v=\"137\", \"Not;A=Brand\";v=\"99\"");
		}

		@Test
		@DisplayName("无 Chrome/ 版本号的 UA 兜底为 v=138")
		void buildSecChUa_noChromeVersionFallbacksTo138() {
			assertThat(UserAgentPool.buildSecChUa("Mozilla/5.0 Firefox/137.0"))
				.isEqualTo("\"Chromium\";v=\"138\", \"Not;A=Brand\";v=\"99\"");
		}

	}

	@Nested
	@DisplayName("内置 UA 池不变量")
	class BuiltinUaPoolTest {

		@Test
		@DisplayName("UA 池应至少 3 个 UA（保证轮换多样性）")
		void builtinUaPool_atLeastThreeEntries() {
			assertThat(UserAgentPool.BUILTIN_UA_POOL).hasSizeGreaterThanOrEqualTo(3);
		}

		@Test
		@DisplayName("池中所有 UA 都必须含 Chrome/ 版本号（保证 Sec-Ch-Ua 不会全部兜底为 138）")
		void builtinUaPool_allContainChromeVersion() {
			for (String ua : UserAgentPool.BUILTIN_UA_POOL) {
				assertThat(UserAgentPool.CHROME_VERSION_PATTERN.matcher(ua).find()).as("池中 UA 必须含 Chrome/ 版本号: %s", ua)
					.isTrue();
			}
		}

		@Test
		@DisplayName("random() 返回的 UA 必须在池中")
		void random_returnsUaFromPool() {
			for (int i = 0; i < 20; i++) {
				assertThat(UserAgentPool.random()).isIn(UserAgentPool.BUILTIN_UA_POOL);
			}
		}

	}

}
