package com.yuemo.ai.chat.infrastructure.ai.permission;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.configuration.PermissionConfig;
import com.yuemo.ai.chat.domain.model.configuration.PermissionRule;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.PermissionConfigProvider;
import com.yuemo.ai.chat.infrastructure.io.JsonFileStore;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceDirNaming;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * 权限规则配置加载器，实现 {@link PermissionConfigProvider} 端口。
 *
 * <p>
 * 加载全局级 + 项目级 {@code permissions.json}，生成 {@link PermissionRule} 列表返回。 对齐
 * {@link com.yuemo.ai.chat.infrastructure.ai.rule.RuleFileLoader} 的两层加载模式， 但使用 JSON 单文件格式（对齐
 * {@link com.yuemo.ai.chat.infrastructure.ai.mcp.McpConfigLoader}）。
 * </p>
 *
 * <p>
 * <b>两层来源</b>（无内置来源，对齐 Rules/YuemoMd）：
 * <ol>
 * <li>{@link #loadGlobal()} - 全局级：{@code ~/.yuemoagent/permissions.json}。 启动时加载到 volatile 全局快照，
 * 所有 workspace 共享</li>
 * <li>{@link #loadProject(Path)} - 项目级：{@code <cwd>/.yuemoagent/permissions.json}。 按 cwd 懒加载并缓存</li>
 * </ol>
 * </p>
 *
 * <p>
 * <b>同名规则全部叠加保留</b>（不覆盖）：全局与项目级规则全部保留为独立条目。 findLast 评估语义下，项目级规则（后追加）优先级更高。
 * </p>
 *
 * <p>
 * <b>双层缓存</b>（对齐 RuleFileLoader）：
 * <ul>
 * <li>{@link #globalRules}：volatile 全局快照（不可变 List），启动时一次写入，reload 时原子替换</li>
 * <li>{@link #projectRulesByCwd}：{@link ConcurrentHashMap} 项目级缓存，按
 * {@link WorkspaceDirNaming#sanitize(Path)} 懒加载，空结果也缓存</li>
 * </ul>
 * </p>
 *
 * <p>
 * <b>加载策略</b>（对齐 McpConfigLoader，复用 {@link JsonFileStore#readJsonFile}）： 文件不存在/为空/IO 异常 →
 * INFO + 空列表（权限配置读取失败不能阻断业务）； JSON 格式错误 → 抛 {@link IllegalStateException}（fail-fast，
 * 避免静默忽略错误的权限配置导致安全漏洞）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["构造时"] --> B["loadGlobal: ~/.yuemoagent/permissions.json"]
 *     B --> C["volatile globalRules 替换"]
 *     D["listRules(workspace)"] --> E{"workspace 为 null?"}
 *     E -->|是| F["返回 globalRules"]
 *     E -->|否| G["computeIfAbsent 懒加载项目级"]
 *     G --> H["loadProject: cwd/.yuemoagent/permissions.json"]
 *     H --> I["合并 globalRules + 项目级叠加"]
 *     I --> J["返回合并列表"]
 *     K["reload()"] --> L["局部加载新全局"]
 *     L --> M["清空项目缓存"]
 *     M --> N["原子替换 globalRules"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class PermissionConfigLoader implements PermissionConfigProvider {

	private static final String LOG_PREFIX = "[PERMISSION-CONFIG]";

	/** 全局权限规则快照，volatile 保证可见性，指向不可变 List */
	private volatile List<PermissionRule> globalRules;

	/** 项目级权限规则缓存：sanitize(cwd) → 项目级规则不可变 List（空结果也缓存） */
	private final ConcurrentHashMap<String, List<PermissionRule>> projectRulesByCwd = new ConcurrentHashMap<>();

	private final ObjectMapper objectMapper;

	/**
	 * 构造时加载全局权限规则，合并为不可变快照。
	 * @param objectMapper Jackson 3.x ObjectMapper（用于解析 permissions.json）
	 */
	public PermissionConfigLoader(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
		this.globalRules = loadGlobal();
		log.info("{} 全局权限规则加载完成，共 {} 条规则", LOG_PREFIX, this.globalRules.size());
	}

	/**
	 * 加载全局权限配置文件（{@code ~/.yuemoagent/permissions.json}）。
	 * <p>
	 * 文件不存在时返回空列表（用户可选不配置全局权限规则）； JSON 格式错误时抛 {@link IllegalStateException}。
	 * </p>
	 * @return 不可变权限规则列表（无规则时返回空列表）
	 */
	private List<PermissionRule> loadGlobal() {
		return loadFromFile(WorkspaceLayout.permissionsFile());
	}

	/**
	 * 加载项目级权限配置文件（{@code <cwd>/.yuemoagent/permissions.json}）。
	 * @param cwd 项目工作目录
	 * @return 不可变权限规则列表（文件不存在或为空时返回空列表）
	 */
	private List<PermissionRule> loadProject(Path cwd) {
		return loadFromFile(WorkspaceLayout.projectPermissionsFile(cwd));
	}

	/**
	 * 从指定路径加载 permissions.json 并解析为权限规则列表。
	 * <p>
	 * 复用 {@link JsonFileStore#readJsonFile} 静态方法完成 IO 与异常处理： 文件不存在/为空/IO 异常时返回
	 * {@link Optional#empty()}（权限配置读取失败不能阻断业务）， JSON 格式错误时抛
	 * {@link IllegalStateException}（fail-fast，避免安全配置被静默忽略）。
	 * </p>
	 * @param filePath 权限配置文件路径
	 * @return 不可变权限规则列表
	 */
	private List<PermissionRule> loadFromFile(Path filePath) {
		Optional<PermissionConfig> config = JsonFileStore.readJsonFile(filePath, objectMapper, PermissionConfig.class,
				"权限配置文件");
		if (config.isEmpty()) {
			log.info("{} 权限配置文件不存在或为空: {}", LOG_PREFIX, filePath);
			return List.of();
		}
		return config.get().rules();
	}

	@Override
	public List<PermissionRule> listRules(Workspace workspace) {
		if (workspace == null) {
			return globalRules;
		}
		Path cwd = workspace.cwd();
		String key = WorkspaceDirNaming.sanitize(cwd);
		List<PermissionRule> projectRules = projectRulesByCwd.computeIfAbsent(key, k -> loadProject(cwd));
		// 全部叠加保留（不覆盖）：全局 + 项目级各自独立条目，findLast 让项目级优先级更高
		List<PermissionRule> merged = new ArrayList<>(globalRules);
		merged.addAll(projectRules);
		return List.copyOf(merged);
	}

	@Override
	public void reload() {
		// ponytail: 非原子两步刷新（对齐 RuleFileLoader/Skills）。加载期间并发读仍用旧快照，自洽；
		// 随后清空项目缓存、最后原子替换 globalRules。reload 是低频手动操作，未引入全局锁。
		List<PermissionRule> newGlobal = loadGlobal();
		this.projectRulesByCwd.clear();
		this.globalRules = newGlobal;
		log.info("{} reload 完成，共 {} 条全局权限规则", LOG_PREFIX, this.globalRules.size());
	}

}
