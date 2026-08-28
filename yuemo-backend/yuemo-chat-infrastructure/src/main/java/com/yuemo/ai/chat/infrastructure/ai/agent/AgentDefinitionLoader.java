package com.yuemo.ai.chat.infrastructure.ai.agent;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import com.yuemo.ai.chat.domain.enums.AgentMode;
import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ExternalTool;
import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.configuration.PermissionRule;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;

/**
 * Agent 定义加载器（三层加载：内置 classpath + 用户级 + 项目级）。
 * <p>
 * 从 .md 文件解析 YAML frontmatter + Markdown body 为 {@link AgentDefinition}，供
 * {@link YuemoAgentRegistryAdapter} 合并管理优先级。三层来源各对应一个加载方法，失败策略不同：
 * </p>
 * <ul>
 * <li>{@link #loadBuiltin()} - classpath:/agents/*.md，fail-fast（解析失败抛异常阻止启动）</li>
 * <li>{@link #loadUser()} - {@link WorkspaceLayout#agentsDir()}，fail-fast</li>
 * <li>{@link #loadProject(Path)} - {@link WorkspaceLayout#projectAgentsDir(Path)}，容错跳过错误文件</li>
 * </ul>
 * <p>
 * 文件格式：
 * </p>
 * <pre>
 * ---
 * name: coder                     # 必填，内部名称（注册 key，用于配置引用），缺省时回退到文件名
 * displayName: TRAE Code          # 可选，UI 显示名称（为空时前端回退显示 name）
 * avatar: "💻"                    # 可选，头像 emoji（为空时前端使用默认图标）
 * description: 编码助手            # 必填
 * model: openai-compatible:xxx   # 可选
 * mode: primary                   # 可选，默认 all
 * maxSteps: 50                    # 可选，默认 50
 * hidden: false                   # 可选，默认 false
 * temperature: 0.7                # 可选
 * topP: 0.9                       # 可选
 * color: "#ff0000"                # 可选
 * permissions:                    # 可选，默认空列表
 *   - permission: Read
 *     pattern: "*"
 *     effect: allow
 * ---
 * body 作为 systemPrompt（空则用默认值）
 * </pre>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["调用方"] --> B{"加载层级?"}
 *     B -->|内置| C["loadBuiltin: classpath:/agents/*.md"]
 *     B -->|用户级| D["loadUser: ~/.yuemoagent/agents/"]
 *     B -->|项目级| E["loadProject: <cwd>/.yuemoagent/agents/"]
 *     C --> F["解析每个 .md 文件"]
 *     D --> F
 *     E --> F
 *     F --> G{"解析成功?"}
 *     G -->|是| H["构造 AgentDefinition"]
 *     G -->|否 - 内置/用户级| I["抛 IllegalStateException（fail-fast）"]
 *     G -->|否 - 项目级| J["记录 warn 跳过"]
 *     H --> K["返回不可变列表"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class AgentDefinitionLoader {

	private static final String FRONTMATTER_DELIMITER = "---";

	private static final String MARKDOWN_EXTENSION = ".md";

	/** 默认 system prompt（body 为空时使用） */
	private static final String DEFAULT_SYSTEM_PROMPT = "你是一个助手。";

	/** classpath 内置 Agent 资源路径模式 */
	private static final String BUILTIN_RESOURCE_PATTERN = "classpath*:/agents/*.md";

	/** frontmatter 字段名 */
	private static final String FIELD_NAME = "name";

	private static final String FIELD_DISPLAY_NAME = "displayName";

	private static final String FIELD_AVATAR = "avatar";

	private static final String FIELD_DESCRIPTION = "description";

	private static final String FIELD_MODEL = "model";

	private static final String FIELD_MODE = "mode";

	private static final String FIELD_MAX_STEPS = "maxSteps";

	private static final String FIELD_HIDDEN = "hidden";

	private static final String FIELD_TEMPERATURE = "temperature";

	private static final String FIELD_TOP_P = "topP";

	private static final String FIELD_COLOR = "color";

	private static final String FIELD_PERMISSIONS = "permissions";

	private static final String FIELD_PERMISSION = "permission";

	private static final String FIELD_PATTERN = "pattern";

	private static final String FIELD_EFFECT = "effect";

	private final ResourcePatternResolver resourceResolver;

	/**
	 * 业务配置端口：用于读取 Agent 默认最大步数（agents.defaultMaxSteps）。
	 * <p>
	 * agents 段由 BusinessConfigHolder 启动时快速失败保证非 null。
	 * </p>
	 */
	private final BusinessConfigPort businessConfigPort;

	/**
	 * 构造加载器，内部创建 {@link PathMatchingResourcePatternResolver} 用于扫描 classpath 资源。
	 * @param businessConfigPort 业务配置端口，用于读取 Agent 默认最大步数
	 */
	public AgentDefinitionLoader(BusinessConfigPort businessConfigPort) {
		this.resourceResolver = new PathMatchingResourcePatternResolver();
		this.businessConfigPort = businessConfigPort;
	}

	/**
	 * 解析 Agent 默认最大步数。
	 * <p>
	 * 从 {@code BusinessConfigPort.current().agents().defaultMaxSteps()} 读取， 由
	 * BusinessConfigHolder 启动时快速失败保证非 null。
	 * </p>
	 */
	private int resolveDefaultMaxSteps() {
		return businessConfigPort.current().agents().defaultMaxSteps();
	}

	/**
	 * 加载内置 Agent（classpath:/agents/*.md）。
	 * <p>
	 * fail-fast：单个资源读取或解析失败抛 {@link IllegalStateException}，阻止启动。
	 * </p>
	 * @return 不可变列表（资源扫描结果为空时返回空列表），scope 固定为 {@link ResourceScope#EMBEDDED}
	 */
	public List<AgentDefinition> loadBuiltin() {
		Resource[] resources;
		try {
			resources = resourceResolver.getResources(BUILTIN_RESOURCE_PATTERN);
		}
		catch (IOException e) {
			throw new IllegalStateException("扫描内置 Agent 资源失败: " + BUILTIN_RESOURCE_PATTERN, e);
		}
		List<AgentDefinition> agents = new ArrayList<>();
		for (Resource resource : resources) {
			String fileName = resource.getFilename();
			if (fileName == null || !fileName.endsWith(MARKDOWN_EXTENSION)) {
				continue;
			}
			String content;
			try (InputStream in = resource.getInputStream()) {
				content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
			}
			catch (IOException e) {
				throw new IllegalStateException("读取内置 Agent 资源失败: " + resource.getDescription(), e);
			}
			String id = fileName.substring(0, fileName.length() - MARKDOWN_EXTENSION.length());
			agents.add(parseContent(content, id, "内置", ResourceScope.EMBEDDED, ConfigSource.YUEMO));
		}
		return List.copyOf(agents);
	}

	/**
	 * 加载用户级 Agent（{@link WorkspaceLayout#agentsDir()}）。
	 * <p>
	 * 目录不存在时打印日志并返回空列表（用户手动维护的配置目录,不主动创建）; 单个文件解析失败抛 {@link IllegalStateException}
	 * (fail-fast)。
	 * </p>
	 * @return 不可变列表，scope 固定为 {@link ResourceScope#GLOBAL}
	 */
	public List<AgentDefinition> loadUser() {
		return loadFromDir(WorkspaceLayout.agentsDir(), true, "用户级", ResourceScope.GLOBAL, ConfigSource.YUEMO);
	}

	/**
	 * 加载项目级 Agent（{@link WorkspaceLayout#projectAgentsDir(Path)} + 外部兼容 agents 目录）。
	 * <p>
	 * 目录不存在时打印日志并返回空列表（用户手动维护的配置目录,不主动创建）; 单个文件解析失败记录 warn 跳过，不影响其他文件。
	 * </p>
	 * <p>
	 * 外部兼容目录按工具开关独立控制：{@code .trae/agents/} 受 {@code chat.compatibility.trae} 控制、
	 * {@code .claude/agents/} 受 {@code chat.compatibility.claudeCode} 控制（默认全关），加载结果排在
	 * yuemo 项目级之前——同名时由 Registry 按放入顺序覆盖， yuemo 项目级胜出 （优先级链：builtin &lt; yuemo全局 &lt; 外部
	 * &lt; yuemo项目级）。
	 * </p>
	 * @param cwd 项目工作目录
	 * @return 不可变列表（目录不存在时返回空列表），scope 固定为 {@link ResourceScope#PROJECT}
	 */
	public List<AgentDefinition> loadProject(Path cwd) {
		List<AgentDefinition> yuemoProject = loadFromDir(WorkspaceLayout.projectAgentsDir(cwd), false, "项目级",
				ResourceScope.PROJECT, ConfigSource.YUEMO);
		List<AgentDefinition> merged = new ArrayList<>();
		if (compatibilityEnabled(ExternalTool.TRAE)) {
			merged.addAll(loadFromDir(WorkspaceLayout.projectTraeAgentsDir(cwd), false, "Trae", ResourceScope.PROJECT,
					ConfigSource.TRAE));
		}
		if (compatibilityEnabled(ExternalTool.CLAUDE_CODE)) {
			merged.addAll(loadFromDir(WorkspaceLayout.projectClaudeAgentsDir(cwd), false, "Claude Code",
					ResourceScope.PROJECT, ConfigSource.CLAUDE_CODE));
		}
		merged.addAll(yuemoProject);
		return List.copyOf(merged);
	}

	/**
	 * 指定外部工具的兼容开关是否开启（{@code chat.compatibility.<tool>}，缺省视为关闭）。
	 */
	private boolean compatibilityEnabled(ExternalTool tool) {
		var compatibility = businessConfigPort.current().chat().compatibility();
		return compatibility != null && compatibility.isEnabled(tool);
	}

	/**
	 * 从指定目录加载所有 .md Agent 配置。
	 * @param dir Agent 配置目录
	 * @param failFast true=解析失败抛异常（内置/用户级）；false=跳过错误文件（项目级/外部）
	 * @param sourceLabel 日志/异常标签
	 * @param scope 资源来源层级
	 * @param configSource 来源工具标识
	 * @return 不可变列表（目录不存在时返回空列表）
	 */
	private List<AgentDefinition> loadFromDir(Path dir, boolean failFast, String sourceLabel, ResourceScope scope,
			ConfigSource configSource) {
		if (!Files.exists(dir) || !Files.isDirectory(dir)) {
			log.info("{} Agent 配置目录不存在,跳过加载: {}", sourceLabel, dir);
			return List.of();
		}
		List<AgentDefinition> agents = new ArrayList<>();
		try (var paths = Files.list(dir)) {
			List<Path> sortedFiles = paths.filter(p -> p.toString().toLowerCase().endsWith(MARKDOWN_EXTENSION))
				.sorted()
				.toList();
			for (Path file : sortedFiles) {
				String fileName = file.getFileName().toString();
				String id = fileName.substring(0, fileName.length() - MARKDOWN_EXTENSION.length());
				try {
					String content = Files.readString(file);
					agents.add(parseContent(content, id, sourceLabel, scope, configSource));
				}
				catch (Exception e) {
					if (failFast) {
						throw new IllegalStateException("解析 " + sourceLabel + " Agent 配置失败: " + file, e);
					}
					log.warn("跳过解析失败的 {} Agent 配置文件: {} - {}", sourceLabel, file, e.getMessage());
				}
			}
		}
		catch (IOException e) {
			if (failFast) {
				throw new IllegalStateException("读取 " + sourceLabel + " Agent 目录失败: " + dir, e);
			}
			log.warn("读取 {} Agent 目录失败: {} - {}", sourceLabel, dir, e.getMessage());
		}
		return List.copyOf(agents);
	}

	/**
	 * 解析 .md 内容为 {@link AgentDefinition}。
	 * <p>
	 * 外部格式（.trae/.claude agents）的 {@code tools}/{@code model} 等 yuemo 无对应机制的 frontmatter
	 * 字段自动忽略（解析仅取 yuemo 认识的字段）。 ponytail: 不读外部格式的 tools/model，如需支持再扩展。
	 * </p>
	 * @param content 文件全文
	 * @param id 默认 id（从文件名提取，name 为空时回退到此值）
	 * @param sourceLabel 日志/异常标签
	 * @param scope 资源来源层级
	 * @param configSource 来源工具标识
	 * @return Agent 定义实例
	 */
	private AgentDefinition parseContent(String content, String id, String sourceLabel, ResourceScope scope,
			ConfigSource configSource) {
		String[] parts = splitFrontmatter(content);
		if (parts == null) {
			throw new IllegalStateException(sourceLabel + " Agent 缺少 frontmatter（--- ... ---）: id=" + id);
		}
		Map<String, Object> map = new Yaml().load(parts[0]);
		if (map == null) {
			map = Map.of();
		}

		String name = asString(map.get(FIELD_NAME));
		if (name == null || name.isBlank()) {
			name = id;
		}
		String displayName = asString(map.get(FIELD_DISPLAY_NAME));
		String avatar = asString(map.get(FIELD_AVATAR));
		String description = asString(map.get(FIELD_DESCRIPTION));
		if (description == null || description.isBlank()) {
			throw new IllegalArgumentException(sourceLabel + " Agent description 必填: id=" + id);
		}
		String systemPrompt = parts[1].strip();
		if (systemPrompt.isBlank()) {
			systemPrompt = DEFAULT_SYSTEM_PROMPT;
		}

		String modelStr = asString(map.get(FIELD_MODEL));
		// model 字段为纯模型名（不含 provider），运行时跨 provider 查找；为空表示继承主聊天模型
		String model = (modelStr != null && !modelStr.isBlank()) ? modelStr.trim() : null;

		String modeStr = asString(map.get(FIELD_MODE));
		AgentMode mode = (modeStr != null && !modeStr.isBlank()) ? AgentMode.fromCode(modeStr) : AgentMode.ALL;

		// maxSteps 字段缺失时回退到配置端口 agents.defaultMaxSteps（由 BusinessConfigHolder 保证非 null）
		int defaultMaxSteps = resolveDefaultMaxSteps();
		int maxSteps = asInt(map.get(FIELD_MAX_STEPS), defaultMaxSteps);
		boolean hidden = asBoolean(map.get(FIELD_HIDDEN), false);
		Double temperature = asDouble(map.get(FIELD_TEMPERATURE));
		Double topP = asDouble(map.get(FIELD_TOP_P));
		String color = asString(map.get(FIELD_COLOR));
		List<PermissionRule> permissions = asPermissionRules(map.get(FIELD_PERMISSIONS));

		return new AgentDefinition(id, name, displayName, avatar, description, systemPrompt, permissions, maxSteps,
				mode, hidden, model, temperature, topP, null, null, color, Map.of(), scope, configSource);
	}

	/**
	 * 将内容切分为 frontmatter 和 body，返回 [frontmatter, body]；无 frontmatter 返回 null。
	 * <p>
	 * 按 {@code ---} 行定位前后分界，保留 frontmatter 之间及 body 的全部内容（含换行）。
	 * </p>
	 */
	private String[] splitFrontmatter(String content) {
		String[] lines = content.split("\n", -1);
		if (lines.length < 2 || !FRONTMATTER_DELIMITER.equals(lines[0].trim())) {
			return null;
		}
		int endLine = -1;
		for (int i = 1; i < lines.length; i++) {
			if (FRONTMATTER_DELIMITER.equals(lines[i].trim())) {
				endLine = i;
				break;
			}
		}
		if (endLine < 0) {
			return null;
		}
		StringBuilder frontmatter = new StringBuilder();
		for (int i = 1; i < endLine; i++) {
			frontmatter.append(lines[i]).append('\n');
		}
		StringBuilder body = new StringBuilder();
		for (int i = endLine + 1; i < lines.length; i++) {
			body.append(lines[i]).append('\n');
		}
		return new String[] { frontmatter.toString(), body.toString() };
	}

	private String asString(Object value) {
		return value == null ? null : value.toString();
	}

	private int asInt(Object value, int defaultValue) {
		if (value == null) {
			return defaultValue;
		}
		if (value instanceof Number n) {
			return n.intValue();
		}
		return Integer.parseInt(value.toString());
	}

	private boolean asBoolean(Object value, boolean defaultValue) {
		if (value == null) {
			return defaultValue;
		}
		if (value instanceof Boolean b) {
			return b;
		}
		return Boolean.parseBoolean(value.toString());
	}

	private Double asDouble(Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof Number n) {
			return n.doubleValue();
		}
		return Double.parseDouble(value.toString());
	}

	/**
	 * 解析 permissions 列表为 {@link PermissionRule} 列表。
	 * <p>
	 * 期望格式：
	 * </p>
	 * <pre>
	 * permissions:
	 *   - permission: Read
	 *     pattern: "*"
	 *     effect: allow
	 * </pre>
	 * @param value frontmatter 中的 permissions 字段值
	 * @return 不可变的权限规则列表（value 为 null 时返回空列表）
	 */
	private List<PermissionRule> asPermissionRules(Object value) {
		if (value == null) {
			return List.of();
		}
		if (!(value instanceof List<?> list)) {
			throw new IllegalArgumentException("permissions 应为列表，实际类型: " + value.getClass());
		}
		List<PermissionRule> rules = new ArrayList<>();
		for (Object item : list) {
			if (!(item instanceof Map<?, ?> entry)) {
				throw new IllegalArgumentException("permissions 规则应为 map，实际类型: " + item.getClass());
			}
			String permission = asString(entry.get(FIELD_PERMISSION));
			String pattern = asString(entry.get(FIELD_PATTERN));
			String effectStr = asString(entry.get(FIELD_EFFECT));
			if (permission == null || permission.isBlank()) {
				throw new IllegalArgumentException("permissions 规则缺少 permission 字段");
			}
			if (pattern == null || pattern.isBlank()) {
				throw new IllegalArgumentException("permissions 规则缺少 pattern 字段");
			}
			if (effectStr == null || effectStr.isBlank()) {
				throw new IllegalArgumentException("permissions 规则缺少 effect 字段");
			}
			rules.add(new PermissionRule(permission, pattern, PermissionEffect.fromCode(effectStr)));
		}
		return List.copyOf(rules);
	}

}
