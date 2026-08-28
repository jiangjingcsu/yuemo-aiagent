package com.yuemo.ai.chat.domain.port.gateway;

import java.util.List;

import com.yuemo.ai.chat.domain.model.configuration.YuemoMdDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.registry.Reloadable;

/**
 * Yuemo.md 文件提供者端口。
 * <p>
 * 独立于 {@link RuleFileProvider}——Yuemo.md 是项目根规则文件（参考 Claude Code 的 CLAUDE.md）， 与
 * {@code .yuemoagent/rules/*.md} 目录规则是两类不同资源，独立加载、独立拼装为提示词段。
 * </p>
 *
 * <p>
 * <b>两层来源</b>：
 * <ul>
 * <li>全局级：{@code ~/.yuemoagent/Yuemo.md}，启动时加载，所有 workspace 共享</li>
 * <li>项目级：{@code <cwd>/Yuemo.md}，按 cwd 懒加载并缓存</li>
 * </ul>
 * 两层都存在时各自独立保留（不覆盖），由拼装器合并为同一段提示词。
 * </p>
 *
 * <p>
 * 继承 {@link Reloadable}：调用 {@link #reload()} 清空所有缓存，下次查询重新读盘。
 * </p>
 */
public interface YuemoMdProvider extends Reloadable {

	/**
	 * 列出当前 Workspace 下生效的 Yuemo.md 内容（全局级 + 项目级，各自独立保留）。
	 * <p>
	 * 无 Yuemo.md 文件时返回空列表；仅全局存在时返回单元素列表；两层都存在时返回双元素列表。
	 * </p>
	 * @param workspace 工作区聚合根；为 null 时仅返回全局级
	 * @return Yuemo.md 定义列表（全局在前，项目在后）
	 */
	List<YuemoMdDefinition> listYuemoMd(Workspace workspace);

}
