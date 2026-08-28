package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link MegaSearchProvider} 单元测试。
 * <p>
 * 仅测试无副作用的纯函数：URL 归一化 {@link MegaSearchProvider#normalizeUrl(String)} 与 聚类排序
 * {@link MegaSearchProvider#aggregateAndRank(List, int)}。 不启动 Spring 容器、不发起网络请求。
 * </p>
 */
@DisplayName("MegaSearchProvider URL 归一化与聚类算法")
class MegaSearchProviderTest {

	@Nested
	@DisplayName("URL 归一化")
	class NormalizeUrlTest {

		@Test
		@DisplayName("删除跟踪参数 utm_source，保留有效 query id=1")
		void normalizeUrl_trackingParamStripped() {
			assertThat(MegaSearchProvider.normalizeUrl("https://example.com/path?id=1&utm_source=x"))
				.isEqualTo("https://example.com/path?id=1");
		}

		@Test
		@DisplayName("去掉末尾斜杠")
		void normalizeUrl_trailingSlashRemoved() {
			assertThat(MegaSearchProvider.normalizeUrl("https://example.com/path/"))
				.isEqualTo("https://example.com/path");
		}

		@Test
		@DisplayName("裸域名根路径归一化为 https://example.com")
		void normalizeUrl_bareDomainRoot() {
			assertThat(MegaSearchProvider.normalizeUrl("https://example.com/")).isEqualTo("https://example.com");
		}

		@Test
		@DisplayName("host 应转小写")
		void normalizeUrl_hostLowercased() {
			assertThat(MegaSearchProvider.normalizeUrl("https://Example.COM/path"))
				.isEqualTo("https://example.com/path");
		}

		@Test
		@DisplayName("null 输入返回空串")
		void normalizeUrl_nullReturnsEmpty() {
			assertThat(MegaSearchProvider.normalizeUrl(null)).isEmpty();
		}

	}

	@Nested
	@DisplayName("聚类排序")
	class AggregateAndRankTest {

		@Test
		@DisplayName("跨引擎同 URL 合并：score 高的 cluster 排第一，rank 重排为 1..N")
		void aggregateAndRank_crossEngineMergeScoreDesc() {
			// enginesQueried=3，cluster A score = (1/1 + 1/3) / 3 ≈ 0.44
			// cluster B score = (1/2) / 3 ≈ 0.17，A 排在 B 前
			List<SearchResult> multiEngine = List.of(new SearchResult("标题A", "https://a.com/page", "摘要A1", null, 1),
					new SearchResult("标题A", "https://a.com/page", "摘要A2", null, 3),
					new SearchResult("标题B", "https://b.com/page", "摘要B", null, 2));

			List<SearchResult> ranked = MegaSearchProvider.aggregateAndRank(multiEngine, 3);

			assertThat(ranked).hasSize(2);
			assertThat(ranked.get(0).url()).isEqualTo("https://a.com/page");
			assertThat(ranked.get(0).rank()).isEqualTo(1);
			assertThat(ranked.get(1).rank()).isEqualTo(2);
		}

		@Test
		@DisplayName("rank<=0 兜底为 1（与 OpenSerp clusters.go 一致），不抛异常")
		void aggregateAndRank_zeroRankTreatedAsOne() {
			// rank=0 按 1 计算，score = (1/1) / 2 = 0.5
			List<SearchResult> zeroRank = List.of(new SearchResult("标题C", "https://c.com/page", "摘要C", null, 0));

			List<SearchResult> ranked = MegaSearchProvider.aggregateAndRank(zeroRank, 2);

			assertThat(ranked).hasSize(1);
		}

	}

}
