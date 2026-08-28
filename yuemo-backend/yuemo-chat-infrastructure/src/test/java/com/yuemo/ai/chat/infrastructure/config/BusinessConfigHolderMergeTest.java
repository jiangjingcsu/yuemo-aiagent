package com.yuemo.ai.chat.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.WebSearchProviderChoice;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.AntiCrawl;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.Anysearch;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.Bocha;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.Health;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.Mega;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.SearXng;

/**
 * {@link BusinessConfigHolder#mergeSearch} 字段级合并行为单元测试。
 * <p>
 * 回归 bug：settings.json 中 anysearch/bocha/searxng 子段只写一个字段（如仅补 apiKey）时， 旧实现整体替换会把未传字段（如
 * baseUrl）覆盖为 null，导致 provider 探针/搜索 NPE 后降级 Mega。 修复后这些子段统一为字段级合并：未传字段从 yml 默认值兜底。
 * </p>
 * <p>
 * mergeSearch 为 private 方法，通过反射调用；仅测合并语义，不启动 Spring 容器。
 * </p>
 */
@DisplayName("BusinessConfigHolder.mergeSearch 字段级合并")
class BusinessConfigHolderMergeTest {

	/** yml 默认值：search 子段带完整默认字段（模拟 application.yml 绑定结果） */
	private static final Search YML_SEARCH = new Search(15000, 8, 10000, WebSearchProviderChoice.ANYSEARCH,
			new Bocha("key-yml-bocha", "https://api.bochaai.com/v1/web-search"),
			new Anysearch("key-yml-anysearch", "https://api.anysearch.com/v1/search"),
			new SearXng("http://localhost:8088"), List.of(), new Mega("baidu,bing", 5, 3L), new AntiCrawl(100, 1000),
			new Health(60000));

	@Test
	@DisplayName("anysearch 仅补 apiKey：baseUrl 从 yml 兜底，不覆盖为 null")
	void should_keep_yml_baseUrl_when_patching_only_apiKey() {
		Search override = new Search(null, null, null, null, null, new Anysearch("key-new-anysearch", null), null, null,
				null, null, null);

		Search merged = invokeMergeSearch(YML_SEARCH, override);

		assertThat(merged.anysearch().apiKey()).isEqualTo("key-new-anysearch");
		assertThat(merged.anysearch().baseUrl()).as("未传 baseUrl 应回退 yml 默认")
			.isEqualTo(YML_SEARCH.anysearch().baseUrl());
	}

	@Test
	@DisplayName("bocha 仅补 apiKey：baseUrl 从 yml 兜底，不覆盖为 null")
	void should_keep_yml_baseUrl_when_patching_only_bocha_apiKey() {
		Search override = new Search(null, null, null, null, new Bocha("key-new-bocha", null), null, null, null, null,
				null, null);

		Search merged = invokeMergeSearch(YML_SEARCH, override);

		assertThat(merged.bocha().apiKey()).isEqualTo("key-new-bocha");
		assertThat(merged.bocha().baseUrl()).as("未传 baseUrl 应回退 yml 默认").isEqualTo(YML_SEARCH.bocha().baseUrl());
	}

	@Test
	@DisplayName("anysearch 全量覆盖：两字段均以覆盖值为准")
	void should_use_override_when_both_fields_present() {
		Search override = new Search(null, null, null, null, null,
				new Anysearch("key-override", "https://override.example.com/search"), null, null, null, null, null);

		Search merged = invokeMergeSearch(YML_SEARCH, override);

		assertThat(merged.anysearch().apiKey()).isEqualTo("key-override");
		assertThat(merged.anysearch().baseUrl()).isEqualTo("https://override.example.com/search");
	}

	@Test
	@DisplayName("searxng 整体为空（o==null）：整段保留 yml 默认")
	void should_keep_yml_searxng_when_override_null() {
		Search merged = invokeMergeSearch(YML_SEARCH, YML_SEARCH);

		assertThat(merged.searxng().baseUrl()).isEqualTo("http://localhost:8088");
	}

	/** 反射调用 private mergeSearch，验证字段级合并语义 */
	private static Search invokeMergeSearch(Search yml, Search override) {
		try {
			Method m = BusinessConfigHolder.class.getDeclaredMethod("mergeSearch", Search.class, Search.class);
			m.setAccessible(true);
			return (Search) m.invoke(new BusinessConfigHolder(null, null, null, null), yml, override);
		}
		catch (ReflectiveOperationException e) {
			throw new IllegalStateException("反射调用 mergeSearch 失败", e);
		}
	}

}
