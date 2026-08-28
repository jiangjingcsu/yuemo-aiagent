package com.yuemo.ai.chat.infrastructure.ai.skill;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ExternalTool;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;

/**
 * Skill 文件扫描器与加载器（对齐 AgentDefinitionLoader 的 Loader 模式）。
 * <p>
 * 遵循 agentskills.io 规范扫描 SKILL.md 文件，解析 YAML frontmatter 并提取正文（去除 frontmatter）生成含正文的
 * SkillDefinition，支持全量缓存。
 * </p>
 *
 * <p>
 * <b>三层加载方法</b>（对齐 AgentDefinitionLoader，供 YuemoSkillRegistryAdapter 调用）：
 * <ul>
 * <li>{@link #loadBuiltin()} - classpath:{@link #EMBEDDED_SKILLS_PATH} 内置
 * Skill，fail-tolerant（跳过错误）</li>
 * <li>{@link #loadUser()} - {@link WorkspaceLayout#userSkillsDir()} 用户级 Skill</li>
 * <li>{@link #loadProject(Path)} - {@link WorkspaceLayout#projectSkillsDir(Path)} 项目级
 * Skill</li>
 * </ul>
 * </p>
 *
 * <p>
 * 底层扫描能力（供加载方法复用）：
 * <ul>
 * <li>文件系统目录：{@link #scan(Path, ResourceScope)} 扫描 {skillsDir}/{skill-name}/SKILL.md</li>
 * <li>classpath 资源：{@link #scanClasspath(String)} 扫描
 * classpath*:{path}/{skill-name}/SKILL.md</li>
 * </ul>
 * </p>
 *
 * <p>
 * <b>规范校验</b>：
 * <ul>
 * <li>name：≤64 字符，小写字母数字连字符（^[a-z0-9]+(-[a-z0-9]+)*$），必须与目录名一致</li>
 * <li>description：≤1024 字符，超长自动截断</li>
 * <li>仅支持子目录布局：{skillsDir}/{skill-name}/SKILL.md</li>
 * </ul>
 * </p>
 */
@Component
@Slf4j
public class SkillScanner {

	private static final int MAX_SKILL_NAME_LENGTH = 64;

	private static final int MAX_SKILL_DESCRIPTION_LENGTH = 1024;

	private static final Pattern SKILL_NAME_PATTERN = Pattern.compile("^[a-z0-9]+(-[a-z0-9]+)*$");

	private static final String SKILL_FILE_NAME = "SKILL.md";

	/** 内置 Skills classpath 路径 */
	private static final String EMBEDDED_SKILLS_PATH = "skills";

	private final ResourcePatternResolver resourceResolver = new PathMatchingResourcePatternResolver();

	/**
	 * 业务配置端口：读取兼容开关
	 * {@code chat.compatibility.trae}/{@code chat.compatibility.claudeCode}。
	 */
	private final BusinessConfigPort businessConfigPort;

	/**
	 * 构造扫描器。
	 * @param businessConfigPort 业务配置端口（读取兼容开关）
	 */
	public SkillScanner(BusinessConfigPort businessConfigPort) {
		this.businessConfigPort = businessConfigPort;
	}

	/**
	 * 指定外部工具的兼容开关是否开启（{@code chat.compatibility.<tool>}，缺省视为关闭）。
	 */
	private boolean compatibilityEnabled(ExternalTool tool) {
		var compatibility = businessConfigPort.current().chat().compatibility();
		return compatibility != null && compatibility.isEnabled(tool);
	}

	/**
	 * 加载内置 Skill（classpath:{@link #EMBEDDED_SKILLS_PATH}）。
	 * <p>
	 * 对齐 AgentDefinitionLoader.loadBuiltin() 的命名，供 YuemoSkillRegistryAdapter 构造时调用。
	 * 容错：单个资源解析失败记录 error 跳过，不影响其他内置 Skill。
	 * </p>
	 * @return 内置 Skill 列表（含元数据与正文，source=EMBEDDED）
	 */
	public List<SkillDefinition> loadBuiltin() {
		return scanClasspath(EMBEDDED_SKILLS_PATH);
	}

