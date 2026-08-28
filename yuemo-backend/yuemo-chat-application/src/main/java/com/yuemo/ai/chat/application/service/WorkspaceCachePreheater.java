package com.yuemo.ai.chat.application.service;

import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.RuleFileProvider;
import com.yuemo.ai.chat.domain.port.gateway.YuemoMdProvider;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;
import com.yuemo.ai.chat.domain.port.registry.SkillRegistry;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

/**
 * 工作区项目级缓存预热器。
 * <p>
 * 统一封装"skills/agents/rules/yuemoMd 缓存预热"逻辑,供
 * {@link WorkspaceApplicationService#createWorkspace}/{@link WorkspaceApplicationService#switchWorkspace}
 * 共用,消除多处重复的预热代码。
 * </p>
 * <p>
 * 预热通过调用各 Registry/Provider 的查询方法触发其内部 {@code computeIfAbsent} 懒加载(rules/yuemoMd 同理触发缓存填充)。
 * 旧工作区的项目级缓存保留(切回去时直接命中,无需重扫),仅预热新工作区。
 * </p>
 * <p>
 * <b>项目级目录不再主动创建</b>:{@code AgentDefinitionLoader.loadProject}/{@code RuleFileLoader.loadProject}/
 * {@code SkillScanner.loadProject} 在读盘时若子目录不存在,则打印日志并返回空列表
 * (用户手动维护的配置目录,空目录无意义),不再调用 {@code WorkspaceLayout.ensureDir(...)}。本类仅负责触发懒加载。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["preheatProjectCaches(workspace)"] --> B["skillRegistry.listAll(workspace)"]
 *     B --> C["agentRegistry.listAgents(workspace)"]
 *     C --> D["ruleFileProvider.listRules(workspace)"]
 *     D --> E["yuemoMdProvider.listYuemoMd(workspace)"]
 *     E --> F["日志:预热完成"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public final class WorkspaceCachePreheater {

	private final SkillRegistry skillRegistry;

	private final AgentRegistry agentRegistry;

	private final RuleFileProvider ruleFileProvider;

	private final YuemoMdProvider yuemoMdProvider;

	public WorkspaceCachePreheater(SkillRegistry skillRegistry, AgentRegistry agentRegistry,
			RuleFileProvider ruleFileProvider, YuemoMdProvider yuemoMdProvider) {
		this.skillRegistry = skillRegistry;
		this.agentRegistry = agentRegistry;
		this.ruleFileProvider = ruleFileProvider;
		this.yuemoMdProvider = yuemoMdProvider;
	}

	/**
	 * 预热指定工作区下的 skills/agents/rules/yuemoMd 缓存。
	 * <p>
	 * 触发各 Registry/Provider 内部 {@code computeIfAbsent} 懒加载,将新工作区的项目级配置读盘并缓存。 读盘过程中各
	 * Loader 会自行 ensure 项目级目录存在 (见各 Loader 的 loadProject 方法)。 旧工作区的项目级缓存保留以便切回时直接命中。
	 * </p>
	 * @param workspace 工作区聚合根
	 */
	public void preheatProjectCaches(Workspace workspace) {
		skillRegistry.listAll(workspace);
		agentRegistry.listAgents(workspace);
		ruleFileProvider.listRules(workspace);
		yuemoMdProvider.listYuemoMd(workspace);
		log.info("[WORKSPACE] 项目级缓存预热完成: cwd={}", workspace.cwd());
	}

}
