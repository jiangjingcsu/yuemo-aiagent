package com.yuemo.ai.chat.domain.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.configuration.PermissionDecision;
import com.yuemo.ai.chat.domain.model.configuration.PermissionRule;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.PermissionConfigProvider;

/**
 * 权限编排领域服务。
 *
 * <p>
 * 编排三个纯领域服务/端口：{@link PermissionGuard}（PermissionMode × ToolCategory 状态机） +
 * {@link PermissionEvaluator}（规则 findLast 匹配） + {@link PermissionConfigProvider}（global+project 规则加载）。
 * 对外暴露唯一 {@link #decide} 方法，返回 {@link DecisionResult}，调用方（如
 * {@code ParallelToolCallingManager}）按最终决策三分支处理（Allow 直行 / Deny 拒绝 / Ask 调 PermissionAskPort）。
 * </p>
 *
 * <p>
 * <b>DDD 分层依据</b>：PermissionGuard 与 PermissionEvaluator 是无 IO 依赖的纯领域服务（new 实例化，无状态）。
 * PermissionConfigProvider 是 domain 端口，由 infrastructure 层 PermissionConfigLoader 实现。本服务在 domain 层完成
 * "状态机决策 + 规则匹配"的编排--因 PermissionConfigProvider 是 domain port，故本类不引入跨层依赖，仍属 domain 层。
 * </p>
 *
 * <p>
 * 本类无 Spring 注解（domain 层严格无框架依赖），由 infrastructure 层调用方（如 ParallelToolCallingManager）
 * 构造注入 PermissionConfigProvider 后 new 实例化。PermissionGuard/PermissionEvaluator 内部 new（无状态）。
 * </p>
 *
 * <p>
 * <b>编排顺序</b>（对齐 claude code 的 hasPermissionsToUseToolInner 决策顺序）：
 * </p>
 * <ol>
 * <li>先做 PermissionGuard 状态机决策（PermissionMode × ToolCategory）</li>
 * <li>Allow -> 直接返回（DEFAULT+READ_ONLY、ACCEPT_EDITS+MUTATE_FILE、BYPASS_PERMISSIONS 全部走这里）</li>
 * <li>Deny -> 直接返回（PLAN 模式禁用修改类工具）</li>
 * <li>Ask -> 调 PermissionEvaluator 评估合并后的规则列表</li>
 * </ol>
 *
 * <p>
 * <b>guardDecision 透传</b>：{@link #decide} 返回 {@link DecisionResult}，同时携带 guardDecision（状态机决策）
 * 与 finalDecision（规则评估后的最终决策）。调用方（如 {@code ParallelToolCallingManager}）路径越权预检查时
 * 可复用 guardDecision，避免重复调用 {@link PermissionGuard#check}（同一 mode×category×toolName 必然返回同一结果）。
 * </p>
 *
 * <p>
 * <b>规则合并顺序</b>：{@code globalRules + projectRules + agent.permissions}。findLast 反向遍历语义下，
 * agent 自身规则（列表末尾）优先级最高，项目级次之，全局级最低--对齐 ResourceScope 优先级原则 (PROJECT &gt; GLOBAL) 与
 * "具体配置覆盖通用配置"的直觉。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(workspace, agent, mode, category, toolName, input)"] --> B["PermissionGuard.check"]
 *     B --> C{决策类型?}
 *     C -->|Allow| Z1["返回 Allow"]
 *     C -->|Deny| Z2["返回 Deny"]
 *     C -->|Ask| D["合并规则: globalRules + projectRules + agent.permissions"]
 *     D --> E["PermissionEvaluator.evaluate(rules, toolName, input)"]
 *     E --> Z3["返回规则评估结果"]
 * ```
 * @formatter:on
 */
public class PermissionService {

	private final PermissionGuard permissionGuard = new PermissionGuard();

	private final PermissionEvaluator permissionEvaluator = new PermissionEvaluator();

