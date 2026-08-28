package com.yuemo.ai.chat.domain.model.chatcontext;

/**
 * 工具白名单容器 -- ChatContext 5 个内部组件之一。
 * <p>
 * <b>职责</b>：持有 {@link ToolWhitelist}，agent 切换时更新。
 * </p>
 * <p>
 * <b>角色定位</b>：
 * </p>
 * <ul>
 * <li>不参与事件流（工具白名单不是事件）</li>
 * <li>仅由 Assembler 在 session 创建时初始化 + 切换 agent 时更新</li>
 * <li>提供给 ToolCallbackProvider 解析可用工具集</li>
 * </ul>
 * <p>
 * <b>线程安全</b>：volatile 保证可见性，单写多读场景下无需 synchronized。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Assembler
 *     participant TPH as ToolWhitelistHolder
 *
 *     Assembler->>TPH: initialize(initial)
 *     Note over TPH: toolWhitelist = initial
 *
 *     Assembler->>TPH: reload(newPolicy)
 *     Note over TPH: toolWhitelist 替换为 newPolicy
 *
 *     Assembler->>TPH: toolWhitelist()
 *     TPH-->>Assembler: ToolWhitelist
 * ```
 * @formatter:on
 */
public final class ToolWhitelistHolder {

	/** 工具白名单（reload 时可更新，如切换 agent 导致工具集变化） */
	private volatile ToolWhitelist toolWhitelist;

	/**
	 * session 创建时一次性初始化。
	 * @param initial 初始工具白名单，不能为 null
	 */
	public void initialize(ToolWhitelist initial) {
		if (initial == null) {
			throw new IllegalArgumentException("工具白名单不能为空");
		}
		this.toolWhitelist = initial;
	}

	/**
	 * agent 切换时重新加载。
	 * @param newPolicy 新工具白名单，不能为 null
	 */
	public void reload(ToolWhitelist newPolicy) {
		if (newPolicy == null) {
			throw new IllegalArgumentException("工具白名单不能为空");
		}
		this.toolWhitelist = newPolicy;
	}

	/**
	 * 返回当前工具白名单。
	 * @return 工具白名单（可能为 null，仅 initialize 之前）
	 */
	public ToolWhitelist toolWhitelist() {
		return toolWhitelist;
	}

}
