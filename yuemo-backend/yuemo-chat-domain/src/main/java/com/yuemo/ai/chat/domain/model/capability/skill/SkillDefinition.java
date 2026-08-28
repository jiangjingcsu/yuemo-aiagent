package com.yuemo.ai.chat.domain.model.capability.skill;

import java.nio.file.Path;
import java.util.List;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ResourceScope;

/**
 * Skill 完整定义（元数据 + 正文）。
 * <p>
 * 采用 opencode 式全量缓存：加载阶段一次性读取 SKILL.md 正文存入 {@link #content}， 之后进程级不再读盘。正文是 skill
 * 定义的一部分（非 IO 逻辑），放入领域模型；读取逻辑（怎么读）仍在 infra 层 SkillScanner。
 * </p>
 *
 * <p>
 * <b>目录布局</b>：仅支持子目录布局 {@code skills/{skill-name}/SKILL.md}， name 必须与目录名一致，符合
 * agentskills.io 规范。
 * </p>
 *
 * <p>
 * <b>frontmatter 字段</b>（对齐 Claude Code）：
 * <ul>
 * <li>{@code name}：Skill 名称（必填）</li>
 * <li>{@code description}：简短描述（必填，≤1024 字符）</li>
 * <li>{@code arguments}：命名参数声明（可选，空格分隔字符串或字符串列表，如 "foo bar"）</li>
 * <li>{@code allowed-tools}：自动放行工具列表（可选，逗号分隔，如 "bash,read"）</li>
 * </ul>
 * </p>
 *
 * @param name Skill 名称（唯一标识，小写字母数字连字符格式）
 * @param description Skill 简短描述（≤1024 字符，用于 LLM 判断是否调用）
 * @param skillPath Skill 目录绝对路径（{@link ResourceScope#EMBEDDED} 内置 skill 时为 null，因
 * classpath 资源无真实文件路径）
 * @param source 来源标识（{@link ResourceScope}：embedded/global/project）
 * @param configSource 来源工具标识（兼容读取 .trae/.claude skills 时为 TRAE/CLAUDE_CODE，yuemo 自有为
 * YUEMO）， 用于同名覆盖裁决（builtin &lt; yuemo全局 &lt; 外部 &lt; yuemo项目级）与前端来源展示
 * @param argumentNames 命名参数列表（从 frontmatter arguments 解析，可为空列表）
 * @param allowedTools 自动放行工具列表（从 frontmatter allowed-tools 解析，可为空列表）
 * @param content SKILL.md 正文（已去除 frontmatter，全量缓存；null 视为空字符串）
 */
public record SkillDefinition(String name, String description, Path skillPath, ResourceScope source,
		ConfigSource configSource, List<String> argumentNames, List<String> allowedTools, String content) {

	/**
	 * 静态工厂方法，校验必填字段并填充默认值。
	 * <p>
	 * name/description/source/configSource 必填，skillPath 允许为 null（EMBEDDED 内置 skill），
	 * argumentNames/allowedTools 为 null 时默认空列表，content 为 null 时默认空字符串。
	 * </p>
	 */
	public static SkillDefinition of(String name, String description, Path skillPath, ResourceScope source,
			ConfigSource configSource, List<String> argumentNames, List<String> allowedTools, String content) {
		return new SkillDefinition(name, description, skillPath, source, configSource, argumentNames, allowedTools,
				content);
	}

	public SkillDefinition {
		if (name == null || name.isEmpty()) {
			throw new IllegalStateException("Skill name 不能为空");
		}
		if (description == null || description.isEmpty()) {
			throw new IllegalStateException("Skill description 不能为空");
		}
		if (source == null) {
			throw new IllegalStateException("Skill source 不能为空");
		}
		if (configSource == null) {
			throw new IllegalStateException("Skill configSource 不能为空");
		}
		// skillPath 允许为 null（EMBEDDED 内置 skill 无真实文件路径）
		argumentNames = argumentNames != null ? List.copyOf(argumentNames) : List.of();
		allowedTools = allowedTools != null ? List.copyOf(allowedTools) : List.of();
		// content 允许为空（SKILL.md 可能只有 frontmatter），null 归一为空字符串
		content = content != null ? content : "";
	}

}