	private final PermissionConfigProvider permissionConfigProvider;

	/**
	 * 构造注入权限配置端口。
	 * @param permissionConfigProvider 权限规则配置提供者（infrastructure 层 PermissionConfigLoader
	 * 实现）
	 */
	public PermissionService(PermissionConfigProvider permissionConfigProvider) {
		this.permissionConfigProvider = permissionConfigProvider;
	}

	/**
	 * 决策权限，同时返回状态机决策与规则评估后的最终决策。
	 * <p>
	 * 编排流程：先做 PermissionGuard 状态机决策，Allow/Deny 直接作为最终决策返回；Ask 时合并规则列表 调
	 * {@link PermissionEvaluator#evaluate} 做规则匹配评估。
	 * </p>
	 * <p>
	 * <b>规则合并</b>：从 {@link PermissionConfigProvider#listRules(Workspace)} 获取
	 * global+project 规则（Provider 内部已合并），追加 agent 自身 permissions（findLast 让 agent
	 * 规则优先级更高）。
	 * </p>
	 * <p>
	 * <b>guardDecision 复用</b>：返回的 {@link DecisionResult#guardDecision()}
	 * 是纯状态机决策，与最终决策可能不同 （如 DEFAULT+MUTATE_FILE 时 guardDecision=Ask，但规则评估后
	 * finalDecision=Allow）。调用方路径越权预检查 需要状态机决策时直接取 guardDecision，避免重复调用
	 * {@link PermissionGuard#check}（同一入参结果必然相同）。
	 * </p>
	 * @param workspace 工作区聚合根（用于加载项目级权限规则），可 null（仅用全局规则）
	 * @param agent Agent 定义（提供 agent.permissions），可 null（无 agent 自身规则）
	 * @param mode 会话级权限模式，不能为 null
	 * @param category 工具危险类别，empty 表示未注册工具
	 * @param toolName 工具名，不能为 null 或空
	 * @param input 工具自行提取的匹配输入（文件路径/命令字符串等），可 null
	 * @return 权限决策结果（含状态机决策 guardDecision 与最终决策 finalDecision）
	 */
	public DecisionResult decide(Workspace workspace, AgentDefinition agent, PermissionMode mode,
			Optional<ToolCategory> category, String toolName, String input) {
		// 1. 状态机决策（纯 PermissionMode × ToolCategory 矩阵）
		PermissionDecision guardDecision = permissionGuard.check(mode, category, toolName);

		// 2. Allow/Deny 直接作为最终决策返回（无需规则匹配）
		if (guardDecision instanceof PermissionDecision.Allow || guardDecision instanceof PermissionDecision.Deny) {
			return new DecisionResult(guardDecision, guardDecision);
		}

		// 3. Ask -> 合并规则并评估
		// 合并顺序：globalRules + projectRules + agent.permissions
		// findLast 反向遍历让 agent 规则（末尾）优先级最高
		List<PermissionRule> merged = new ArrayList<>(permissionConfigProvider.listRules(workspace));
		if (agent != null) {
			merged.addAll(agent.permissions());
		}
		PermissionDecision finalDecision = permissionEvaluator.evaluate(merged, toolName, input);
		return new DecisionResult(guardDecision, finalDecision);
	}

	/**
	 * 权限决策结果值对象。
	 * <p>
	 * 携带状态机决策（{@link PermissionGuard#check}）与规则评估后的最终决策，供调用方区分"状态机允许"与"规则允许"，
	 * 路径越权预检查等场景复用 guardDecision 避免重复调用 PermissionGuard。
	 * </p>
	 *
	 * @param guardDecision PermissionGuard 状态机决策（Allow/Deny/Ask）
	 * @param finalDecision 最终决策（guardDecision 为 Allow/Deny 时两者相同；为 Ask 时为规则评估结果）
	 */
	public record DecisionResult(PermissionDecision guardDecision, PermissionDecision finalDecision) {
	}

}
