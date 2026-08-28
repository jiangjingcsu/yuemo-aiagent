package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 网络搜索 provider 类型枚举（WebSearchProvider 的身份标识）。
 * <p>
 * 替代散落在各 Provider 实现类、{@code WebSearchToolExecutor}、{@code WebSearchProviderHealth} 中的
 * {@code "bocha"}/{@code "searxng"}/{@code "anysearch"}/{@code "mega"} 字符串硬编码，作为 provider
 * 名的单一来源。
 * </p>
 *
 * <ul>
 * <li>{@link #SEARXNG} - SearXNG 元搜索引擎（自部署，无 API key，用户可选 provider）</li>
 * <li>{@link #BOCHA} - 博查搜索 API（商业 API，需 API key，用户可选 provider）</li>
 * <li>{@link #ANYSEARCH} - AnySearch 统一搜索 API（商业 API，API key 可选，用户可选 provider）</li>
 * <li>{@link #MEGA} - 多引擎聚合（百度/Bing/Sogou/360 并发聚合，无外部依赖，系统兜底，永远可用不参与探针）</li>
 * </ul>
 */
public enum WebSearchProviderType {

	SEARXNG("searxng", "SearXNG 元搜索引擎"), BOCHA("bocha", "博查搜索 API"), ANYSEARCH("anysearch", "AnySearch 统一搜索 API"),
	MEGA("mega", "多引擎聚合搜索");

	private static final Map<String, WebSearchProviderType> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(WebSearchProviderType::code, Function.identity()));

	private final String code;

	private final String desc;

	WebSearchProviderType(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	@JsonCreator
	public static WebSearchProviderType fromCode(String code) {
		WebSearchProviderType type = CODE_MAP.get(code);
		if (type == null) {
			throw new IllegalArgumentException("未知的 WebSearchProviderType 编码: " + code);
		}
		return type;
	}

}
