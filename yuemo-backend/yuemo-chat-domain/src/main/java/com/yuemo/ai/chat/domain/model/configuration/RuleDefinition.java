package com.yuemo.ai.chat.domain.model.configuration;

import java.nio.file.Path;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ResourceScope;

/**
 * 规则文件定义（领域值对象）。
 * <p>
 * 对齐 AgentDefinition / SkillDefinition 的对象化模型：规则文件加载后生成此 record， 由 RuleFileProvider
 * 统一管理缓存与 reload，消费方按需拼接为 prompt 文本。
 * </p>
 *
 * <p>
 * <b>来源</b>：全局级（{@code ~/.yuemoagent/rules/*.md}）+
 * 项目级（{@code <cwd>/.yuemoagent/rules/*.md}）。 同名规则文件全部叠加保留（不覆盖）， name 不保证唯一。
 * </p>
 *
 * <p>
 * <b>Yuemo.md 不属于 RuleDefinition</b>：Yuemo.md 是项目根规则文件（参考 Claude Code 的 CLAUDE.md）， 独立于
 * {@code rules/*.md} 目录规则，使用独立的 {@link YuemoMdDefinition} 模型。
 * </p>
 *
 * <p>
 * <b>name 规则</b>：取规则文件名（不含扩展名）。例如 {@code coding-style.md} 的 name 为 {@code coding-style}。
 * </p>
 *
 * @param scope 来源层级（{@link ResourceScope#GLOBAL} 全局级 / {@link ResourceScope#PROJECT} 项目级）
 * @param name 规则名称（文件名不含扩展名，用于后续按路径生效等扩展）
 * @param content 规则文件完整内容（原样保留，不做语义解析；外部来源规则已剥离 frontmatter 并附「适用条件」头注）
 * @param configSource 来源工具标识（外部工具规则经兼容读取加载时为 TRAE/CLAUDE_CODE，yuemo 自有为 YUEMO）
 * @param location 文件绝对路径（Loader 加载时记录，供拼装层展示真实位置；外部嵌套目录规则无法由 name 反推）
 */
public record RuleDefinition(ResourceScope scope, String name, String content, ConfigSource configSource,
		Path location) {

	/**
	 * 静态工厂方法，校验必填字段。
	 * @param scope 来源层级
	 * @param name 规则名称（文件名不含扩展名）
	 * @param content 规则文件内容
	 * @param configSource 来源工具标识
	 * @param location 文件绝对路径
	 * @return 规则定义实例
	 */
	public static RuleDefinition of(ResourceScope scope, String name, String content, ConfigSource configSource,
			Path location) {
		return new RuleDefinition(scope, name, content, configSource, location);
	}

	public RuleDefinition {
		if (scope == null) {
			throw new IllegalStateException("Rule scope 不能为空");
		}
		if (name == null || name.isBlank()) {
			throw new IllegalStateException("Rule name 不能为空");
		}
		if (configSource == null) {
			throw new IllegalStateException("Rule configSource 不能为空");
		}
		if (location == null) {
			throw new IllegalStateException("Rule location 不能为空");
		}
		// content 允许为空（规则文件可能为空文件），null 归一为空字符串
		content = content != null ? content : "";
	}

}
