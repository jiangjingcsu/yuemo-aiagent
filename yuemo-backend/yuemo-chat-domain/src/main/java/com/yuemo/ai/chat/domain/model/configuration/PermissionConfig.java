package com.yuemo.ai.chat.domain.model.configuration;

import java.util.List;

/**
 * 权限规则配置（permissions.json 根结构）。
 *
 * <p>
 * 单个权限配置文件的根结构，包含一组 {@link PermissionRule} 规则。 由 {@code PermissionConfigLoader} 从
 * {@code ~/.yuemoagent/permissions.json}（用户级）和
 * {@code <cwd>/.yuemoagent/permissions.json}（项目级）加载， 两层叠加保留（不覆盖），项目级规则在用户级之后评估， findLast
 * 语义下优先级更高。
 * </p>
 *
 * <p>
 * <b>JSON 格式</b>（对齐现有 {@link PermissionRule} 三字段结构）：
 * </p>
 * <pre>{@code
 * {
 *   "rules": [
 *     {"permission": "Bash", "pattern": "rm *", "effect": "ask"},
 *     {"permission": "Edit", "pattern": "*.env", "effect": "deny"},
 *     {"permission": "Read", "pattern": "*", "effect": "allow"}
 *   ]
 * }
 * }</pre>
 *
 * <p>
 * <b>与
 * {@link com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition#permissions()}
 * 的关系</b>： AgentDefinition.permissions() 是 agent 自身规则（从 agent.md frontmatter 加载），
 * PermissionConfig 是全局/项目级规则 （从 permissions.json 加载）。
 * 评估时合并：{@code [...globalRules, ...projectRules, ...agentPermissions]}， findLast 让 agent
 * 自身规则优先级最高。
 * </p>
 *
 * @param rules 权限规则列表（不可变，null 规整为空列表）
 */
public record PermissionConfig(List<PermissionRule> rules) {

	public PermissionConfig {
		rules = rules == null ? List.of() : List.copyOf(rules);
	}

	/** 返回空配置（无规则） */
	public static PermissionConfig empty() {
		return new PermissionConfig(List.of());
	}

}
