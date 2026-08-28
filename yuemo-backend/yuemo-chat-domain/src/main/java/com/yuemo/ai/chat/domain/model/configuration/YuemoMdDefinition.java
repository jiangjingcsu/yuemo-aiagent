package com.yuemo.ai.chat.domain.model.configuration;

import java.nio.file.Path;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ResourceScope;

/**
 * Yuemo.md 文件内容定义（领域值对象）。
 * <p>
 * 独立于 {@link RuleDefinition}——Yuemo.md 是项目根规则文件（参考 Claude Code 的 CLAUDE.md）， 与
 * {@code .yuemoagent/rules/*.md} 目录规则是两类不同资源，分属不同的 Loader/Provider/Section。
 * </p>
 *
 * <p>
 * <b>来源</b>：全局级（{@code ~/.yuemoagent/Yuemo.md}）+ 项目级（{@code <cwd>/Yuemo.md}）。
 * 两层都存在时各自独立保留， 由 {@code YuemoMdSectionProvider} 拼接为同一段提示词。
 * </p>
 *
 * <p>
 * <b>name 规则</b>：固定为 {@code "Yuemo"}（文件名不含扩展名）。
 * </p>
 *
 * @param scope 来源层级（{@link ResourceScope#GLOBAL} 全局级 / {@link ResourceScope#PROJECT} 项目级）
 * @param content 文件完整内容（原样保留，不做语义解析）
 * @param configSource 来源工具标识（兼容读取 CLAUDE.md 时为 CLAUDE_CODE、AGENTS.md 时为 CODEX，yuemo 自有为
 * YUEMO）
 * @param location 文件绝对路径（Loader 加载时记录，供拼装层展示真实位置）
 */
public record YuemoMdDefinition(ResourceScope scope, String content, ConfigSource configSource, Path location) {

	/**
	 * 静态工厂方法，校验必填字段。
	 * @param scope 来源层级
	 * @param content 文件内容
	 * @param configSource 来源工具标识
	 * @param location 文件绝对路径
	 * @return 定义实例
	 */
	public static YuemoMdDefinition of(ResourceScope scope, String content, ConfigSource configSource, Path location) {
		return new YuemoMdDefinition(scope, content, configSource, location);
	}

	public YuemoMdDefinition {
		if (scope == null) {
			throw new IllegalStateException("scope 不能为空");
		}
		if (configSource == null) {
			throw new IllegalStateException("configSource 不能为空");
		}
		if (location == null) {
			throw new IllegalStateException("location 不能为空");
		}
		// content 允许为空（文件可能为空），null 归一为空字符串
		content = content != null ? content : "";
	}

}