	/**
	 * 加载用户级 Skill（{@link WorkspaceLayout#userSkillsDir()}）。
	 * <p>
	 * 目录不存在时由 {@link #scan} 打印日志并返回空列表（用户手动维护的配置目录,不主动创建）; 对齐
	 * AgentDefinitionLoader.loadUser() 的命名，供 YuemoSkillRegistryAdapter 构造时调用。
	 * </p>
	 * @return 用户级 Skill 列表（目录不存在时返回空列表）
	 */
	public List<SkillDefinition> loadUser() {
		return scan(WorkspaceLayout.userSkillsDir(), ResourceScope.GLOBAL, ConfigSource.YUEMO);
	}

	/**
	 * 加载项目级 Skill（{@link WorkspaceLayout#projectSkillsDir(Path)} + 外部兼容 skills 目录）。
	 * <p>
	 * 目录不存在时由 {@link #scan} 打印日志并返回空列表（用户手动维护的配置目录,不主动创建）; 对齐
	 * AgentDefinitionLoader.loadProject(Path) 的命名，供 YuemoSkillRegistryAdapter 按 cwd
	 * 懒加载时调用。
	 * </p>
	 * <p>
	 * 外部兼容目录按工具开关独立控制：{@code .trae/skills/} 受 {@code chat.compatibility.trae} 控制、
	 * {@code .claude/skills/} 受 {@code chat.compatibility.claudeCode} 控制（默认全关），加载结果排在
	 * yuemo 项目级之前——同名时由 Registry 按放入顺序覆盖， yuemo 项目级胜出 （优先级链：builtin &lt; yuemo全局 &lt; 外部
	 * &lt; yuemo项目级）。
	 * </p>
	 * @param cwd 项目工作目录；为 null 时返回空列表
	 * @return 项目级 Skill 列表（目录不存在时返回空列表）
	 */
	public List<SkillDefinition> loadProject(Path cwd) {
		if (cwd == null) {
			return List.of();
		}
		List<SkillDefinition> yuemoProject = scan(WorkspaceLayout.projectSkillsDir(cwd), ResourceScope.PROJECT,
				ConfigSource.YUEMO);
		List<SkillDefinition> merged = new ArrayList<>();
		if (compatibilityEnabled(ExternalTool.TRAE)) {
			merged.addAll(scan(WorkspaceLayout.projectTraeSkillsDir(cwd), ResourceScope.PROJECT, ConfigSource.TRAE));
		}
		if (compatibilityEnabled(ExternalTool.CLAUDE_CODE)) {
			merged.addAll(
					scan(WorkspaceLayout.projectClaudeSkillsDir(cwd), ResourceScope.PROJECT, ConfigSource.CLAUDE_CODE));
		}
		merged.addAll(yuemoProject);
		return List.copyOf(merged);
	}

	/**
	 * 扫描文件系统目录下的 Skills。
	 * @param skillsDirectory Skills 目录绝对路径
	 * @param source 来源标识（GLOBAL 或 PROJECT）
	 * @param configSource 来源工具标识
	 * @return Skill 元数据列表（目录不存在时返回空列表）
	 */
	public List<SkillDefinition> scan(Path skillsDirectory, ResourceScope source, ConfigSource configSource) {
		List<SkillDefinition> skills = new ArrayList<>();

		if (!Files.exists(skillsDirectory) || !Files.isDirectory(skillsDirectory)) {
			log.info("{} Skills 目录不存在,跳过加载: {}", source, skillsDirectory);
			return skills;
		}

		try (Stream<Path> paths = Files.list(skillsDirectory)) {
			paths.filter(Files::isDirectory).forEach(skillDir -> {
				try {
					SkillDefinition metadata = loadSkill(skillDir, source, configSource);
					if (metadata != null) {
						skills.add(metadata);
						log.info("加载 Skill: {} from {}", metadata.name(), skillDir);
					}
				}
				catch (Exception e) {
					log.error("加载 Skill 失败 {}: {}", skillDir, e.getMessage(), e);
				}
			});
		}
		catch (IOException e) {
			log.error("扫描 Skills 目录失败 {}: {}", skillsDirectory, e.getMessage(), e);
		}

		log.info("从 {} 发现 {} 个 Skills", skillsDirectory, skills.size());
		return skills;
	}

