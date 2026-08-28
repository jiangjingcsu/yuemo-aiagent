package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.constants.HiddenToolsConstants;
import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;

import org.springframework.stereotype.Component;

/**
 * 隐藏工具段拼装器（HIDDEN_TOOLS）。
 * <p>
 * 隐藏工具模式开启且存在延迟加载工具时产出。读取 {@link SystemPromptContext#deferredToolNames()} 与
 * {@link SystemPromptContext#toolMode()}，按模式渲染简短的工作流引导 + 纯工具名列表（对齐 Claude Code 的 deferred
 * 工具提示词做法——只列名、不附描述，让工具名本身成为 LLM 搜索/装载的锚点，避免描述膨胀挤占 token 与 prefix-cache 前缀）：
 * </p>
 * <ul>
 * <li><b>HIDDEN</b>：两步中转。引导 LLM 用 {@code SearchExtraTools}（发现）+
 * {@code ExecuteExtraTool}（中转执行） 调用未在 tools 数组中声明的工具。</li>
 * <li><b>SEARCH</b>：动态装载。引导 LLM 用 {@code SearchTools} 搜索并装载目标工具，装载成功后直接调用。</li>
 * </ul>
 * <p>
 * <b>deferredToolNames 来源</b>：由 {@code YuemoChatContextAssemblerImpl} 在组装阶段预计算（全量工具 -
 * 核心工具 - alwaysLoad 工具），通过 {@link SystemPromptContext} 传入。本 Provider 不自行计算——避免与
 * StreamCallbacks 的 {@code resolveLoadedToolNames} 产生重复计算路径。
 * </p>
 * <p>
 * 排在 {@link SectionOrders#HIDDEN_TOOLS}（紧随 TOOL_POLICY 之后），作为行为规范段的组成部分。
 * </p>
 */
@Component
public class HiddenToolsSectionProvider implements PromptSectionProvider {

	@Override
	public SectionKey sectionKey() {
		return SystemSectionKey.HIDDEN_TOOLS;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		Set<String> deferred = ctx.deferredToolNames();
		if (deferred.isEmpty()) {
			return List.of();
		}
		// 按模式分流渲染：HIDDEN 走两步中转（SearchExtraTools 发现 + ExecuteExtraTool 执行）；
		// SEARCH 走 SearchTools 动态装载后直接调用。两者都只列纯工具名，让 LLM 据此锚定搜索/装载目标。
		String text = ctx.toolMode() == ToolMode.SEARCH ? buildSearchSectionText(deferred)
				: buildHiddenSectionText(deferred);
		return List.of(new PromptSection(SystemSectionKey.HIDDEN_TOOLS, text));
	}

	/**
	 * 构建隐藏工具段 markdown 文本（HIDDEN 模式：两步中转工作流）。
	 * <p>
	 * 简短说明 + 纯工具名列表。工具名按字典序排序保证输出稳定（跨 turn / 跨 session 一致，利于 prefix caching）。
	 * </p>
	 * @param deferred 隐藏工具名集合
	 * @return 隐藏工具段 markdown 文本
	 */
	private String buildHiddenSectionText(Set<String> deferred) {
		return "# 隐藏工具（延迟加载）\n\n" + "以下工具已启用但<b>未在工具列表中声明，禁止直接调用</b>（直接调用会失败）。仅作发现参考，需要时用 "
				+ ToolType.SEARCH_EXTRA_TOOLS.toolName() + " 搜索（query 支持 `" + HiddenToolsConstants.SELECT_PREFIX
				+ "name` 精确选择），找到后用 " + ToolType.EXECUTE_EXTRA_TOOL.toolName() + " 传入 `"
				+ HiddenToolsConstants.PARAM_TOOL_NAME + "` 与 `" + HiddenToolsConstants.PARAM_PARAMS + "` 执行。\n\n"
				+ "可用隐藏工具：\n\n" + buildToolList(deferred);
	}

	/**
	 * 构建隐藏工具段 markdown 文本（SEARCH 模式：SearchTools 动态装载工作流）。
	 * <p>
	 * 与 HIDDEN 模式共享<b>纯工具名列表</b>——但机制是先用 {@code SearchTools} 把目标工具<b>装载进 tools 数组</b>，
	 * 装载成功后直接 emit 调用、无需中转。文案据此区分，并以「未装载不得直接调用」的把住 {@code ParallelToolCallingManager}
	 * 的"未注册回调"风险。
	 * </p>
	 * @param deferred 隐藏工具名集合
	 * @return 隐藏工具段 markdown 文本
	 */
	private String buildSearchSectionText(Set<String> deferred) {
		return "## 隐藏工具（延迟加载，SearchTools 装载后调用）\n\n" + "以下工具已启用但<b>未装载，禁止直接调用</b>（直接调用会失败）。仅作发现参考，需要时先用 "
				+ ToolType.SEARCH_TOOLS.toolName() + " 搜索并装载目标工具（query 支持 `" + HiddenToolsConstants.SELECT_PREFIX
				+ "name` 精确装载），<b>装载成功后</b>才可直接调用。\n\n" + "可用隐藏工具：\n\n" + buildToolList(deferred);
	}

	/**
	 * 渲染纯工具名列表（按字典序，仅列名不附描述）。
	 * @param deferred 隐藏工具名集合
	 * @return 工具名列表 markdown 文本
	 */
	private String buildToolList(Set<String> deferred) {
		return deferred.stream().sorted().map(name -> "- " + name).collect(Collectors.joining("\n"));
	}

}