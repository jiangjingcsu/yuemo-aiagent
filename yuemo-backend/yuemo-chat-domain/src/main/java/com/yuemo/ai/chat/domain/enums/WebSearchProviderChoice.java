package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 用户可选的 web 搜索 provider 枚举（用户三选一范围，不含 Mega）。
 * <p>
 * 与 {@link WebSearchProviderType} 语义不同：
 * </p>
 * <ul>
 * <li>{@link WebSearchProviderType} 是所有 provider Bean 的<b>身份标识</b>，包含
 * {@code MEGA}（多引擎聚合），用于 Provider 实现类的 {@code name()} 路由与健康探针注册。</li>
 * <li>本枚举是<b>用户可选范围</b>，仅含 {@code SEARXNG}/{@code BOCHA}/{@code ANYSEARCH} 三者；
 * {@code MEGA} 是系统兜底 provider（用户选定 provider 失败后永远尝试 Mega），<b>不可被用户选定</b>， 故不在本枚举中。</li>
 * </ul>
 *
 * <p>
 * 用户通过 settings.json 的 {@code tools.web.search.provider} 字段选定一个值，
 * {@code WebSearchToolExecutor.fallbackChain} 读取该值调用对应 provider； 该 provider
 * 失败（抛异常或探针不可用）时降级到 Mega。两层全失败抛 {@code WebSearchException}。
 * </p>
 *
 * <ul>
 * <li>{@link #SEARXNG} - SearXNG 元搜索引擎（自部署，无 API key）</li>
 * <li>{@link #BOCHA} - 博查搜索 API（商业 API，需 API key）</li>
 * <li>{@link #ANYSEARCH} - AnySearch 统一搜索 API（商业 API，API key 可选）</li>
 * </ul>
 *
 * @see WebSearchProviderType
 */
public enum WebSearchProviderChoice {

	SEARXNG("searxng", "SearXNG 聚合搜索"), BOCHA("bocha", "博查搜索"), ANYSEARCH("anysearch", "AnySearch 搜索");

	private static final Map<String, WebSearchProviderChoice> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(WebSearchProviderChoice::code, Function.identity()));

	private final String code;

	private final String desc;

	WebSearchProviderChoice(String code, String desc) {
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
	public static WebSearchProviderChoice fromCode(String code) {
		WebSearchProviderChoice choice = CODE_MAP.get(code);
		if (choice == null) {
			throw new IllegalArgumentException("未知的 WebSearchProviderChoice 编码: " + code);
		}
		return choice;
	}

}
