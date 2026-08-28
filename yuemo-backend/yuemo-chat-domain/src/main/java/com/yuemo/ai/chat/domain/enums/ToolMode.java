package com.yuemo.ai.chat.domain.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 工具管理模式枚举（会话级，替换旧 {@code hiddenToolsEnabled} 布尔开关）。
 * <p>
 * 定义本会话工具暴露给 LLM 的三种策略，作为 session 创建时从全局配置继承初值、创建后不可变（对齐旧 {@code hiddenToolsEnabled}
 * 的纯元数据语义，不提供 REST API 切换，前端只读显示）。
 * </p>
 *
 * <p>
 * 模式语义：
 * </p>
 * <ul>
 * <li>{@link #ALL} - 全量模式：不隐藏任何工具，所有允许工具（白名单 ∩ 非 Agent 禁用）直接加入 tools 数组。</li>
 * <li>{@link #HIDDEN} - 隐藏模式：仅核心工具（coreTool=true 内置 + alwaysLoad MCP）进入 tools 数组，并固定注入
 * SearchExtraTools + ExecuteExtraTool 两个元工具；LLM 经「SearchExtraTools 发现 → ExecuteExtraTool
 * 执行」两步调用隐藏工具。</li>
 * <li>{@link #SEARCH} - 搜索模式：仅核心工具进入 tools 数组，并固定注入 SearchTools 元工具；LLM 用 SearchTools
 * 发现工具后， 找到的工具被动态加入 tools 数组，后续由 LLM 直接调用（无需中转）。</li>
 * </ul>
 *
 * <p>
 * 与旧布尔开关的映射：{@code hiddenToolsEnabled=true} → {@link #HIDDEN}，{@code false} →
 * {@link #ALL}。 {@link #SEARCH} 为新增模式，无旧布尔对等项。
 * </p>
 */
public enum ToolMode {

	/** 全量模式：所有允许工具直接加入 tools 数组（旧 hiddenToolsEnabled=false） */
	ALL("all", "全量模式，所有工具直接注入 tools 数组"),

	/**
	 * 隐藏模式：仅核心工具 + 元工具进 tools 数组，隐藏工具经 SearchExtraTools/ExecuteExtraTool 两步调用（旧
	 * hiddenToolsEnabled=true）
	 */
	HIDDEN("hidden", "隐藏模式，非核心工具懒加载，经元工具两步调用，tools 数组固定保持 KV 缓存稳定"),

	/** 搜索模式：仅核心工具 + SearchTools 元工具进 tools 数组，发现工具后动态加入 tools 数组（工具集变化致 KV 缓存失效） */
	SEARCH("search", "搜索模式，发现工具后动态加入 tools 数组，工具集变化致 KV 缓存失效");

	private static final Map<String, ToolMode> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(ToolMode::code, Function.identity()));

	private final String code;

	private final String desc;

	ToolMode(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	/** Jackson 序列化时输出 code 值 */
	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	/** 根据 code 反序列化查找，找不到则抛出 IllegalArgumentException */
	@JsonCreator
	public static ToolMode fromCode(String code) {
		ToolMode mode = CODE_MAP.get(code);
		if (mode == null) {
			throw new IllegalArgumentException("未知的工具模式 code: " + code);
		}
		return mode;
	}

	/** 是否需要两步中转元工具（SearchExtraTools + ExecuteExtraTool）——仅隐藏模式需要 */
	public boolean needsRelayMetaTools() {
		return this == HIDDEN;
	}

	/** 是否需要 SearchTools 动态装载元工具——仅搜索模式需要 */
	public boolean needsSearchTools() {
		return this == SEARCH;
	}

	/** 是否隐藏非核心工具（隐藏/搜索模式的公共特征：非核心工具不进固定 tools 数组） */
	public boolean hidesNonCoreTools() {
		return this != ALL;
	}

	/**
	 * 返回该模式下「LLM 直接调用未装载隐藏工具」时的引导提示模板。
	 * <p>
	 * 供 {@code ParallelToolCallingManager} 在工具未注册回调时作为兜底反馈：当目标工具确实存在但未装载（未注入 tools
	 * 数组）时，按当前模式把 LLM 引导到正确的调用路径——HIDDEN 走两步中转（SearchExtraTools 发现 + ExecuteExtraTool
	 * 执行），SEARCH 走 SearchTools 装载后直接调用。ALL 模式不存在隐藏工具，未注册即真未注册。
	 * </p>
	 * @param toolName 目标工具名（内置 PascalCase 或 MCP 前缀名）
	 * @return 引导 LLM 正确调用该工具的提示文本
	 */
	public String directCallReminder(String toolName) {
		return switch (this) {
			case HIDDEN -> "工具 " + toolName + " 未声明（隐藏工具），请先用 SearchExtraTools 发现它，再用 ExecuteExtraTool 执行";
			case SEARCH -> "工具 " + toolName + " 未装载（隐藏工具），请先用 SearchTools 装载它，装载后即可直接调用";
			case ALL -> "工具 " + toolName + " 未注册回调";
		};
	}

}