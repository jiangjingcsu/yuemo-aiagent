package com.yuemo.ai.chat.domain.model.session;

import java.util.Objects;
import java.util.Set;

/**
 * 工具权限配置值对象。
 * <p>
 * 描述一次 agent 调用中可用的工具集合，由 {@link AgentSnapshot} 在 turn 启动时快照持有。 三类集合语义互补：
 * </p>
 * <ul>
 * <li>{@code allowedTools}：允许调用的工具白名单（空集合表示不限制）</li>
 * <li>{@code deniedTools}：禁止调用的工具黑名单（优先级高于 allowed）</li>
 * <li>{@code autoApproveTools}：免询问自动批准的工具集合（无需用户授权）</li>
 * </ul>
 * <p>
 * 三类集合均为不可变拷贝（{@link Set#copyOf(Set)}），构造后不可修改；空集合合法。
 * </p>
 *
 * @param allowedTools 允许调用的工具名称集合（非 null，可为空集合）
 * @param deniedTools 禁止调用的工具名称集合（非 null，可为空集合）
 * @param autoApproveTools 免询问自动批准的工具名称集合（非 null，可为空集合）
 */
public record ToolPermissions(Set<String> allowedTools, Set<String> deniedTools, Set<String> autoApproveTools) {

	public ToolPermissions {
		allowedTools = copyOf(allowedTools, "allowedTools");
		deniedTools = copyOf(deniedTools, "deniedTools");
		autoApproveTools = copyOf(autoApproveTools, "autoApproveTools");
	}

	private static Set<String> copyOf(Set<String> value, String fieldName) {
		Objects.requireNonNull(value, fieldName + " 不能为空");
		return Set.copyOf(value);
	}

}
