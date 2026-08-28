package com.yuemo.ai.chat.application.tool;

import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;

/**
 * 工具管理模式分类器 —— 共享给 {@code YuemoChatContextAssemblerImpl}（组装阶段算 deferred/fixed）与
 * {@code OrchestratorStreamCallbacks}（流阶段算 fixed）。
 * <p>
 * 抽离自原 {@code OrchestratorStreamCallbacks.isCoreOrAlwaysLoad} + deferred 计算逻辑，
 * 避免两处重复实现导致口径不一致。 支持三模式（{@link ToolMode}）：ALL（全量）/ HIDDEN（隐藏，两步中转）/ SEARCH（搜索，动态装载）。
 * </p>
 */
public final class HiddenToolClassifier {

	private HiddenToolClassifier() {
		// 工具类，禁止实例化
	}

	/**
	 * 计算全量允许的工具名集合（全量工具 ∩ 白名单 ∩ 非 Agent 禁用）。
	 * <p>
	 * 入参为白名单工具名集合（调用方经 {@code ChatContext.allowedToolNames()} 行为化取集，不暴露内部
	 * {@link ToolWhitelist} 值对象），白名单判断即对该集合做 {@code contains}——与运行时门禁
	 * {@code StreamCallbacks.isAllowedTool}/{@code onToolGate} 口径一致（集合即白名单全集）。
	 * </p>
	 * @param allowedNames 白名单工具名集合（全量，判断依据）
	 * @param agent 当前 Agent（可 null，null 时不过滤）
	 * @param allToolNames 全量已注册工具名集合（内置 + MCP）
	 * @return 允许的工具名集合（全量 ∩ 白名单 ∩ 非禁用）
	 */
	public static Set<String> computeAllAllowed(Set<String> allowedNames, AgentDefinition agent,
			Collection<String> allToolNames) {
		return allToolNames.stream()
			.filter(allowedNames::contains)
			.filter(name -> agent == null || !agent.isToolDisabled(name))
			.collect(Collectors.toSet());
	}

	/**
	 * 判断工具是否为核心/永不隐藏（内置工具查 {@code ToolType.coreTool()}，MCP 工具查 {@code _meta.alwaysLoad}）。
	 * @param toolName 工具名（内置 PascalCase 或 MCP 前缀名）
	 * @param toolRegistry 工具注册中心（用于查询 MCP 工具的 alwaysLoad 标记）
	 * @return true 表示核心工具，隐藏/搜索模式时仍固定注入 tools 数组
	 */
	public static boolean isCoreOrAlwaysLoad(String toolName, ToolRegistry toolRegistry) {
		try {
			return ToolType.fromToolName(toolName).coreTool();
		}
		catch (IllegalArgumentException e) {
			// 非内置工具（MCP 工具），查 _meta.alwaysLoad
			return toolRegistry.isAlwaysLoad(toolName);
		}
	}

	/**
	 * 判断工具名是否为两步工作流元工具（SearchExtraTools / ExecuteExtraTool）。
	 * @param toolName 工具名
	 * @return true 表示 SearchExtraTools / ExecuteExtraTool
	 */
	public static boolean isRelayMetaTool(String toolName) {
		return ToolType.SEARCH_EXTRA_TOOLS.toolName().equals(toolName)
				|| ToolType.EXECUTE_EXTRA_TOOL.toolName().equals(toolName);
	}

	/**
	 * 判断工具名是否为 SearchTools 动态装载元工具。
	 * @param toolName 工具名
	 * @return true 表示 SearchTools
	 */
	public static boolean isSearchToolsTool(String toolName) {
		return ToolType.SEARCH_TOOLS.toolName().equals(toolName);
	}

	/**
	 * 判断工具名是否为任一元工具（两步中转元工具 + SearchTools）。
	 * @param toolName 工具名
	 * @return true 表示任一模式元工具
	 */
	public static boolean isMetaTool(String toolName) {
		return isRelayMetaTool(toolName) || isSearchToolsTool(toolName);
	}

