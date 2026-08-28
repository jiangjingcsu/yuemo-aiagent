package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpResourceContent;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpResourceInfo;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolInfo;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolsChanged;
import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import com.yuemo.ai.chat.domain.port.registry.McpRegistry;
import com.yuemo.ai.chat.infrastructure.ai.skill.FrontmatterParser;

import lombok.extern.slf4j.Slf4j;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * MCP Skill 加载器：把 MCP server 暴露的 {@code skill://} URI 资源转换为本地 {@link SkillDefinition}。
 *
 * <p>
 * 对齐 claude-code：MCP server 可通过 {@code resources/list} 暴露 {@code skill://} 资源， 内容为带 YAML
 * frontmatter 的 markdown（与本地 SKILL.md 格式一致）。 本类读取资源内容、解析 frontmatter、构造
 * {@link SkillDefinition}（type=prompt 语义，正文作为 prompt 内容）， 纳入统一的 {@code SkillRegistry}
 * 供 LLM 通过 Skill 工具调用。
 * </p>
 *
 * <p>
 * <b>命名约定</b>：MCP Skill 的 {@code name} 为 {@code mcp__{sanitize(serverName)}__{skillname}}，
 * 与 {@code McpToolInfo.prefixedName} 一致， 避免与本地 Skill 同名冲突，且与 MCP 工具命名风格统一。
 * </p>
 *
 * <p>
 * <b>动态性</b>：MCP Skills 随 server 连接/断开动态变化。 本类通过 {@link EventListener} 监听
 * {@link McpToolsChanged} 事件失效对应 server 的缓存， 下次访问时重新拉取。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["listAll() / findByName(name)"] --> B{"cache 有效?"}
 *     B -- 否 --> C["遍历所有已连接 server"]
 *     C --> D["mcpRegistry.listSkillResources(server)"]
 *     D --> E{"有 skill:// 资源?"}
 *     E -- 是 --> F["mcpRegistry.readResource(server, uri)"]
 *     F --> G["解析 frontmatter + body"]
 *     G --> H["构造 SkillDefinition(name=mcp__server__skill)"]
 *     H --> I["放入 cache[server]"]
 *     E -- 否 --> I
 *     I --> J["合并所有 server 的 skills 返回"]
 *     B -- 是 --> J
 *     K["McpToolsChanged 事件"] --> L["失效 cache[event.serverName]"]
 *     L --> B
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class McpSkillLoader {

	/** frontmatter name 字段名 */
	private static final String FRONTMATTER_NAME_FIELD = "name";

	/** frontmatter description 字段名 */
	private static final String FRONTMATTER_DESCRIPTION_FIELD = "description";

	private final McpRegistry mcpRegistry;

	/**
	 * per-server 缓存：serverName → 该 server 暴露的 MCP Skills 列表。
	 * <p>
	 * 用 {@link ConcurrentHashMap} 支持并发读；写入时整体替换（不可变 List）， 读线程拿到的是某一时刻的快照。 失效通过
	 * {@link #onToolsChanged(McpToolsChanged)} 删除对应 server 的 entry 实现。
	 * </p>
	 */
	private final ConcurrentHashMap<String, List<SkillDefinition>> cache = new ConcurrentHashMap<>();

	public McpSkillLoader(McpRegistry mcpRegistry) {
		this.mcpRegistry = mcpRegistry;
	}

	/**
	 * 列出所有已连接 server 暴露的 MCP Skills（合并所有 server）。
	 * <p>
	 * 遍历 {@link McpRegistry#listServers()} 中所有 server， 懒加载并缓存每个 server 的 MCP Skills。 单个
	 * server 加载失败不阻止其他 server（捕获异常后 warn 跳过）。
	 * </p>
	 * @return 所有 server 的 MCP Skills 列表（无连接 server 或无 skill 资源时返回空列表）
	 */
	public List<SkillDefinition> listAll() {
		List<SkillDefinition> all = new ArrayList<>();
		for (var server : mcpRegistry.listServers()) {
			String serverName = server.name();
			try {
				List<SkillDefinition> skills = cache.computeIfAbsent(serverName, this::loadSkillsForServer);
				all.addAll(skills);
			}
			catch (Exception e) {
				log.warn("[MCP-SKILL] 加载 server={} 的 MCP Skills 失败: {}", serverName, e.getMessage());
			}
		}
		return all;
	}

	/**
	 * 按完整工具名（{@code mcp__server__skillname}）查找单个 MCP Skill。
	 * @param name 完整工具名
	 * @return MCP Skill（存在时），或 {@link Optional#empty()}（不存在时）
	 */
	public Optional<SkillDefinition> findByName(String name) {
		if (name == null || name.isBlank()) {
			return Optional.empty();
		}
		return listAll().stream().filter(s -> name.equals(s.name())).findFirst();
	}

	/**
	 * 监听 {@link McpToolsChanged} 事件，失效对应 server 的 MCP Skills 缓存。
	 * <p>
	 * server 连接/断开/重连/删除时 {@code YuemoMcpClientManager} 发布此事件。 收到后删除该 server 的缓存 entry，下次
	 * {@link #listAll()} 时重新拉取。
	 * </p>
	 * @param event 工具变更事件（携带 serverName）
	 */
	@EventListener
	public void onToolsChanged(McpToolsChanged event) {
		String serverName = event.serverName();
		cache.remove(serverName);
		log.info("[MCP-SKILL] 收到工具变更事件 server={}，已失效 MCP Skills 缓存", serverName);
	}

	/**
	 * 加载指定 server 暴露的所有 MCP Skills。
	 * <p>
	 * 流程：{@link McpRegistry#listSkillResources(String)} 获取 skill:// 资源元信息 → 对每个资源调
	 * {@link McpRegistry#readResource(String, String)} 读取内容 → 解析 frontmatter 构造
	 * {@link SkillDefinition}。
	 * </p>
	 * <p>
	 * 容错：单个资源解析失败跳过（warn 日志），不影响其他资源； server 不暴露 skill:// 资源时返回空列表。
	 * </p>
	 * @param serverName server 名称
	 * @return 该 server 的 MCP Skills 列表（不可变，无 skill 资源时返回空列表）
	 */
	private List<SkillDefinition> loadSkillsForServer(String serverName) {
		List<McpResourceInfo> skillResources = mcpRegistry.listSkillResources(serverName);
		if (skillResources.isEmpty()) {
			return List.of();
		}
		List<SkillDefinition> skills = new ArrayList<>(skillResources.size());
		for (McpResourceInfo resource : skillResources) {
			try {
				Optional<SkillDefinition> skill = readAndParseSkill(serverName, resource);
				skill.ifPresent(skills::add);
			}
			catch (Exception e) {
				log.warn("[MCP-SKILL] 解析 server={} 的 skill 资源失败: uri={}, error={}", serverName, resource.uri(),
						e.getMessage());
			}
		}
		log.info("[MCP-SKILL] server={} 加载 {} 个 MCP Skills（共 {} 个 skill:// 资源）", serverName, skills.size(),
				skillResources.size());
		return List.copyOf(skills);
	}

	/**
	 * 读取单个 skill:// 资源内容并解析为 {@link SkillDefinition}。
	 * @param serverName server 名称
	 * @param resource 资源元信息（uri 以 skill:// 开头）
	 * @return 解析成功返回 {@link SkillDefinition}，资源读取失败或 frontmatter 缺失返回
	 * {@link Optional#empty()}
	 */
	private Optional<SkillDefinition> readAndParseSkill(String serverName, McpResourceInfo resource) {
		Optional<McpResourceContent> contentOpt = mcpRegistry.readResource(serverName, resource.uri());
		if (contentOpt.isEmpty()) {
			log.warn("[MCP-SKILL] 读取资源失败: server={}, uri={}", serverName, resource.uri());
			return Optional.empty();
		}
		String text = contentOpt.get().text();
		if (text == null || text.isBlank()) {
			log.warn("[MCP-SKILL] 资源内容为空: server={}, uri={}", serverName, resource.uri());
			return Optional.empty();
		}
		return parseSkillDefinition(text, serverName);
	}

	/**
	 * 解析带 frontmatter 的 markdown 内容构造 {@link SkillDefinition}。
	 * <p>
	 * frontmatter 解析委托 {@link FrontmatterParser}（与 {@code SkillScanner} 共用）：{@code ---}
	 * 包围的 YAML 块， 提取 {@code name}/{@code description} 字段，剩余部分作为正文 {@code content}。
	 * </p>
	 * <p>
	 * <b>name 处理</b>：frontmatter 中的 {@code name} 字段是原始 skill 名， 构造
	 * {@link SkillDefinition} 时加 {@code mcp__{server}__} 前缀（与
	 * {@code McpToolInfo.prefixedName} 一致）。
	 * </p>
	 * <p>
	 * ponytail: source 设为 {@link ResourceScope#EMBEDDED}， 因为 MCP Skill 无真实文件路径， 行为与内置
	 * Skill 一致（{@code SkillToolExecutor} 对 EMBEDDED 跳过附属文件采样、shell 执行回退 cwd）。
	 * 语义上不准确（EMBEDDED 表示 classpath 资源），但不破坏 {@code SkillToolExecutor} 现有逻辑； 后续可扩展为独立的
	 * {@code ResourceScope.MCP} 值。
	 * </p>
	 * @param content 资源完整内容（含 frontmatter）
	 * @param serverName server 名称（用于生成带前缀的 name）
	 * @return 解析成功返回 {@link SkillDefinition}，frontmatter 缺失或必填字段为空返回
	 * {@link Optional#empty()}
	 */
	private Optional<SkillDefinition> parseSkillDefinition(String content, String serverName) {
		Map<String, Object> frontmatter = FrontmatterParser.parseFrontmatter(content);
		if (frontmatter == null || frontmatter.isEmpty()) {
			log.warn("[MCP-SKILL] 缺少 frontmatter: server={}", serverName);
			return Optional.empty();
		}
		String skillName = (String) frontmatter.get(FRONTMATTER_NAME_FIELD);
		String description = (String) frontmatter.get(FRONTMATTER_DESCRIPTION_FIELD);
		if (skillName == null || skillName.isBlank()) {
			log.warn("[MCP-SKILL] frontmatter 缺少 name 字段: server={}", serverName);
			return Optional.empty();
		}
		if (description == null || description.isBlank()) {
			log.warn("[MCP-SKILL] frontmatter 缺少 description 字段: server={}, skill={}", serverName, skillName);
			return Optional.empty();
		}
		String body = FrontmatterParser.extractBody(content);
		String prefixedName = McpToolInfo.prefixedName(serverName, skillName);
		return Optional.of(SkillDefinition.of(prefixedName, description, null, ResourceScope.EMBEDDED,
				ConfigSource.YUEMO, List.of(), List.of(), body));
	}

	/**
	 * 暴露当前缓存内容供测试断言（package-private）。
	 * @return 当前缓存快照（serverName → MCP Skills 列表）
	 */
	Map<String, List<SkillDefinition>> cacheSnapshot() {
		return new LinkedHashMap<>(cache);
	}

}
