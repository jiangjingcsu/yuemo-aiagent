package com.yuemo.ai.chat.domain.enums;

/**
 * 配置文件来源工具标识。
 * <p>
 * 用于区分配置资源来自哪个体系：yuemo 自有（{@code .yuemoagent/}）还是外部工具 （Trae 的 {@code .trae/}、Claude Code
 * 的 {@code CLAUDE.md} 与 {@code .claude/}、 Codex 的
 * {@code AGENTS.md}）。外部配置仅在对应工具的兼容开关（{@code chat.compatibility.trae/claudeCode/codex}
 * 三开关独立控制）开启时由 Loader 扫描加载。
 * </p>
 * <p>
 * 同名冲突裁决（覆盖语义资源 agents/skills）按优先级：
 * {@code builtin < yuemo全局 < 外部(.trae/.claude) < yuemo项目级}——yuemo 自有配置最终赢。
 * </p>
 */
public enum ConfigSource {

	/** yuemo 自有体系：{@code .yuemoagent/} 与 {@code Yuemo.md} */
	YUEMO,

	/** Claude Code：{@code CLAUDE.md} 与 {@code .claude/} 目录 */
	CLAUDE_CODE,

	/** Trae：{@code .trae/} 目录 */
	TRAE,

	/** Codex：{@code AGENTS.md} */
	CODEX

}
