package com.yuemo.ai.chat.domain.port.gateway;

import java.util.List;

import com.yuemo.ai.chat.domain.model.configuration.RuleDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.registry.Reloadable;

/**
 * 规则文件提供者端口。
 * <p>
 * 将规则文件加载能力抽象为 domain 端口，供 application 层的 {@code YuemoChatContextAssemblerImpl} 调用， 避免
 * application 直接依赖 infrastructure 的 {@code RuleFileLoader}。
 * </p>
 * <p>
 * 由 infrastructure 层的 {@code RuleFileLoader} 实现。
 * </p>
 *
 * <p>
 * <b>两层来源</b>（对齐 Agents/Skills，Rules 无内置来源）：
 * <ul>
 * <li>全局级：{@code ~/.yuemoagent/rules/*.md}，启动时加载，所有 workspace 共享</li>
 * <li>项目级：{@code <cwd>/.yuemoagent/rules/*.md}，按 cwd 懒加载并缓存</li>
 * </ul>
 * 同名规则文件（全局与项目级）全部叠加保留，不覆盖，name 不保证唯一。
 * </p>
 *
 * <p>
 * <b>Yuemo.md 不在本端口范围</b>：Yuemo.md 是项目根规则文件（参考 Claude Code 的 CLAUDE.md）， 独立于
 * {@code rules/*.md} 目录规则，由 {@link YuemoMdProvider} 单独提供。
 * </p>
 *
 * <p>
 * 继承 {@link Reloadable}：调用 {@link #reload()} 清空所有缓存，下次查询重新读盘， 与
 * SkillRegistry/AgentRegistry 的 reload 语义一致。
 * </p>
 */
public interface RuleFileProvider extends Reloadable {

	/**
	 * 列出当前 Workspace 下生效的所有规则文件定义（全局级 + 项目级，全部叠加保留）。
	 * <p>
	 * 无规则文件时返回空列表。
	 * </p>
	 * @param workspace 工作区聚合根；为 null 时仅返回全局级规则
	 * @return 规则定义列表（全局 + 项目级叠加，name 不保证唯一）
	 */
	List<RuleDefinition> listRules(Workspace workspace);

}