	/**
	 * 判断隐藏模式是否实际生效。
	 * <p>
	 * 隐藏模式依赖两个元工具（SearchExtraTools 发现 + ExecuteExtraTool 执行）构成两步工作流。 白名单排除了任一元工具时（如受限子
	 * Agent 的 tools 配置未含元工具），隐藏工具被广告却不可达（死角）： 此时应退化为全量模式——全量注入允许工具（排除元工具），隐藏工具仍可直接
	 * 调用，能力不损失。
	 * </p>
	 * @param mode 工具管理模式
	 * @param allAllowed 全量允许的工具名集合（白名单 ∩ 非 Agent 禁用）
	 * @return true 表示隐藏模式生效（模式为 HIDDEN 且两个元工具均在允许集内）
	 */
	public static boolean isHiddenModeEffective(ToolMode mode, Set<String> allAllowed) {
		return mode == ToolMode.HIDDEN && allAllowed.contains(ToolType.SEARCH_EXTRA_TOOLS.toolName())
				&& allAllowed.contains(ToolType.EXECUTE_EXTRA_TOOL.toolName());
	}

	/**
	 * 判断搜索模式是否实际生效。
	 * <p>
	 * 搜索模式依赖 SearchTools 元工具构成动态装载工作流。 白名单排除了 SearchTools 元工具时（受限子 Agent 未配置），搜索工具被广告却
	 * 不可达（死角）：此时应退化为全量模式——全量注入允许工具（排除元工具），能力不损失。
	 * </p>
	 * @param mode 工具管理模式
	 * @param allAllowed 全量允许的工具名集合（白名单 ∩ 非 Agent 禁用）
	 * @return true 表示搜索模式生效（模式为 SEARCH 且 SearchTools 元工具在允许集内）
	 */
	public static boolean isSearchModeEffective(ToolMode mode, Set<String> allAllowed) {
		return mode == ToolMode.SEARCH && allAllowed.contains(ToolType.SEARCH_TOOLS.toolName());
	}

	/**
	 * 判断当前模式是否需要隐藏非核心工具（隐藏/搜索模式公共特征 + 模式生效判定）。
	 * <p>
	 * 返回 true 表示非核心工具不进固定 tools 数组（需经元工具发现/装载）；返回 false 表示全量注入。
	 * </p>
	 * @param mode 工具管理模式
	 * @param allAllowed 全量允许的工具名集合
	 * @return true 表示需要隐藏非核心工具
	 */
	public static boolean isDeferredModeEffective(ToolMode mode, Set<String> allAllowed) {
		return isHiddenModeEffective(mode, allAllowed) || isSearchModeEffective(mode, allAllowed);
	}

	/**
	 * 计算固定注入 tools 数组的工具名集合（与注入物化、token 预算、isLoadedTool 判定同口径）。
	 * <p>
	 * 三种模式：
	 * </p>
	 * <ul>
	 * <li>HIDDEN 生效：核心工具 + MCP alwaysLoad + 两个两步中转元工具（SearchExtraTools +
	 * ExecuteExtraTool）</li>
	 * <li>SEARCH 生效：核心工具 + MCP alwaysLoad + SearchTools 元工具</li>
	 * <li>ALL / 模式退化：全量允许工具排除所有元工具——工具已全量注入、元工具无意义，排除避免浪费 token 并诱导冗余中转</li>
	 * </ul>
	 * @param mode 工具管理模式
	 * @param allAllowed 全量允许的工具名集合
	 * @param toolRegistry 工具注册中心（用于查询 MCP 工具的 alwaysLoad 标记）
	 * @return 固定注入工具名集合
	 */
	public static Set<String> computeFixedToolNames(ToolMode mode, Set<String> allAllowed, ToolRegistry toolRegistry) {
		if (isHiddenModeEffective(mode, allAllowed)) {
			Set<String> fixed = coreFixed(allAllowed, toolRegistry);
			fixed.add(ToolType.SEARCH_EXTRA_TOOLS.toolName());
			fixed.add(ToolType.EXECUTE_EXTRA_TOOL.toolName());
			return fixed;
		}
		if (isSearchModeEffective(mode, allAllowed)) {
			Set<String> fixed = coreFixed(allAllowed, toolRegistry);
			fixed.add(ToolType.SEARCH_TOOLS.toolName());
			return fixed;
		}
		return allAllowed.stream().filter(name -> !isMetaTool(name)).collect(Collectors.toSet());
	}

