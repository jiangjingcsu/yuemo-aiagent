package com.yuemo.ai.chat.domain.service;

import java.util.List;

import com.yuemo.ai.chat.domain.model.configuration.PermissionDecision;
import com.yuemo.ai.chat.domain.model.configuration.PermissionRule;

/**
 * 权限规则评估器（领域服务）。
 *
 * <p>
 * 统一编排规则列表的 findLast + matchesPermission + matchesPattern 评估， 返回
 * {@link PermissionDecision}。默认效果：未匹配任何规则时返回 {@link PermissionDecision.Ask}（保守策略）。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做"规则匹配评估"，不处理 PermissionMode 状态机分支（PLAN/BYPASS_PERMISSIONS/
 * ACCEPT_EDITS）。PLAN 模式下禁所有修改类工具、BYPASS_PERMISSIONS 模式下跳过权限提示等行为， 由外层
 * {@link PermissionGuard} + {@code PermissionService} 编排（基于 {@link com.yuemo.ai.chat.domain.enums.ToolCategory}
 * 判定修改类工具）。
 * </p>
 *
 * <p>
 * <b>规则来源</b>：本类不关心规则来源（Agent 自身 {@code permissions()} 或全局/项目级 {@code permissions.json}）。 调用方
 * （如 {@code PermissionService}）负责按"globalRules + projectRules + agent.permissions"顺序合并后传入， findLast
 * 反向遍历语义让列表末尾的规则优先级更高——即 agent 自身规则覆盖项目级、项目级覆盖全局级。
 * </p>
 *
 * <p>
 * 评估流程（findLast 语义）：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TB
 *     A["evaluate(rules, toolName, input)"] --> B["反向遍历 rules"]
 *     B --> C{找到 matchesPermission AND matchesPattern 的 rule?}
 *     C -->|否| D["返回默认 Ask（未匹配规则）"]
 *     C -->|是| E["将 rule.effect 转为 PermissionDecision"]
 *     E --> F{effect?}
 *     F -->|ALLOW| G["返回 Allow（含 reason 上下文）"]
 *     F -->|DENY| H["返回 Deny（含 reason + errorCode）"]
 *     F -->|ASK| I["返回 Ask（含 reason 上下文）"]
 * ```
 * @formatter:on
 */
public class PermissionEvaluator {

	/** 默认效果：未匹配任何规则时返回 Ask（保守策略，对齐 claude code 默认行为） */
	private static final PermissionDecision DEFAULT_DECISION = new PermissionDecision.Ask("未匹配任何权限规则，按默认策略走 Ask");

	/** 规则命中 DENY 时的错误码（前端展示 + 日志分类用） */
	private static final String ERROR_CODE_PERMISSION_RULE_DENY = "PERMISSION_RULE_DENY";

	/**
	 * 评估权限。
	 * <p>
	 * 评估流程（findLast 语义）：反向遍历 {@code rules}，找第一条同时满足
	 * {@link PermissionRule#matchesPermission(String)} 和
	 * {@link PermissionRule#matchesPattern(String)} 的规则，将其 effect 转为
	 * {@link PermissionDecision}。都不匹配则返回默认 {@link PermissionDecision.Ask}。
	 * </p>
	 * <p>
	 * <b>findLast 语义说明</b>：反向遍历让后配置的规则优先级更高，对齐 opencode 的规则合并语义 —— 当多条规则匹配同一 (permission,
	 * pattern) 组合时，后写的覆盖先写的。例如先配 {@code Edit * ALLOW} 再配 {@code Edit *.env DENY}， 评估
	 * {@code config.env} 时会命中 DENY（反向遍历先遇到 *.env 规则）。
	 * </p>
	 * <p>
	 * <b>规则合并顺序</b>（由调用方 {@code PermissionService} 负责）：
	 * {@code globalRules + projectRules +
	 * agent.permissions}。findLast 反向遍历语义下，agent 自身规则（列表末尾）优先级最高， 项目级次之，全局级最低。
	 * </p>
	 * @param rules 合并后的权限规则列表（global+project+agent），不能为 null（可为空列表）
	 * @param toolName 工具名，不能为 null 或空
	 * @param input 工具自行提取的匹配输入（文件路径/命令字符串等），可 null
	 * @return 评估结果
	 */
	public PermissionDecision evaluate(List<PermissionRule> rules, String toolName, String input) {
		if (rules == null) {
			throw new IllegalArgumentException("rules 不能为空");
		}
		if (toolName == null || toolName.isBlank()) {
			throw new IllegalArgumentException("toolName 不能为空");
		}
		for (int i = rules.size() - 1; i >= 0; i--) {
			PermissionRule rule = rules.get(i);
			if (rule.matchesPermission(toolName) && rule.matchesPattern(input)) {
				return toDecision(rule, toolName, input);
			}
		}
		return DEFAULT_DECISION;
	}

	/**
	 * 将规则效果转换为 {@link PermissionDecision}，携带 reason 上下文。
	 * <p>
	 * reason 字符串包含命中规则的全字段 + 实际输入，便于前端展示与日志排查。
	 * </p>
	 * @param rule 命中的规则
	 * @param toolName 工具名
	 * @param input 匹配输入
	 * @return 转换后的 PermissionDecision
	 */
	private static PermissionDecision toDecision(PermissionRule rule, String toolName, String input) {
		String reason = String.format("rule[permission=%s, pattern=%s, effect=%s] matched: tool=%s, input=%s",
				rule.permission(), rule.pattern(), rule.effect().code(), toolName, input);
		return switch (rule.effect()) {
			case ALLOW -> new PermissionDecision.Allow(reason);
			case DENY -> new PermissionDecision.Deny(reason, ERROR_CODE_PERMISSION_RULE_DENY);
			case ASK -> new PermissionDecision.Ask(reason);
		};
	}

}
