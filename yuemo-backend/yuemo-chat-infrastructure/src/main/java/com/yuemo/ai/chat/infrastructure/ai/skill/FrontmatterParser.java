package com.yuemo.ai.chat.infrastructure.ai.skill;

import java.util.Map;

import lombok.extern.slf4j.Slf4j;

import org.yaml.snakeyaml.Yaml;

/**
 * Frontmatter 解析公共工具。
 *
 * <p>
 * 统一 {@code McpSkillLoader} 与 {@code SkillScanner} 的 frontmatter 解析逻辑： 解析 {@code ---} 包围的
 * YAML frontmatter 块，提取正文（去除 frontmatter）。 消除两处重复实现，确保行为一致。
 * </p>
 *
 * <p>
 * <b>线程安全</b>：无状态静态工具类，每次调用创建独立 {@link Yaml} 实例 （SnakeYAML 的 {@code Yaml} 非线程安全，且为轻量对象）。
 * </p>
 *
 * <p>
 * <b>防御</b>：{@code yaml.load()} 返回非 {@code Map} 类型时（如 frontmatter 是 纯标量或列表）返回
 * {@code null} 并打 WARN 日志，避免 {@link ClassCastException}。
 * </p>
 */
@Slf4j
public final class FrontmatterParser {

	/** frontmatter 起始/结束标记 */
	private static final String FRONTMATTER_DELIMITER = "---";

	private FrontmatterParser() {
		// 工具类，禁止实例化
	}

	/**
	 * 解析 YAML frontmatter（{@code ---} 包围的 YAML 块）。
	 * @param content 完整内容
	 * @return frontmatter 字段映射（无 frontmatter 或解析失败或非 YAML 对象时返回 null）
	 */
	public static Map<String, Object> parseFrontmatter(String content) {
		if (!content.startsWith(FRONTMATTER_DELIMITER)) {
			return null;
		}
		int endIndex = content.indexOf(FRONTMATTER_DELIMITER, FRONTMATTER_DELIMITER.length());
		if (endIndex == -1) {
			return null;
		}
		String frontmatterStr = content.substring(FRONTMATTER_DELIMITER.length(), endIndex).trim();
		try {
			Yaml yaml = new Yaml();
			Object loaded = yaml.load(frontmatterStr);
			if (!(loaded instanceof Map)) {
				log.warn("[FRONTMATTER] frontmatter 不是 YAML 对象: {}", loaded == null ? "null" : loaded.getClass());
				return null;
			}
			@SuppressWarnings("unchecked")
			Map<String, Object> result = (Map<String, Object>) loaded;
			return result;
		}
		catch (Exception e) {
			// 解析失败属于容错降级场景（调用方响应此返回 null），非致命错误，降为 WARN 单行避免刷堆栈
			log.warn("[FRONTMATTER] 解析 YAML frontmatter 失败: {}", e.getMessage());
			return null;
		}
	}

	/**
	 * 提取正文（去除 frontmatter 部分）。
	 * <p>
	 * 去除 {@code ---} 包围的 frontmatter 后返回 body（已 trim）。 无 frontmatter 时返回原文（已 trim）。
	 * </p>
	 * @param content 完整内容
	 * @return 正文（已去除 frontmatter，已 trim）
	 */
	public static String extractBody(String content) {
		if (!content.startsWith(FRONTMATTER_DELIMITER)) {
			return content.trim();
		}
		int endIndex = content.indexOf(FRONTMATTER_DELIMITER, FRONTMATTER_DELIMITER.length());
		if (endIndex == -1) {
			return content.trim();
		}
		return content.substring(endIndex + FRONTMATTER_DELIMITER.length()).trim();
	}

}