	/**
	 * 核心固定集：允许集内核心工具 + MCP alwaysLoad 并<b>排除全部元工具</b>（隐藏/搜索模式共用）。
	 * <p>
	 * 三个元工具（SearchExtraTools / ExecuteExtraTool / SearchTools）虽在 {@code ToolType} 中标记
	 * {@code coreTool=true}，但它们各自归属于特定模式，必须由 {@link #computeFixedToolNames}
	 * 按当前模式<b>显式</b> 注入本模式专属的元工具——若在此处不排除，经 {@code isCoreOrAlwaysLoad} 会把三个元工具全部捞进固定集， 导致
	 * HIDDEN 模式混入 SearchTools、SEARCH 模式混入两步中转元工具（跨模式互相污染、破坏模式隔离）。
	 * </p>
	 */
	private static Set<String> coreFixed(Set<String> allAllowed, ToolRegistry toolRegistry) {
		return allAllowed.stream()
			.filter(name -> isCoreOrAlwaysLoad(name, toolRegistry))
			.filter(name -> !isMetaTool(name))
			.collect(Collectors.toSet());
	}

	/**
	 * 计算工具定义展示/预算集（ToolStore whitelist 与 definitions 共用口径）。
	 * <p>
	 * 按当前生效模式<b>收窄元工具</b>：只会保留本模式专属的元工具，排除跨模式元工具。 收窄后经 Assembler 同步作为 storeWhitelist 与
	 * definitions 名单——白名单门禁、发现语料、前端 snapshot 均不再暴露/放行跨模式元工具， 从源头杜绝「SEARCH
	 * 模式装载中转元工具」「HIDDEN 模式中转 SearchTools」等模式混合体。
	 * </p>
	 * <ul>
	 * <li>HIDDEN 生效：保留本模式 SearchExtraTools + ExecuteExtraTool，排除 SearchTools</li>
	 * <li>SEARCH 生效：保留本模式 SearchTools，排除两个两步中转元工具</li>
	 * <li>ALL / 模式退化：排除全部元工具（工具全量注入，元工具无意义，展示口径与注入口径一致）</li>
	 * </ul>
	 * @param mode 工具管理模式
	 * @param allAllowed 全量允许的工具名集合
	 * @return 工具定义名集合（已按模式收窄元工具）
	 */
	public static Set<String> computeDefinitionNames(ToolMode mode, Set<String> allAllowed) {
		if (isHiddenModeEffective(mode, allAllowed)) {
			return allAllowed.stream().filter(name -> !isSearchToolsTool(name)).collect(Collectors.toSet());
		}
		if (isSearchModeEffective(mode, allAllowed)) {
			return allAllowed.stream().filter(name -> !isRelayMetaTool(name)).collect(Collectors.toSet());
		}
		return allAllowed.stream().filter(name -> !isMetaTool(name)).collect(Collectors.toSet());
	}

	/**
	 * 计算延迟加载（非核心隐藏）的工具名集合。
	 * <p>
	 * 模式未生效（ALL / 元工具被白名单排除）时返回空集； HIDDEN 生效时返回 allAllowed 中非核心/非 alwaysLoad 的工具名； SEARCH
	 * 生效时同样返回非核心/非 alwaysLoad 的工具名（供 SearchTools 发现范围）。
	 * </p>
	 * @param mode 工具管理模式
	 * @param allAllowed 全量允许的工具名集合
	 * @param toolRegistry 工具注册中心
	 * @return 隐藏工具名集合（模式未生效时为空集）
	 */
	public static Set<String> computeDeferred(ToolMode mode, Set<String> allAllowed, ToolRegistry toolRegistry) {
		if (!isDeferredModeEffective(mode, allAllowed)) {
			return Set.of();
		}
		// 排除元工具自身（元工具进 fixed，不算 deferred 发现目标）
		return allAllowed.stream()
			.filter(name -> !isCoreOrAlwaysLoad(name, toolRegistry))
			.filter(name -> !isMetaTool(name))
			.collect(Collectors.toSet());
	}

}