	/**
	 * 扫描 classpath 下的内置 Skills。
	 * @param pathPattern classpath 路径（如 "skills"），实际匹配
	 * classpath*:{pathPattern}/{skill-name}/SKILL.md
	 * @return 内置 Skill 列表（含元数据与正文，source=EMBEDDED）
	 */
	public List<SkillDefinition> scanClasspath(String pathPattern) {
		List<SkillDefinition> skills = new ArrayList<>();
		String locationPattern = "classpath*:" + pathPattern + "/*/SKILL.md";
		try {
			Resource[] resources = resourceResolver.getResources(locationPattern);
			for (Resource resource : resources) {
				try {
					SkillDefinition skill = loadClasspathSkill(resource, pathPattern);
					if (skill != null) {
						skills.add(skill);
						log.info("加载内置 Skill: {} from {}", skill.name(), resource.getURI());
					}
				}
				catch (Exception e) {
					log.error("加载内置 Skill 失败 {}: {}", resource, e.getMessage(), e);
				}
			}
		}
		catch (IOException e) {
			log.error("扫描 classpath Skills 失败 {}: {}", locationPattern, e.getMessage(), e);
		}
		log.info("从 classpath:{} 发现 {} 个内置 Skills", pathPattern, skills.size());
		return skills;
	}

	/**
	 * 从文件系统目录加载单个 Skill。
	 * @param skillDir Skill 子目录路径
	 * @param source 来源标识
	 * @param configSource 来源工具标识
	 * @return Skill 元数据；SKILL.md 不存在或解析失败返回 null
	 */
	public SkillDefinition loadSkill(Path skillDir, ResourceScope source, ConfigSource configSource) {
		Path skillFile = skillDir.resolve(SKILL_FILE_NAME);
		if (!Files.exists(skillFile)) {
			log.warn("SKILL.md 不存在: {}", skillDir);
			return null;
		}

		try {
			String content = Files.readString(skillFile);
			String directoryName = skillDir.getFileName().toString();
			Path skillPath = skillDir.toAbsolutePath().normalize();
			return parseSkillMetadata(content, skillPath, directoryName, source, configSource, skillFile.toString());
		}
		catch (IOException e) {
			log.error("读取 Skill 文件失败 {}: {}", skillFile, e.getMessage(), e);
			return null;
		}
	}

	private SkillDefinition loadClasspathSkill(Resource resource, String pathPattern) throws IOException {
		String content = resource.getContentAsString(StandardCharsets.UTF_8);
		String url = resource.getURL().toString();
		String directoryName = extractDirectoryName(url, pathPattern);
		// EMBEDDED 内置 skill 无真实文件路径，skillPath 传 null
		return parseSkillMetadata(content, null, directoryName, ResourceScope.EMBEDDED, ConfigSource.YUEMO, url);
	}

	/**
	 * 从资源 URL 解析 skill 目录名。URL 形如 {@code .../{pathPattern}/{skill-name}/SKILL.md}。
	 */
	private String extractDirectoryName(String url, String pathPattern) {
		String marker = "/" + pathPattern + "/";
		int idx = url.lastIndexOf(marker);
		if (idx < 0) {
			return url;
		}
		String tail = url.substring(idx + marker.length());
		int skillMdIdx = tail.lastIndexOf("/" + SKILL_FILE_NAME);
		return skillMdIdx > 0 ? tail.substring(0, skillMdIdx) : tail;
	}

