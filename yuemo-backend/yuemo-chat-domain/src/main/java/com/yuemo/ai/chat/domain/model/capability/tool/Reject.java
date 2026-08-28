package com.yuemo.ai.chat.domain.model.capability.tool;

/**
 * 拒绝执行决策。
 * <p>
 * 由 {@link ToolPolicy#decide(Tool, ToolCallRequest)} 在领域校验失败时返回，携带中文拒绝原因。
 * 适配器层（{@code DomainToolCallbackAdapter}）将 {@link #reason} 直接作为工具结果返回给 LLM， LLM 据此调整后续策略。
 * </p>
 *
 * <p>
 * 常见拒绝场景：
 * </p>
 * <ul>
 * <li>参数非法：offset 为负数、limit 小于 1、页码范围 startPage &gt; endPage 等</li>
 * <li>路径越权：resolveWithinMainDir 抛 SecurityException</li>
 * <li>前置条件不满足：workspace 未注入、文件不存在（决策阶段已知）等</li>
 * </ul>
 *
 * @param reason 拒绝原因（中文，直接返回给 LLM）
 */
public record Reject(String reason) implements Decision {

	/**
	 * Compact 构造器：校验拒绝原因非空。
	 * @param reason 拒绝原因
	 * @throws IllegalArgumentException 原因为 null 或空白时抛出
	 */
	public Reject {
		if (reason == null || reason.isBlank()) {
			throw new IllegalArgumentException("拒绝原因不能为空");
		}
	}

}
