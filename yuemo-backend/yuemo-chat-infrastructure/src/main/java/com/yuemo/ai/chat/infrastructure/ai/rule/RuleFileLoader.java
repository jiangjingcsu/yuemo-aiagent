package com.yuemo.ai.chat.infrastructure.ai.rule;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ExternalTool;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprint;
import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprintScanner;
import com.yuemo.ai.chat.domain.model.configuration.CompatibilityChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.RuleDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ReloadableContentSource;
import com.yuemo.ai.chat.domain.port.gateway.RuleFileProvider;
import com.yuemo.ai.chat.infrastructure.ai.skill.FrontmatterParser;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceDirNaming;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;

/**
 * 规则文件加载器，实现 {@link RuleFileProvider} 端口。
 * <p>
 * 会话发消息时由上下文组装器调用，加载全局级 + 项目级规则目录下的 {@code *.md} 文件， 生成 {@link RuleDefinition}
 * 列表返回。对齐 AgentDefinitionLoader / SkillScanner 的 Loader 模式：两个加载方法对应两层来源。
 * </p>
 *
 * <p>
 * <b>两层来源</b>（Rules 无内置来源，对齐 Agents/Skills 但少一层）：
 * <ol>
 * <li>{@link #loadGlobal()} - 全局级：{@code ~/.yuemoagent/rules/*.md}（全局规则目录）。 启动时加载到 volatile 全局
 * 快照，所有 workspace 共享</li>
 * <li>{@link #loadProject(Path)} - 项目级：{@code <cwd>/.yuemoagent/rules/*.md}（项目规则目录）+ 外部兼容规则（见下）。
 * 按 cwd 懒加载并缓存</li>
 * </ol>
 * </p>
 *
 * <p>
 * <b>外部工具规则兼容读取</b>（受 {@code chat.compatibility.trae}/{@code chat.compatibility.claudeCode}
 * 两开关独立控制，默认全关）：
 * <ul>
 * <li>Trae：{@code <cwd>/.trae/rules/}，walk 限深 3 层子目录（对齐 trae 官方上限）</li>
 * <li>Claude Code：{@code <cwd>/.claude/rules/}，平铺不递归</li>
 * </ul>
 * 外部规则的 frontmatter（{@code description} 与匹配字段）被剥离并转为单行「适用条件」头注置于 body 前，
 * 匹配字段按工具区分（Trae 读 {@code globs}，Claude Code 读 {@code paths}），
 * {@code alwaysApply} 丢弃（已全量注入，无需单独判定）；无 frontmatter 或解析失败时按纯 markdown 降级加载。
 * 外部规则与 yuemo 项目级规则全部叠加保留（同名不覆盖）。
 * </p>
 *
 * <p>
 * <b>Yuemo.md 不在本 Loader 范围</b>：Yuemo.md 是项目根规则文件（参考 Claude Code 的 CLAUDE.md）， 独立于
 * {@code rules/*.md} 目录规则，由 {@link YuemoMdLoader} 单独加载、{@code YuemoMdSectionProvider} 单独拼装为
 * {@link com.yuemo.ai.chat.domain.enums.SectionKey#YUEMO_MD} 段。
 * </p>
 *
 * <p>
 * <b>同名规则全部叠加保留</b>（不覆盖）：全局与项目级规则文件全部保留为独立条目， name 不保证唯一。与 Agents/Skills
 * 的"项目级覆盖全局同名"语义不同——规则是文本叠加，同名也作为独立规则各自生效。
 * </p>
 *
 * <p>
 * <b>双层缓存</b>（对齐 Agents/Skills）：
 * <ul>
 * <li>{@link #globalRules}：volatile 全局快照（不可变 List），启动时一次写入，reload 时原子替换</li>
 * <li>{@link #projectRulesByCwd}：{@link ConcurrentHashMap} 项目级缓存，按 {@link WorkspaceDirNaming#sanitize(Path)}
 * 懒加载，空结果也缓存（避免重复扫描空目录）</li>
 * </ul>
 * </p>
 *
 * <p>
 * <b>reload</b>：手动全量刷新 + 监听 {@link CompatibilityChangedEvent}（兼容开关热切换时清缓存重扫）。
	 * 先加载新全局到局部变量，再清空项目级缓存，最后原子替换全局快照（对齐 Skills 的两步刷新）。
	 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["构造时"] --> B["loadGlobal: ~/.yuemoagent/rules/*.md"]
 *     B --> C["volatile globalRules 替换"]
 *     D["listRules(workspace)"] --> E{"workspace 为 null?"}
 *     E -->|是| F["返回 globalRules"]
 *     E -->|否| G["computeIfAbsent 懒加载项目级"]
 *     G --> H["loadProject: cwd/.yuemoagent/rules/*.md"]
 *     H --> H2{"trae 开关开启?"}
 *     H2 -->|是| H3["扫描 .trae/rules（限深3）"]
 *     H2 -->|否| H4["跳过 Trae"]
 *     H --> H5{"claudeCode 开关开启?"}
 *     H5 -->|是| H6["扫描 .claude/rules"]
 *     H5 -->|否| H7["跳过 Claude"]
 *     H3 --> I["合并 globalRules + 项目级叠加"]
 *     H4 --> I
 *     H6 --> I
 *     H7 --> I
 *     I --> J["返回合并列表"]
 *     K["reload()/开关切换事件"] --> L["局部加载新全局"]
 *     L --> M["清空项目缓存"]
 *     M --> N["原子替换 globalRules"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class RuleFileLoader implements RuleFileProvider, ReloadableContentSource {

	/** Markdown 文件扩展名 */
	private static final String MARKDOWN_EXTENSION = ".md";

	/** frontmatter 起始/结束标记（与 {@link FrontmatterParser} 对齐） */
	private static final String FRONTMATTER_DELIMITER = "---";

	/** Trae 规则目录最大嵌套深度（对齐 trae 官方 3 层子目录上限） */
	private static final int TRAE_RULES_MAX_DEPTH = 3;

	/** 外部规则 frontmatter 字段名：适用描述 */
	private static final String FIELD_DESCRIPTION = "description";

	/** Trae 规则 frontmatter 匹配字段名（官方字段） */
	private static final String FIELD_TRAE_GLOBS = "globs";

	/** Claude Code 规则 frontmatter 匹配字段名（claude-code 源码 init.ts/hooks.ts 确认，非 globs） */
	private static final String FIELD_CLAUDE_PATHS = "paths";

	/** 头注中的来源标签（ConfigSource → 展示名） */
	private static String sourceLabel(ConfigSource configSource) {
		return switch (configSource) {
			case TRAE -> "Trae";
			case CLAUDE_CODE -> "Claude Code";
			case CODEX -> "Codex";
			case YUEMO -> "Yuemo";
		};
	}

	/**
	 * 业务配置端口：读取兼容开关
	 * {@code chat.compatibility.trae}/{@code chat.compatibility.claudeCode}。
	 */
	private final BusinessConfigPort businessConfigPort;

	/**
	 * 全局规则快照，volatile 保证可见性，指向不可变 List。
	 * <p>
	 * 启动时一次写入后只读，reload 时原子替换。来源为 {@code ~/.yuemoagent/rules/*.md}。 Rules 无内置来源，
	 * 全局快照仅含用户级全局规则目录下的文件。
	 * </p>
	 */
	private volatile List<RuleDefinition> globalRules;

	/**
	 * 项目级规则缓存：{@link WorkspaceDirNaming#sanitize(Path)} -> 项目级规则不可变 List。
	 * <p>
	 * ponytail: 空结果也缓存以避免每次查询都重新扫描目录；项目级规则文件变更可通过 {@link #reload()} 刷新。
	 * </p>
	 */
	private final ConcurrentHashMap<String, List<RuleDefinition>> projectRulesByCwd = new ConcurrentHashMap<>();

	/**
	 * 构造时加载全局规则，合并为不可变快照。
	 * @param businessConfigPort 业务配置端口（读取兼容开关）
	 */
	public RuleFileLoader(BusinessConfigPort businessConfigPort) {
		this.businessConfigPort = businessConfigPort;
		this.globalRules = loadGlobal();
		log.info("[RULE-LOADER] 全局规则加载完成，共 {} 个规则文件", this.globalRules.size());
	}

	/**
	 * 指定外部工具的兼容开关是否开启（{@code chat.compatibility.<tool>}，缺省视为关闭）。
	 */
	private boolean compatibilityEnabled(ExternalTool tool) {
		var compatibility = businessConfigPort.current().chat().compatibility();
		return compatibility != null && compatibility.isEnabled(tool);
	}

	/**
	 * 加载全局规则目录（{@code ~/.yuemoagent/rules/*.md}）。
	 * <p>
	 * 目录不存在时打印日志并返回空列表（用户手动维护的配置目录,不主动创建）; 单个文件读取失败记录 warn 跳过。
	 * </p>
	 * @return 不可变规则定义列表（无规则时返回空列表）
	 */
	private List<RuleDefinition> loadGlobal() {
		return loadFromDir(WorkspaceLayout.rulesDir(), ResourceScope.GLOBAL, ConfigSource.YUEMO);
	}

	/**
	 * 加载项目级规则（{@code <cwd>/.yuemoagent/rules/*.md} + 外部兼容规则）。
	 * <p>
	 * 外部兼容规则（{@code .trae/rules/}、{@code .claude/rules/}）受兼容开关控制， 开启时排在 yuemo
	 * 项目级规则之前（叠加语义无覆盖，顺序仅影响展示稳定性）。
	 * </p>
	 * @param cwd 项目工作目录
	 * @return 不可变规则定义列表（无规则时返回空列表）
	 */
	private List<RuleDefinition> loadProject(Path cwd) {
		List<RuleDefinition> merged = new ArrayList<>();
		if (compatibilityEnabled(ExternalTool.TRAE)) {
			merged.addAll(loadTraeRules(cwd));
		}
		if (compatibilityEnabled(ExternalTool.CLAUDE_CODE)) {
			merged.addAll(loadClaudeRules(cwd));
		}
		merged.addAll(loadFromDir(WorkspaceLayout.projectRulesDir(cwd), ResourceScope.PROJECT, ConfigSource.YUEMO));
		return List.copyOf(merged);
	}

	/**
	 * 加载 Trae 项目规则（{@code <cwd>/.trae/rules/}，walk 限深 {@link #TRAE_RULES_MAX_DEPTH}
	 * 层子目录）。
	 * <p>
	 * 目录不存在时静默跳过（与项目级加载容错一致）。规则是叠加语义，嵌套子目录同名文件各自独立生效。
	 * </p>
	 */
	private List<RuleDefinition> loadTraeRules(Path cwd) {
		Path dir = WorkspaceLayout.projectTraeRulesDir(cwd);
		if (!Files.isDirectory(dir)) {
			log.info("Trae 规则目录不存在,跳过加载: {}", dir);
			return List.of();
		}
		List<Path> files = new ArrayList<>();
		try (Stream<Path> paths = Files.walk(dir, TRAE_RULES_MAX_DEPTH)) {
			paths.filter(Files::isRegularFile)
				.filter(p -> p.getFileName().toString().toLowerCase().endsWith(MARKDOWN_EXTENSION))
				.sorted()
				.forEach(files::add);
		}
		catch (IOException e) {
			log.warn("扫描 Trae 规则目录失败: {} - {}", dir, e.getMessage());
			return List.of();
		}
		return loadExternalRuleFiles(files, ConfigSource.TRAE);
	}

	/**
	 * 加载 Claude Code 项目规则（{@code <cwd>/.claude/rules/}，平铺不递归）。
	 */
	private List<RuleDefinition> loadClaudeRules(Path cwd) {
		Path dir = WorkspaceLayout.projectClaudeRulesDir(cwd);
		if (!Files.isDirectory(dir)) {
			log.info("Claude Code 规则目录不存在,跳过加载: {}", dir);
			return List.of();
		}
		return loadExternalRuleFiles(listMdFiles(dir), ConfigSource.CLAUDE_CODE);
	}

	/**
	 * 加载外部规则文件列表：剥离 frontmatter 并生成「适用条件」头注。
	 * <p>
	 * 单个文件读取/解析失败按纯 markdown 降级或跳过，不阻断整体加载。
	 * </p>
	 */
	private List<RuleDefinition> loadExternalRuleFiles(List<Path> files, ConfigSource configSource) {
		List<RuleDefinition> rules = new ArrayList<>();
		for (Path file : files) {
			String content = readFile(file);
			if (content == null) {
				continue;
			}
			String name = stripExtension(file.getFileName().toString());
			rules.add(RuleDefinition.of(ResourceScope.PROJECT, name, stripFrontmatterWithHeader(content, configSource),
					configSource, file.toAbsolutePath().normalize()));
		}
		if (!rules.isEmpty()) {
			log.info("[RULE-LOADER] 加载 {} 外部规则 {} 个", sourceLabel(configSource), rules.size());
		}
		return List.copyOf(rules);
	}

	/**
	 * 剥离外部规则的 frontmatter，将 {@code description} 与匹配字段转为单行「适用条件」头注置于 body 前。
	 * <p>
	 * 匹配字段按工具区分：Trae 读 {@code globs}（官方字段），Claude Code 读 {@code paths}（claude-code 源码确认）。
	 * 头注格式：{@code <!-- 来源：Trae | 适用条件：描述=xxx；匹配=*.tsx -->}（单行 HTML 注释，不干扰 markdown 渲染）。无
	 * frontmatter 或解析失败时按纯 markdown 降级加载（仅保留来源头注，warn 日志）。
	 * </p>
	 * @param content 规则文件原始内容
	 * @param configSource 来源工具标识
	 * @return 剥离后的规则正文（带适用条件头注）
	 */
	private String stripFrontmatterWithHeader(String content, ConfigSource configSource) {
		// 无 frontmatter：纯 markdown 规则，直接返回原文（无需来源头注）
		if (!content.startsWith(FRONTMATTER_DELIMITER)) {
			return content;
		}
		Map<String, Object> frontmatter = FrontmatterParser.parseFrontmatter(content);
		String body = FrontmatterParser.extractBody(content);
		if (frontmatter == null) {
			// frontmatter 存在但 YAML 解析失败（如 globs 值未加引号）：降级为纯正文，仅保留来源头注，
			// 避免规则内容残留 frontmatter 原文；description/globs 条件丢失由容错接受
			return "<!-- 来源：" + sourceLabel(configSource) + " -->\n" + body;
		}
		String matchField = configSource == ConfigSource.TRAE ? FIELD_TRAE_GLOBS : FIELD_CLAUDE_PATHS;
		StringBuilder conditions = new StringBuilder();
		Object description = frontmatter.get(FIELD_DESCRIPTION);
		if (description != null && !description.toString().isBlank()) {
			conditions.append("描述=").append(description.toString().trim());
		}
		Object globs = frontmatter.get(matchField);
		if (globs != null && !globs.toString().isBlank()) {
			if (!conditions.isEmpty()) {
				conditions.append("；");
			}
			conditions.append("匹配=").append(globs.toString().trim());
		}
		String header = "<!-- 来源：" + sourceLabel(configSource);
		if (!conditions.isEmpty()) {
			header += " | 适用条件：" + conditions;
		}
		header += " -->";
		return header + "\n" + body;
	}

	/**
	 * 扫描规则目录下所有 .md 文件并生成 RuleDefinition 列表。
	 * @param dir 规则目录
	 * @param scope 来源层级（全局级 / 项目级）
	 * @param configSource 来源工具标识
	 * @return 不可变规则定义列表（目录不存在或读取失败时返回空列表）
	 */
	private List<RuleDefinition> loadFromDir(Path dir, ResourceScope scope, ConfigSource configSource) {
		if (!Files.isDirectory(dir)) {
			log.info("{} 规则目录不存在,跳过加载: {}", scope, dir);
			return List.of();
		}
		List<RuleDefinition> rules = new ArrayList<>();
		for (Path file : listMdFiles(dir)) {
			String name = stripExtension(file.getFileName().toString());
			rules.add(RuleDefinition.of(scope, name, readFile(file), configSource, file.toAbsolutePath().normalize()));
		}
		return List.copyOf(rules);
	}

	@Override
	public List<RuleDefinition> listRules(Workspace workspace) {
		// 无 workspace 仅返回全局快照（rules 全局层对所有 workspace 共享）
		if (workspace == null) {
			return globalRules;
		}
		Path cwd = workspace.cwd();
		String key = WorkspaceDirNaming.sanitize(cwd);
		List<RuleDefinition> projectRules = projectRulesByCwd.computeIfAbsent(key, k -> loadProject(cwd));
		// 全部叠加保留（不覆盖）：全局 + 项目级各自独立条目
		List<RuleDefinition> merged = new ArrayList<>(globalRules);
		merged.addAll(projectRules);
		return List.copyOf(merged);
	}

	@Override
	public void reload() {
		// ponytail: 非原子两步刷新（对齐 Skills）。先把新全局加载到局部变量——加载期间并发读仍用旧 globalRules + 旧项目缓存，
		// 保持旧快照自洽；随后清空项目缓存、最后原子替换 globalRules，缩短"新全局+旧项目"混合视图窗口。
		// reload 是低频手动操作，未引入全局锁；天花板：极端并发下仍可能瞬时混合，可接受。
		List<RuleDefinition> newGlobal = loadGlobal();
		this.projectRulesByCwd.clear();
		this.globalRules = newGlobal;
		log.info("[RULE-LOADER] reload 完成，共 {} 个全局规则文件", this.globalRules.size());
	}

	/**
	 * 兼容开关热切换时清空缓存重扫（对齐 YuemoMcpClientManager 的事件监听模式）。
	 * <p>
	 * 仅监听 {@link CompatibilityChangedEvent}（三个外部兼容开关任一变化时发布），而非旧的整快照事件——避免改
	 * 无关配置误触发规则目录重扫。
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
		return "rule";
	}

	@Override
	public ContentFingerprint fingerprint(Workspace workspace) {
		List<Path> dirs = new ArrayList<>();
		dirs.add(WorkspaceLayout.rulesDir());
		if (workspace != null && workspace.cwd() != null) {
			dirs.add(WorkspaceLayout.projectRulesDir(workspace.cwd()));
			// 外部兼容规则目录（Trae/Claude Code），reload 时由 loadProject 按开关决定是否读取；感知一并覆盖避免遗漏
			dirs.add(WorkspaceLayout.projectTraeRulesDir(workspace.cwd()));
			dirs.add(WorkspaceLayout.projectClaudeRulesDir(workspace.cwd()));
		}
		return ContentFingerprint.aggregate(dirs.stream().map(ContentFingerprintScanner::fingerprint).toList());
	}

	/** 列出目录下所有 .md 文件（按文件名排序） */
	private List<Path> listMdFiles(Path dir) {
		List<Path> files = new ArrayList<>();
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.md")) {
			stream.forEach(files::add);
		}
		catch (IOException e) {
			// 目录读取失败不影响主流程
			return List.of();
		}
		files.sort((a, b) -> a.getFileName().toString().compareToIgnoreCase(b.getFileName().toString()));
		return files;
	}

	/** 去除文件扩展名（如 coding-style.md → coding-style） */
	private String stripExtension(String fileName) {
		if (fileName.endsWith(MARKDOWN_EXTENSION)) {
			return fileName.substring(0, fileName.length() - MARKDOWN_EXTENSION.length());
		}
		return fileName;
	}

	/** 安全读取文件内容（失败返回 null 由调用方跳过） */
	private String readFile(Path file) {
		try {
			return Files.readString(file);
		}
		catch (IOException e) {
			log.warn("读取规则文件失败,跳过: {} - {}", file, e.getMessage());
			return null;
		}
	}

}