	/**
	 * 解析 SKILL.md 内容生成 SkillDefinition。文件系统与 classpath 扫描共用此逻辑。
	 * @param content SKILL.md 完整内容（含 frontmatter）
	 * @param skillPath Skill 目录绝对路径（{@code ResourceScope.EMBEDDED} 内置 skill 时为 null）
	 * @param directoryName 目录名（用于校验 name 一致性）
	 * @param source 来源标识
	 * @param configSource 来源工具标识
	 * @param location 日志展示用的资源位置
	 * @return 解析成功返回 SkillDefinition，校验失败返回 null
	 */
	private SkillDefinition parseSkillMetadata(String content, Path skillPath, String directoryName,
			ResourceScope source, ConfigSource configSource, String location) {
		Map<String, Object> frontmatter = FrontmatterParser.parseFrontmatter(content);
		if (frontmatter == null || frontmatter.isEmpty()) {
			log.warn("SKILL.md 缺少 frontmatter: {}", location);
			return null;
		}

		String name = (String) frontmatter.get("name");
		String description = (String) frontmatter.get("description");

		if (name == null || name.isEmpty()) {
			log.warn("SKILL.md 缺少 name 字段: {}", location);
			return null;
		}
		if (description == null || description.isEmpty()) {
			log.warn("SKILL.md 缺少 description 字段: {}", location);
			return null;
		}

		validateSkillName(name, directoryName, location);

		String descriptionStr = description;
		if (descriptionStr.length() > MAX_SKILL_DESCRIPTION_LENGTH) {
			log.warn("Skill '{}' description 超过 {} 字符，自动截断", name, MAX_SKILL_DESCRIPTION_LENGTH);
			descriptionStr = descriptionStr.substring(0, MAX_SKILL_DESCRIPTION_LENGTH);
		}

		List<String> argumentNames = parseStringList(frontmatter.get("arguments"), "\\s+", s -> !s.matches("\\d+"),
				false, name, location, "arguments");
		List<String> allowedTools = parseStringList(frontmatter.get("allowed-tools"), ",", s -> true, true, name,
				location, "allowed-tools");

		String body = FrontmatterParser.extractBody(content);
		return SkillDefinition.of(name, descriptionStr, skillPath, source, configSource, argumentNames, allowedTools,
				body);
	}

	/**
	 * 解析 frontmatter 中的字符串列表字段（arguments / allowed-tools 共用）。
	 * <p>
	 * 支持两种格式：
	 * <ul>
	 * <li>分隔符分隔字符串：按 {@code stringSplitRegex} 切分</li>
	 * <li>字符串列表：逐项处理</li>
	 * </ul>
	 * 跳过空白项，按 {@code filter} 谓词过滤（如参数名跳过纯数字），按 {@code trim} 标志决定是否 trim。
	 * </p>
	 * @param raw frontmatter 原始值
	 * @param stringSplitRegex 字符串格式时的切分正则（arguments 用 {@code \s+}，allowed-tools 用
	 * {@code ,}）
	 * @param filter 元素过滤谓词（arguments 过滤纯数字避免与 $0/$1 简写冲突，allowed-tools 不过滤）
	 * @param trim 是否对元素 trim（allowed-tools 需 trim 去除逗号后空格，arguments 不需要）
	 * @param skillName skill 名（用于日志定位）
	 * @param location 资源位置（用于日志定位）
	 * @param fieldName 字段名（用于日志定位）
	 * @return 解析后的字符串列表，空数据返回 {@link List#of()}
	 */
	private List<String> parseStringList(Object raw, String stringSplitRegex, Predicate<String> filter, boolean trim,
			String skillName, String location, String fieldName) {
		if (raw == null) {
			return List.of();
		}
		List<String> result = new ArrayList<>();
		if (raw instanceof String s) {
			for (String part : s.split(stringSplitRegex)) {
				String candidate = trim ? part.trim() : part;
				if (!candidate.isBlank() && filter.test(candidate)) {
					result.add(candidate);
				}
			}
		}
		else if (raw instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof String s) {
					String candidate = trim ? s.trim() : s;
					if (!candidate.isBlank() && filter.test(candidate)) {
						result.add(candidate);
					}
				}
			}
		}
		else {
			log.warn("Skill '{}' 的 {} 字段格式不支持（应为字符串或字符串列表）@ {}", skillName, fieldName, location);
		}
		return result;
	}

	private void validateSkillName(String name, String directoryName, String location) {
		if (name.length() > MAX_SKILL_NAME_LENGTH) {
			log.warn("Skill '{}' name 超过 {} 字符，不符合 agentskills.io 规范", name, MAX_SKILL_NAME_LENGTH);
			return;
		}
		if (!SKILL_NAME_PATTERN.matcher(name).matches()) {
			log.warn("Skill '{}' name 格式不符合规范（需小写字母数字连字符）", name);
			return;
		}
		if (!name.equals(directoryName)) {
			log.warn("Skill '{}' name 与目录名 '{}' 不一致，不符合规范 @ {}", name, directoryName, location);
		}
	}

}
