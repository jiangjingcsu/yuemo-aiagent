package com.yuemo.ai.chat.domain.port.gateway;

import java.util.List;

import com.yuemo.ai.chat.domain.model.configuration.PermissionRule;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.registry.Reloadable;

/**
 * 权限规则配置提供者端口。
 *
 * <p>
 * 将权限配置文件加载能力抽象为 domain 端口，供 application/infrastructure 层调用， 避免 application 直接依赖
 * infrastructure 的 {@code PermissionConfigLoader}。
 * </p>
 *
 * <p>
 * <b>两层来源</b>（对齐 Rules/YuemoMd，无内置来源）：
 * <ul>
 * <li>全局级：{@code ~/.yuemoagent/permissions.json}，启动时加载，所有 workspace 共享</li>
 * <li>项目级：{@code <cwd>/.yuemoagent/permissions.json}，按 cwd 懒加载并缓存</li>
 * </ul>
 * 同名规则全部叠加保留（不覆盖），与 {@link RuleFileProvider} 语义一致。 findLast 评估语义下，项目级规则优先级更高。
 * </p>
 *
 * <p>
 * <b>与 {@link RuleFileProvider} 的区别</b>：RuleFileProvider 加载的是规则文本（.md）， 用于拼装系统提示词；
 * 本端口加载的是结构化权限规则（JSON），用于 {@link com.yuemo.ai.chat.domain.service.PermissionEvaluator}
 * 评估。
 * </p>
 *
 * <p>
 * <b>与
 * {@link com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition#permissions()}
 * 的关系</b>： AgentDefinition.permissions() 是 agent 自身规则（从 agent.md frontmatter 加载），
 * 本端口提供的是全局/项目级规则。 评估时合并：{@code [...globalRules, ...projectRules, ...agentPermissions]}，
 * findLast 让 agent 自身规则优先级最高。
 * </p>
 *
 * <p>
 * 继承 {@link Reloadable}：调用 {@link #reload()} 清空所有缓存，下次查询重新读盘。
 * </p>
 */
public interface PermissionConfigProvider extends Reloadable {

	/**
	 * 列出当前 Workspace 下生效的所有权限规则（全局级 + 项目级叠加）。
	 * <p>
	 * 无权限配置文件时返回空列表。
	 * </p>
	 * @param workspace 工作区聚合根；为 null 时仅返回全局级规则
	 * @return 权限规则列表（全局 + 项目级叠加，findLast 评估语义下项目级优先级更高）
	 */
	List<PermissionRule> listRules(Workspace workspace);

}
