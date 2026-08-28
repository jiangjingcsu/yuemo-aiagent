package com.yuemo.ai.chat.domain.model.chatcontext;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Turn 级工具白名单容器 -- 由 Skill 的 allowedTools 声明驱动。
 * <p>
 * <b>职责</b>：持有当前 turn 内被 skill 声明「自动放行」的工具名集合，让 {@code ParallelToolCallingManager}
 * 在权限决策时跳过 Ask 询问，避免 skill 工作流中被频繁打断。
 * </p>
 *
 * <p>
 * <b>生命周期</b>：per-turn。由 {@code YuemoSessionEventGatewayAdapter} 在每个 turn 开始时新建实例注入
 * Spring AI ToolContext Map（Map 随 Prompt 一起被丢弃，turn 结束自动 GC）。skill 加载成功后通过
 * {@code SkillToolExecutor} 把 {@code allowedTools} 追加进白名单。
 * </p>
 *
 * <p>
 * <b>与 {@link ToolWhitelistHolder} 的区别</b>：
 * </p>
 * <ul>
 * <li>{@code ToolWhitelistHolder} 是 per-session 维度，持有不可变 {@link ToolWhitelist}，agent 切换时整体替换</li>
 * <li>本类是 per-turn 维度，持有可变 Set，skill 加载时动态追加</li>
 * <li>语义不同：前者定义「可用工具集」，后者定义「免询问工具集」</li>
 * </ul>
 *
 * <p>
 * <b>线程安全</b>：基于 {@link ConcurrentHashMap#newKeySet()}，支持同 turn 内多个工具并行执行时 skill
 * 加载与白名单读取并发。同 turn 工具并行度有限（受 LLM tool_calls 数量约束），无需额外同步。
 * </p>
 *
 * <p>
 * <b>安全兜底</b>：白名单仅跳过 Ask 询问，不能覆盖 PermissionService 的显式 Deny 决策（由
 * {@code ParallelToolCallingManager} 在 decide 之后检查 finalDecision 是否为 Ask 再决定是否应用白名单）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Gateway as YuemoSessionEventGatewayAdapter
 *     participant Holder as TurnToolWhitelistHolder
 *     participant Skill as SkillToolExecutor
 *     participant Mgr as ParallelToolCallingManager
 *
 *     Gateway->>Holder: new TurnToolWhitelistHolder() (turn 开始)
 *     Gateway->>Holder: 注入 ToolContext Map
 *     Skill->>Holder: addAll(allowedTools) (skill 加载成功)
 *     Mgr->>Holder: contains(toolName) (权限决策前)
 *     Holder-->>Mgr: true → 跳过 Ask
 * ```
 * @formatter:on
 */
public final class TurnToolWhitelistHolder {

	/** 免询问工具名集合（动态追加，turn 结束随 Map GC 自动失效） */
	private final Set<String> allowedToolNames = ConcurrentHashMap.newKeySet();

	/**
	 * 追加单个工具名到白名单。
	 * <p>
	 * 空白值静默跳过（allowedTools 来自 frontmatter 解析，可能含空白元素，属信任边界处输入校验）。
	 * </p>
	 * @param toolName 工具名（如 "Read"、"Bash"）
	 */
	public void add(String toolName) {
		if (toolName == null || toolName.isBlank()) {
			return;
		}
		allowedToolNames.add(toolName);
	}

	/**
	 * 批量追加工具名到白名单。
	 * @param toolNames 工具名集合（由 SkillDefinition.allowedTools() 保证非 null）
	 */
	public void addAll(Collection<String> toolNames) {
		toolNames.forEach(this::add);
	}

	/**
	 * 检查工具名是否在白名单中。
	 * @param toolName 工具名（由调用方保证非 null）
	 * @return true 表示在白名单中（应跳过 Ask 询问）
	 */
	public boolean contains(String toolName) {
		return allowedToolNames.contains(toolName);
	}

}
