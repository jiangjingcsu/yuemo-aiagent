package com.yuemo.ai.chat.infrastructure.ai.skill;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprint;
import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprintScanner;
import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.configuration.CompatibilityChangedEvent;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.ReloadableContentSource;
import com.yuemo.ai.chat.domain.port.registry.SkillRegistry;
import com.yuemo.ai.chat.infrastructure.ai.mcp.McpSkillLoader;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceDirNaming;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;

/**
 * Skill 注册中心适配器（Loader 聚合 + 全量缓存 + 渐进式披露）。
 * <p>
 * 实现 domain 层的 {@link SkillRegistry} 端口。对齐 YuemoAgentRegistryAdapter 的 Loader 模式：通过
 * {@link SkillScanner} 的三层加载方法（loadBuiltin/loadUser/loadProject）聚合各来源的加载逻辑， 加载阶段一次性读取所有
 * SKILL.md 正文存入 {@link SkillDefinition#content()} 全量缓存，之后进程级不再读盘。
 * </p>
 *
 * <p>
 * <b>同名覆盖优先级</b>：项目级 &gt; 全局级 &gt; 内置（内置生效优先级最低，可被用户级/项目级替换）。合并时按优先级从低到高依次 put 到合并
 * Map，后 put 的覆盖先 put 的，确保高优先级胜出。优先级由 {@link ResourceScope#priority()} 定义。
 * </p>
 *
 * <p>
 * <b>渐进式披露</b>：
 * <ul>
 * <li>SkillTool 调用时 - 返回 metadata.content（已缓存的正文）+ 附属文件采样清单</li>
 * </ul>
 * </p>
 * <p>
 * 用户消息 SKILLS 段的拼装职责由 infrastructure 层的
 * {@code com.yuemo.ai.chat.infrastructure.ai.prompt.section.SkillsSectionProvider} 接管， Registry 仅负责加载/缓存/查询
 * Skill 元数据，单一职责。
 * </p>
 *
 * <p>
 * <b>失效机制</b>：{@link #reload()} 手动全量刷新，清空所有缓存重新加载。不监听文件变更（改文件需调用 reload）。
 * </p>
 *
 * <p>
 * 并发安全：{@link #globalSkills} 为 volatile 引用，加载时一次写入后只读； {@link #projectSkillsByCwd} 为
 * {@link ConcurrentHashMap}，通过 {@code computeIfAbsent} 懒加载。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["构造时"] --> B["scanner.loadBuiltin() + scanner.loadUser()"]
 *     B --> C["按优先级排序: EMBEDDED -> GLOBAL"]
 *     C --> D["依次 put 合并(同名 WARN, 高优先级覆盖)"]
 *     D --> E["volatile globalSkills 替换"]
 *     F["listAll/findByName(workspace)"] --> G{"workspace 为 null?"}
 *     G -->|是| H["仅返回 globalSkills"]
 *     G -->|否| I["computeIfAbsent 懒加载项目级"]
 *     I --> J["scanner.loadProject(cwd) 按优先级合并"]
 *     J --> K["mergedView: MCP+内置+全局 先放, 项目级后放覆盖"]
 *     K --> L["返回合并视图"]
 *     M["reload()"] --> N["局部加载新全局 -> 清空项目缓存 -> 替换 globalSkills"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class YuemoSkillRegistryAdapter implements SkillRegistry, ReloadableContentSource {

	private final SkillScanner scanner;

	/**
	 * MCP Skill 加载器（动态来源，server 连接/断开时变化）。
	 * <p>
	 * 通过 {@link McpSkillLoader#listAll()} 拉取所有已连接 MCP server 暴露的 {@code skill://} 资源， 在
	 * {@link #mergedView(Path)} 中合并到本地 Skill 视图。MCP Skills 优先级最低， 可被本地同名 Skill 覆盖。
	 * </p>
	 */
	private final McpSkillLoader mcpSkillLoader;

	/**
	 * 全局 Skills 快照（内置 + 用户级，用户级覆盖同名内置），volatile 保证可见性，指向不可变 Map。 metadata 已含正文
	 * content，全量缓存。
	 */
	private volatile Map<String, SkillDefinition> globalSkills;

	/**
	 * 项目级 Skills 缓存：{@link WorkspaceDirNaming#sanitize(Path)} -> (name ->
	 * SkillDefinition)
	 * <p>
	 * ponytail: 空结果也缓存以避免每次查询都重新扫描目录；项目级 Skill 配置变更可通过 {@link #reload()} 刷新。
	 * </p>
	 */
	private final ConcurrentHashMap<String, Map<String, SkillDefinition>> projectSkillsByCwd = new ConcurrentHashMap<>();

	/**
	 * 构造时通过 {@link SkillScanner} 加载全局 Skill（内置 + 用户级），合并为不可变快照。
	 * @param scanner Skill 文件扫描器（对齐 AgentDefinitionLoader 的 Loader 角色）
	 * @param mcpSkillLoader MCP Skill 加载器（动态来源）
	 */
	public YuemoSkillRegistryAdapter(SkillScanner scanner, McpSkillLoader mcpSkillLoader) {
		this.scanner = scanner;
		this.mcpSkillLoader = mcpSkillLoader;
		this.globalSkills = loadGlobal();
		log.info("[SKILL-REGISTER] 全局注册表加载完成，共 {} 个 Skill", this.globalSkills.size());
	}

	/**
	 * 加载全局 Skill：通过 {@link SkillScanner#loadBuiltin()} + {@link SkillScanner#loadUser()}
	 * 聚合， 按优先级从低到高 put 合并。
	 * <p>
	 * 用户级覆盖同名内置（内置优先级最低，可被外置替换）。metadata 已含正文（全量缓存）。描述过短的 WARN 在此阶段一次性打印，避免渲染期重复刷屏。
	 * </p>
	 * @return 不可变的 name -> SkillDefinition 映射（含正文）
	 */
	private Map<String, SkillDefinition> loadGlobal() {
		Map<String, SkillDefinition> merged = new LinkedHashMap<>();
		// 按优先级从低到高依次 put：EMBEDDED(0) 先放，GLOBAL(1) 后放覆盖同名内置
		mergeSkills(merged, scanner.loadBuiltin());
		mergeSkills(merged, scanner.loadUser());
		warnShortDescriptions(merged);
		return Map.copyOf(merged);
	}

	/**
	 * 加载指定 cwd 的项目级 Skill：通过 {@link SkillScanner#loadProject(Path)} 获取。
	 * <p>
	 * 加载后基于传入的全局快照检测被全局 Skill 覆盖的情况并打印 WARN（使用快照避免 reload 并发时读到漂移的 globalSkills 字段）。
	 * </p>
	 * @param cwd 项目工作目录
	 * @param globalSnapshot 调用时刻的全局 Skill 快照，仅用于覆盖检测日志
	 * @return 不可变的 name -> SkillDefinition 映射（含正文）
	 */
	private Map<String, SkillDefinition> loadProject(Path cwd, Map<String, SkillDefinition> globalSnapshot) {
		Map<String, SkillDefinition> merged = new LinkedHashMap<>();
		mergeSkills(merged, scanner.loadProject(cwd));
		// 项目级优先级最高，检测覆盖同名全局 Skill 的情况（mergedView 时不重复打印）
		for (String name : merged.keySet()) {
			SkillDefinition global = globalSnapshot.get(name);
			if (global != null) {
				log.warn("[SKILL-REGISTER] 项目级 Skill '{}' 覆盖同名全局 Skill: {} -> {}", name, global.source(),
						ResourceScope.PROJECT);
			}
		}
		warnShortDescriptions(merged);
		log.info("[SKILL-REGISTER] 项目级 Skill 加载完成: cwd={} 共 {} 个", cwd, merged.size());
		return Map.copyOf(merged);
	}

	/**
	 * 将 Skill 列表按优先级合并到目标 Map，同名覆盖时打印 WARN 日志。
	 * <p>
	 * 先按 {@link ResourceScope#priority()} 升序排序，再依次 put（后 put 的高优先级覆盖先 put 的低优先级）。
	 * </p>
	 * @param merged 合并目标 Map
	 * @param skills 待合并的 Skill 列表
	 */
	private void mergeSkills(Map<String, SkillDefinition> merged, List<SkillDefinition> skills) {
		skills.stream()
			.sorted(Comparator.comparingInt(skill -> skill.source().priority()))
			.forEach(skill -> putWithOverrideLog(merged, skill));
	}

	/**
	 * 将 Skill 放入合并 Map，若发生同名覆盖则打印 WARN 日志。
	 * @param merged 合并目标 Map
	 * @param skill 待放入的 Skill
	 */
	private void putWithOverrideLog(Map<String, SkillDefinition> merged, SkillDefinition skill) {
		SkillDefinition existing = merged.put(skill.name(), skill);
		if (existing != null) {
			log.warn("[SKILL-REGISTER] Skill '{}' 被覆盖: {} -> {}", skill.name(), existing.source(), skill.source());
		}
	}

	/**
	 * 检测描述过短的 Skill 并打印 WARN。
	 * <p>
	 * 仅在加载阶段（{@link #loadGlobal}/{@link #loadProject} 合并完成后）调用一次，避免查询阶段重复刷屏。 description
	 * 非空已由 {@link SkillDefinition} 紧凑构造器保证，无需 null 判断。
	 * </p>
	 * @param merged 已合并完成的 Skill 映射（仅检查最终胜出者）
	 */
	private void warnShortDescriptions(Map<String, SkillDefinition> merged) {
		for (SkillDefinition skill : merged.values()) {
			if (skill.description().strip().length() < 20) {
				log.warn("[SKILL] skill={} 的描述过短（<20 字符），建议补充触发条件以帮助 LLM 准确判断何时使用", skill.name());
			}
		}
	}

	@Override
	public List<SkillDefinition> listAll(Workspace workspace) {
		Path cwd = workspace == null ? null : workspace.cwd();
		return mergedView(cwd).values().stream().sorted(Comparator.comparing(SkillDefinition::name)).toList();
	}

	@Override
	public Optional<SkillDefinition> findByName(String name, Workspace workspace) {
		if (name == null || name.isBlank()) {
			return Optional.empty();
		}
		Path cwd = workspace == null ? null : workspace.cwd();
		return Optional.ofNullable(mergedView(cwd).get(name));
	}

	@Override
	public boolean contains(String name, Workspace workspace) {
		return findByName(name, workspace).isPresent();
	}

	@Override
	public int size(Workspace workspace) {
		Path cwd = workspace == null ? null : workspace.cwd();
		return mergedView(cwd).size();
	}

	@Override
	public void reload() {
		// ponytail: 非原子两步刷新。先把新全局加载到局部变量——加载期间并发读仍用旧 globalSkills + 旧项目缓存，
		// 保持旧快照自洽；随后清空项目缓存、最后原子替换 globalSkills，缩短"新全局+旧项目"混合视图窗口。
		// reload 是低频手动操作，未引入全局锁；天花板：极端并发下仍可能瞬时混合，可接受。
		Map<String, SkillDefinition> newGlobal = loadGlobal();
		this.projectSkillsByCwd.clear();
		this.globalSkills = newGlobal;
		log.info("[SKILL-REGISTER] reload 完成，共 {} 个 Skill", this.globalSkills.size());
	}

	/**
	 * 兼容开关热切换时清空缓存重扫（项目级 Skill 的外部兼容目录随开关变化）。
	 * <p>
	 * 仅监听 {@link CompatibilityChangedEvent}（由 {@code BusinessConfigHolder} 在
	 * {@code chat.compatibility} 三个开关任一变化时发布），而非旧的整快照事件——避免改 无关配置（compaction/llmHttp
	 * 等）误触发 Skill 重扫。
	 * </p>
	 * @param event 兼容开关变更事件（不关心具体哪个开关，收到即重扫）
	 */
	@EventListener(CompatibilityChangedEvent.class)
	public void onCompatibilityChanged(CompatibilityChangedEvent event) {
		reload();
	}

	// ============ ReloadableContentSource 实现 ============

	@Override
	public String resourceType() {
		return "skill";
	}

	@Override
	public ContentFingerprint fingerprint(Workspace workspace) {
		List<Path> dirs = new ArrayList<>();
		dirs.add(WorkspaceLayout.userSkillsDir());
		if (workspace != null && workspace.cwd() != null) {
			dirs.add(WorkspaceLayout.projectSkillsDir(workspace.cwd()));
			// 外部兼容 skill 目录（Trae/Claude Code），reload 时由 scanner 按开关决定是否读取；感知一并覆盖避免遗漏
			dirs.add(WorkspaceLayout.projectTraeSkillsDir(workspace.cwd()));
			dirs.add(WorkspaceLayout.projectClaudeSkillsDir(workspace.cwd()));
		}
		return ContentFingerprint.aggregate(dirs.stream().map(ContentFingerprintScanner::fingerprint).toList());
	}

	/**
	 * 构建合并视图：项目级覆盖同名全局 Skill，全局快照覆盖同名 MCP Skill。
	 * <p>
	 * 优先级（从低到高 put，后覆盖前）：MCP Skills → 全局快照（内置+用户级）→ 项目级。 覆盖日志已在 {@link #loadProject}
	 * 加载阶段打印，此处不重复打印。
	 * </p>
	 * <p>
	 * ponytail: 项目级非空或 MCP Skills 非空时每次复制新 Map，Skill 数量少（通常 &lt;100）性能可接受； 若未来 Skill
	 * 规模增长，可改为不可变快照+版本号缓存。
	 * </p>
	 * <p>
	 * ponytail: MCP Skills 通过 {@link McpSkillLoader#listAll()} 实时拉取（含 per-server 缓存）， 不存入
	 * {@link #globalSkills} 也不走 {@link #projectSkillsByCwd}， 因为它们是动态来源（server 连接/断开时变化），
	 * 不适合静态注册。MCP Skills 与本地 Skill 同名时被本地覆盖（本地优先级更高）。
	 * </p>
	 * @param cwd 项目工作目录；为 null 时仅返回全局快照 + MCP Skills
	 * @return 合并后的 Skill 视图（只读使用，不应修改）
	 */
	private Map<String, SkillDefinition> mergedView(Path cwd) {
		// 入口快照 volatile globalSkills 引用，保证本次合并视图基于同一份全局快照，
		// 不受 reload 并发替换字段影响（与 projectSkillsOf 的快照策略一致）。
		Map<String, SkillDefinition> globalSnapshot = this.globalSkills;
		Map<String, SkillDefinition> projectSkills = projectSkillsOf(cwd);
		List<SkillDefinition> mcpSkills = mcpSkillLoader.listAll();
		if (projectSkills.isEmpty() && mcpSkills.isEmpty()) {
			return globalSnapshot;
		}
		// 优先级从低到高 put：MCP Skills → 全局快照（内置+用户级）→ 项目级
		Map<String, SkillDefinition> merged = new LinkedHashMap<>();
		// MCP Skills 优先级最低先放
		for (SkillDefinition mcpSkill : mcpSkills) {
			merged.put(mcpSkill.name(), mcpSkill);
		}
		// 全局快照（内置+用户级）覆盖同名 MCP Skill
		merged.putAll(globalSnapshot);
		// 项目级覆盖同名全局快照与 MCP Skill
		merged.putAll(projectSkills);
		return merged;
	}

	/**
	 * 获取指定 cwd 的项目级 Skill（懒加载并缓存到 {@link #projectSkillsByCwd}）。
	 * <p>
	 * 进入 {@code computeIfAbsent} 前先抓取 {@link #globalSkills} 快照传入 {@link #loadProject}，
	 * 保证覆盖检测日志基于 同一份全局快照，不受 reload 并发替换字段的影响。
	 * </p>
	 * @param cwd 项目工作目录；为 null 时返回空 Map
	 * @return 该 cwd 下的项目级 Skill 不可变快照（无则返回空 Map）
	 */
	private Map<String, SkillDefinition> projectSkillsOf(Path cwd) {
		if (cwd == null) {
			return Map.of();
		}
		String key = WorkspaceDirNaming.sanitize(cwd);
		Map<String, SkillDefinition> globalSnapshot = this.globalSkills;
		return projectSkillsByCwd.computeIfAbsent(key, k -> loadProject(cwd, globalSnapshot));
	}

}
