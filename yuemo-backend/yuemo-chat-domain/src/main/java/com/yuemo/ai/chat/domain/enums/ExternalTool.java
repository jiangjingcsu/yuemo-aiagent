package com.yuemo.ai.chat.domain.enums;

/**
 * 外部工具兼容模式枚举（承接「兼容哪个工具」的开关语义）。
 * <p>
 * 与 {@link ConfigSource} 的分工：本枚举是<b>开关判断的类型化入口</b>——{@code ChatSettings.Compatibility}
 * 按本枚举值判断是否启用对应工具的兼容读取；{@link ConfigSource} 是<b>Definition 的来源标记</b>（含 {@code YUEMO}
 * 自有值），两者通过 {@link #toConfigSource()} 单向映射。
 * </p>
 *
 * <p>
 * 路径知识（各工具的 rules/agents/skills 目录、根 md 文件、嵌套深度）不在本枚举，统一由 infrastructure 层的
 * {@code WorkspaceLayout} 持有（路径唯一出口原则）。新增第四个工具时：本枚举加值 + Compatibility 加布尔字段 + FieldMeta
 * 加一条。
 * </p>
 *
 * <p>
 * 各工具兼容范围（仅项目级，workspace cwd 内）：
 * <ul>
 * <li>{@link #TRAE} - {@code .trae/rules/}（限深 3
 * 层嵌套）、{@code .trae/agents/}、{@code .trae/skills/}； 规则 frontmatter 读
 * {@code globs}（官方字段）</li>
 * <li>{@link #CLAUDE_CODE} -
 * {@code .claude/rules/}（平铺）、{@code .claude/agents/}、{@code .claude/skills/}、
 * {@code CLAUDE.md}；规则 frontmatter 读 {@code paths}（非 globs）</li>
 * <li>{@link #CODEX} - 仅 {@code AGENTS.md}（Codex 唯一配置机制）</li>
 * </ul>
 * </p>
 */
public enum ExternalTool {

	/** Trae IDE：.trae/ 目录体系（rules/agents/skills） */
	TRAE("Trae", ConfigSource.TRAE),

	/** Claude Code：.claude/ 目录体系（rules/agents/skills）+ CLAUDE.md */
	CLAUDE_CODE("Claude Code", ConfigSource.CLAUDE_CODE),

	/** Codex：AGENTS.md 根指令文件 */
	CODEX("Codex", ConfigSource.CODEX);

	/** 工具展示名（日志/提示词标注用） */
	private final String displayName;

	/** Definition 来源标记映射 */
	private final ConfigSource configSource;

	ExternalTool(String displayName, ConfigSource configSource) {
		this.displayName = displayName;
		this.configSource = configSource;
	}

	public String displayName() {
		return displayName;
	}

	/**
	 * @return 对应的 Definition 来源标记（ExternalTool 无 YUEMO 值，映射必非 null）
	 */
	public ConfigSource toConfigSource() {
		return configSource;
	}

}
