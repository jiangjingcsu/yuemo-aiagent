package com.yuemo.ai.chat.infrastructure.ai.agent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.BuiltinAgentId;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprint;
import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprintScanner;
import com.yuemo.ai.chat.domain.model.configuration.CompatibilityChangedEvent;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.ReloadableContentSource;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;
import com.yuemo.ai.chat.infrastructure.ai.chat.ChatClientRegistry;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceDirNaming;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;

/**
 * Agent 注册中心适配器（三层加载 + 项目级懒加载缓存）。
 * <p>
 * 实现 domain 层的 {@link AgentRegistry} 端口，提供三层加载的 Agent 定义查询：
 * </p>
 * <ol>
 * <li>内置 Agent（classpath）：启动时加载，优先级最低（{@link ResourceScope#EMBEDDED}），可被用户级/项目级同名替换</li>
 * <li>全局级 Agent（{@link WorkspaceLayout#agentsDir()}）：启动时加载，覆盖同名内置（{@link ResourceScope#GLOBAL}）</li>
 * <li>项目级 Agent（{@link WorkspaceLayout#projectAgentsDir(Path)}）：按 workspace 懒加载并缓存，覆盖同名全局级/内置（{@link ResourceScope#PROJECT}）</li>
 * </ol>
 * <p>
 * 同名覆盖语义对齐 Skills：按 {@link ResourceScope#priority()} 升序排序后依次 put， 高优先级最后 put 覆盖低优先级
 * （优先级链：内置 &lt; 全局级 &lt; 项目级）。
 * </p>
 * <p>
 * 并发安全：{@link #globalAgents} 为 volatile 引用，启动时一次写入后只读；
 * {@link #projectAgentsByCwd} 为 {@link ConcurrentHashMap}，通过 {@code computeIfAbsent} 懒加载。
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["构造时"] --> B["loader.loadBuiltin()"]
 *     B --> C["loader.loadUser()"]
 *     C --> D["合并为 name→AgentDefinition 快照"]
 *     D --> E["volatile 引用替换"]
 *     F["listAgents/findByName(workspace)"] --> G{"workspace 为 null?"}
 *     G -->|是| H["仅返回全局快照"]
 *     G -->|否| I["computeIfAbsent 懒加载项目级"]
 *     I --> J["合并项目级覆盖同名"]
 *     J --> K["返回合并视图"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class YuemoAgentRegistryAdapter implements AgentRegistry, ReloadableContentSource {

	/** 全局 Agent 快照（内置 + 用户级，用户级覆盖同名内置），volatile 保证可见性，指向不可变 Map */
	private volatile Map<String, AgentDefinition> globalAgents;

	/**
	 * 项目级 Agent 缓存：{@link WorkspaceDirNaming#sanitize(Path)} -> (name -> AgentDefinition)
	 * <p>
	 * ponytail: 空结果也缓存以避免每次查询都重新扫描目录；项目级 Agent 配置变更可通过 {@link #reload()} 刷新。
	 * </p>
	 */
	private final ConcurrentHashMap<String, Map<String, AgentDefinition>> projectAgentsByCwd = new ConcurrentHashMap<>();

	private final AgentDefinitionLoader loader;

	/**
	 * 用于读取 settings.json 中的 {@code defaultAgent} 配置。 依赖 {@link ChatClientRegistry} 而非
	 * {@code ChatModelRegistry} 是因为前者已封装 {@code currentSettings()} 转发，避免本类直接耦合模型层。
	 */
	private final ChatClientRegistry chatClientRegistry;

	/**
	 * 构造时加载内置 + 用户级 Agent，合并为不可变快照。
	 * @param loader Agent 定义加载器
	 * @param chatClientRegistry ChatClient 注册中心（用于读取 settings.json 中的 defaultAgent 配置）
	 */
	public YuemoAgentRegistryAdapter(AgentDefinitionLoader loader, ChatClientRegistry chatClientRegistry) {
		this.loader = loader;
		this.chatClientRegistry = chatClientRegistry;
		this.globalAgents = loadGlobal();
		log.info("[AGENT-REGISTER] 全局注册表加载完成，共 {} 个 Agent", this.globalAgents.size());
	}

	/**
	 * 加载全局 Agent（内置 + 用户级），按 {@link ResourceScope#priority()} 升序 put， 高优先级最后 put 覆盖低优先级。
	 * <p>
	 * 同名覆盖时打 WARN 日志，与 Skill 的 {@code putWithOverrideLog} 行为对齐， 便于发现 Agent 与内置/全局的命名冲突。
	 * </p>
	 * @return 不可变的 name → AgentDefinition 映射
	 */
	private Map<String, AgentDefinition> loadGlobal() {
		List<AgentDefinition> all = new ArrayList<>();
		all.addAll(loader.loadBuiltin());
		all.addAll(loader.loadUser());
		// 按 priority 升序排序：GLOBAL(0) → EMBEDDED(2)，高优先级最后 put 覆盖低优先级
		all.sort(Comparator.comparingInt(a -> a.scope().priority()));
		Map<String, AgentDefinition> merged = new LinkedHashMap<>();
		for (AgentDefinition agent : all) {
			putWithOverrideLog(merged, agent);
		}
		return Map.copyOf(merged);
	}

	/**
	 * 将 Agent 放入合并 Map，若发生同名覆盖则打印 WARN 日志。
	 * <p>
	 * 对齐 Skill 的 {@code putWithOverrideLog}，让项目级/用户级 Agent 覆盖同名内置/全局时可见， 便于排查命名冲突。
	 * </p>
	 * @param merged 合并目标 Map
	 * @param agent 待放入的 Agent（已携带 scope 字段）
	 */
	private void putWithOverrideLog(Map<String, AgentDefinition> merged, AgentDefinition agent) {
		AgentDefinition existing = merged.put(agent.name(), agent);
		if (existing != null) {
			log.warn("[AGENT-REGISTER] Agent '{}' 被覆盖: {} -> {}", agent.name(), existing.scope(), agent.scope());
		}
	}

	@Override
	public List<AgentDefinition> listAgents(Workspace workspace) {
		Map<String, AgentDefinition> view = mergedView(workspace == null ? null : workspace.cwd());
		return view.values().stream().sorted(Comparator.comparing(AgentDefinition::name)).toList();
	}

	@Override
	public Optional<AgentDefinition> findByName(String name, Workspace workspace) {
		if (name == null || name.isBlank()) {
			return Optional.empty();
		}
		return Optional.ofNullable(mergedView(workspace == null ? null : workspace.cwd()).get(name));
	}

	@Override
	public Optional<AgentDefinition> defaultAgent() {
		// 仅从全局快照解析，不合并项目级（对齐 opencode：默认 Agent 是会话级概念）
		Collection<AgentDefinition> all = globalAgents.values();

		// 1. settings.json 配置的 defaultAgent（且 selectableAsPrimary）
		String configured = chatClientRegistry.currentSettings().chatModels() != null
				? chatClientRegistry.currentSettings().chatModels().defaultAgent() : null;
		if (configured != null && !configured.isBlank()) {
			Optional<AgentDefinition> hit = all.stream()
				.filter(a -> a.name().equals(configured) && a.selectableAsPrimary())
				.findFirst();
			if (hit.isPresent()) {
				return hit;
			}
			log.warn("[AGENT-REGISTER] 配置的 defaultAgent '{}' 不存在或不可选，回退到内置 CODER", configured);
		}

		// 2. 内置 CODER（对齐 opencode 的 "build"）
		Optional<AgentDefinition> coder = all.stream()
			.filter(a -> a.id().equals(BuiltinAgentId.CODER.code()) && a.selectableAsPrimary())
			.findFirst();
		if (coder.isPresent()) {
			return coder;
		}

		// 3. 第一个 selectableAsPrimary 的 Agent
		return all.stream().filter(AgentDefinition::selectableAsPrimary).findFirst();
	}

	/**
	 * 构建合并视图：全局快照 + 项目级 Agent（项目级覆盖同名全局级与内置）。
	 * <p>
	 * 按 {@link ResourceScope#priority()} 升序排序后依次 put， 高优先级最后 put 覆盖低优先级。项目级覆盖同名全局/内置时打
	 * WARN 日志， 内置 Agent 因 priority 最低可被项目级/全局级替换。
	 * </p>
	 * <p>
	 * ponytail: 项目级非空时每次复制新 Map，Agent 数量少（通常&lt;50）性能可接受； 若未来 Agent 规模增长，可改为不可变快照+版本号缓存。
	 * </p>
	 * @param cwd 项目工作目录；为 null 时仅返回全局快照
	 * @return 合并后的 Agent 视图（只读使用，不应修改）
	 */
	private Map<String, AgentDefinition> mergedView(Path cwd) {
		Map<String, AgentDefinition> projectAgents = projectAgentsOf(cwd);
		if (projectAgents.isEmpty()) {
			return globalAgents;
		}
		// 收集所有层级的 Agent，按 priority 升序排序后依次 put
		List<AgentDefinition> all = new ArrayList<>(globalAgents.values());
		all.addAll(projectAgents.values());
		all.sort(Comparator.comparingInt(a -> a.scope().priority()));
		Map<String, AgentDefinition> merged = new LinkedHashMap<>();
		for (AgentDefinition agent : all) {
			putWithOverrideLog(merged, agent);
		}
		return merged;
	}

	/**
	 * 获取指定 cwd 的项目级 Agent（懒加载并缓存到 {@link #projectAgentsByCwd}）。
	 * @param cwd 项目工作目录；为 null 时返回空 Map
	 * @return 该 cwd 下的项目级 Agent 不可变快照（无则返回空 Map）
	 */
	private Map<String, AgentDefinition> projectAgentsOf(Path cwd) {
		if (cwd == null) {
			return Map.of();
		}
		String key = WorkspaceDirNaming.sanitize(cwd);
		return projectAgentsByCwd.computeIfAbsent(key, k -> {
			Map<String, AgentDefinition> merged = new LinkedHashMap<>();
			for (AgentDefinition agent : loader.loadProject(cwd)) {
				putWithOverrideLog(merged, agent);
			}
			log.info("[AGENT-REGISTER] 项目级 Agent 加载完成: cwd={} 共 {} 个", cwd, merged.size());
			return Map.copyOf(merged);
		});
	}

	@Override
	public void reload() {
		// ponytail: 非原子两步刷新（对齐 Skills/Rules）。先把新全局加载到局部变量——加载期间并发读仍用旧 globalAgents +
		// 旧项目缓存，
		// 保持旧快照自洽；随后清空项目缓存、最后原子替换 globalAgents，缩短"新全局+旧项目"混合视图窗口。
		// reload 是低频手动操作，未引入全局锁；天花板：极端并发下仍可能瞬时混合，可接受。
		Map<String, AgentDefinition> newGlobal = loadGlobal();
		this.projectAgentsByCwd.clear();
		this.globalAgents = newGlobal;
		log.info("[AGENT-REGISTER] reload 完成，共 {} 个 Agent", this.globalAgents.size());
	}

	/**
	 * 兼容开关热切换时清空缓存重扫（项目级 Agent 的外部兼容目录随开关变化）。
	 * <p>
	 * 仅监听 {@link CompatibilityChangedEvent}（三个外部兼容开关任一变化时发布），而非旧的整快照事件——避免改 无关配置误触发 Agent
	 * 重扫。
	 * </p>
	 * @param event 兼容开关变更事件（收到即重扫）
	 */
	@EventListener(CompatibilityChangedEvent.class)
	public void onCompatibilityChanged(CompatibilityChangedEvent event) {
		reload();
	}

	// ============ ReloadableContentSource 实现 ============

	@Override
	public String resourceType() {
		return "agent";
	}

	@Override
	public ContentFingerprint fingerprint(Workspace workspace) {
		List<Path> dirs = new ArrayList<>();
		dirs.add(WorkspaceLayout.agentsDir());
		if (workspace != null && workspace.cwd() != null) {
			dirs.add(WorkspaceLayout.projectAgentsDir(workspace.cwd()));
			// 外部兼容 agent 目录（Trae/Claude Code），reload 时由 loader 按开关决定是否读取；感知一并覆盖避免遗漏
			dirs.add(WorkspaceLayout.projectTraeAgentsDir(workspace.cwd()));
			dirs.add(WorkspaceLayout.projectClaudeAgentsDir(workspace.cwd()));
		}
		return ContentFingerprint.aggregate(dirs.stream().map(ContentFingerprintScanner::fingerprint).toList());
	}

}
