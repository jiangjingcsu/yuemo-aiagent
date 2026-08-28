package com.yuemo.ai.chat.infrastructure.ai.rule;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ExternalTool;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprint;
import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprintScanner;
import com.yuemo.ai.chat.domain.model.configuration.CompatibilityChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.YuemoMdDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ReloadableContentSource;
import com.yuemo.ai.chat.domain.port.gateway.YuemoMdProvider;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceDirNaming;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;

/**
 * Yuemo.md 文件加载器，实现 {@link YuemoMdProvider} 端口。
 * <p>
 * 独立于 {@link RuleFileLoader}——Yuemo.md 是项目根规则文件（参考 Claude Code 的 CLAUDE.md）， 与
 * {@code .yuemoagent/rules/*.md} 目录规则是两类不同资源，独立加载、独立缓存、独立拼装为提示词段。
 * </p>
 *
 * <p>
 * <b>两层来源</b>：
 * <ol>
 * <li>{@link #loadGlobal()} - 全局级：{@code ~/.yuemoagent/Yuemo.md}（若存在）。 启动时加载到 volatile 全局快照，
 * 所有 workspace 共享</li>
 * <li>{@link #loadProject(Path)} - 项目级：{@code <cwd>/Yuemo.md}（若存在）+ 外部兼容根指令（见下）。 按 cwd 懒加载并缓存</li>
 * </ol>
 * 两层都存在时各自独立保留（不覆盖）。
 * </p>
 *
 * <p>
 * <b>外部根指令兼容读取</b>（两开关独立控制，默认全关，仅项目级）：
 * <ul>
 * <li>Claude Code：{@code <cwd>/CLAUDE.md}，来源标记 {@link ConfigSource#CLAUDE_CODE}，
 * 受 {@code chat.compatibility.claudeCode} 开关专属控制</li>
 * <li>Codex：{@code <cwd>/AGENTS.md}，来源标记 {@link ConfigSource#CODEX}，
 * 受 {@code chat.compatibility.codex} 开关专属控制</li>
 * </ul>
 * 与 Yuemo.md 并存时全部叠加注入（无冲突语义）。 ponytail: 仅读项目根，不做父目录向上查找与
 * CLAUDE.local.md/AGENTS.override.md（越出 workspace 安全边界）。
 * </p>
 *
 * <p>
 * <b>双层缓存</b>（对齐 RuleFileLoader）：
 * <ul>
 * <li>{@link #globalYuemoMd}：volatile 全局 {@link Optional}（不可变），启动时一次写入，reload 时原子替换</li>
 * <li>{@link #projectFilesByCwd}：{@link ConcurrentHashMap} 项目级缓存，按 {@link WorkspaceDirNaming#sanitize(Path)}
 * 懒加载，空结果也缓存（避免重复探测）</li>
 * </ul>
 * </p>
 *
 * <p>
 * <b>reload</b>：手动全量刷新 + 监听 {@link CompatibilityChangedEvent}（兼容开关热切换时清缓存重扫）。 先加载新全局到局部变量，再清空项目级缓存，最后原子替换全局快照（对齐
 * RuleFileLoader/Skills 的两步刷新）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["构造时"] --> B["loadGlobal: ~/.yuemoagent/Yuemo.md"]
 *     B --> C["volatile globalYuemoMd 替换"]
 *     D["listYuemoMd(workspace)"] --> E{"workspace 为 null?"}
 *     E -->|是| F["返回 [globalYuemoMd]"]
 *     E -->|否| G["computeIfAbsent 懒加载项目级"]
 *     G --> H["loadProject: cwd/Yuemo.md"]
 *     H --> H2{"claudeCode 开关开启?"}
 *     H2 -->|是| H3["+ cwd/CLAUDE.md"]
 *     H2 -->|否| H4["跳过 CLAUDE.md"]
 *     H --> H5{"codex 开关开启?"}
 *     H5 -->|是| H6["+ cwd/AGENTS.md"]
 *     H5 -->|否| H7["跳过 AGENTS.md"]
 *     H3 --> I["合并 globalYuemoMd + 项目级列表"]
 *     H4 --> I
 *     H6 --> I
 *     H7 --> I
 *     I --> J["返回合并列表"]
 *     K["reload()/开关切换事件"] --> L["局部加载新全局"]
 *     L --> M["清空项目缓存"]
 *     M --> N["原子替换 globalYuemoMd"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class YuemoMdLoader implements YuemoMdProvider, ReloadableContentSource {

	/** 全局 Yuemo.md 快照，volatile 保证可见性。empty() 表示全局无 Yuemo.md。 */
	private volatile Optional<YuemoMdDefinition> globalYuemoMd;

	/**
	 * 项目级根指令文件缓存：{@link WorkspaceDirNaming#sanitize(Path)} -> 项目级文件不可变 List。
	 * <p>
	 * 列表含 0~3 个文件（Yuemo.md + 可选的 CLAUDE.md/AGENTS.md）。 ponytail: 空结果也缓存以避免每次查询都重新探测文件；
	 * 项目级文件变更可通过 {@link #reload()} 刷新。
	 * </p>
	 */
	private final ConcurrentHashMap<String, List<YuemoMdDefinition>> projectFilesByCwd = new ConcurrentHashMap<>();

	/**
	 * 业务配置端口：读取兼容开关
	 * {@code chat.compatibility.claudeCode}/{@code chat.compatibility.codex}。
	 */
	private final BusinessConfigPort businessConfigPort;

	/**
	 * 构造时加载全局 Yuemo.md。
	 * @param businessConfigPort 业务配置端口（读取兼容开关）
	 */
	public YuemoMdLoader(BusinessConfigPort businessConfigPort) {
		this.businessConfigPort = businessConfigPort;
		this.globalYuemoMd = loadGlobal();
		log.info("[YUEMO-MD-LOADER] 全局 Yuemo.md 加载完成，存在={}", this.globalYuemoMd.isPresent());
	}

	/**
	 * 指定外部工具的兼容开关是否开启（{@code chat.compatibility.<tool>}，缺省视为关闭）。
	 */
	private boolean compatibilityEnabled(ExternalTool tool) {
		var compatibility = businessConfigPort.current().chat().compatibility();
		return compatibility != null && compatibility.isEnabled(tool);
	}

	/**
	 * 加载全局 Yuemo.md（{@code ~/.yuemoagent/Yuemo.md}）。
	 * <p>
	 * 容错策略：文件不存在返回 {@link Optional#empty()}；读取失败记录 warn 并返回 empty。
	 * </p>
	 * @return 全局 Yuemo.md 定义（不存在时返回 empty）
	 */
	private Optional<YuemoMdDefinition> loadGlobal() {
		Path globalPath = WorkspaceLayout.globalYuemoMd();
		return readMdFile(globalPath, ResourceScope.GLOBAL, ConfigSource.YUEMO);
	}

	/**
	 * 加载项目级根指令文件（{@code <cwd>/Yuemo.md} + 对应开关开启时的 CLAUDE.md/AGENTS.md）。
	 * <p>
	 * CLAUDE.md 由 {@code chat.compatibility.claudeCode} 开关专属控制， AGENTS.md 由
	 * {@code chat.compatibility.codex} 开关专属控制，两个开关独立判断。 容错策略：文件不存在跳过；顺序固定为 CLAUDE.md →
	 * AGENTS.md → Yuemo.md（外部在前，自有配置最贴近用户意图置于后）。
	 * </p>
	 * @param cwd 项目工作目录
	 * @return 项目级根指令定义列表（无文件时返回空列表）
	 */
	private List<YuemoMdDefinition> loadProject(Path cwd) {
		List<YuemoMdDefinition> files = new ArrayList<>(3);
		if (compatibilityEnabled(ExternalTool.CLAUDE_CODE)) {
			readMdFile(WorkspaceLayout.projectClaudeMd(cwd), ResourceScope.PROJECT, ConfigSource.CLAUDE_CODE)
				.ifPresent(files::add);
		}
		if (compatibilityEnabled(ExternalTool.CODEX)) {
			readMdFile(WorkspaceLayout.projectAgentsMd(cwd), ResourceScope.PROJECT, ConfigSource.CODEX)
				.ifPresent(files::add);
		}
		readMdFile(WorkspaceLayout.projectYuemoMd(cwd), ResourceScope.PROJECT, ConfigSource.YUEMO)
			.ifPresent(files::add);
		return List.copyOf(files);
	}

	/**
	 * 读取单个根指令文件并包装为定义。
	 * @param path 文件路径
	 * @param scope 来源层级
	 * @param configSource 来源工具标识
	 * @return 定义（文件不存在或读取失败时返回 empty）
	 */
	private Optional<YuemoMdDefinition> readMdFile(Path path, ResourceScope scope, ConfigSource configSource) {
		if (!Files.isRegularFile(path)) {
			return Optional.empty();
		}
		try {
			return Optional.of(YuemoMdDefinition.of(scope, Files.readString(path), configSource,
					path.toAbsolutePath().normalize()));
		}
		catch (IOException e) {
			log.warn("[YUEMO-MD-LOADER] 读取根指令文件失败: path={}", path, e);
			return Optional.empty();
		}
	}

	@Override
	public List<YuemoMdDefinition> listYuemoMd(Workspace workspace) {
		List<YuemoMdDefinition> result = new ArrayList<>(4);
		// 全局层在前
		globalYuemoMd.ifPresent(result::add);
		// 项目层在后（workspace 非空时）
		if (workspace != null) {
			Path cwd = workspace.cwd();
			String key = WorkspaceDirNaming.sanitize(cwd);
			result.addAll(projectFilesByCwd.computeIfAbsent(key, k -> loadProject(cwd)));
		}
		return List.copyOf(result);
	}

	@Override
	public void reload() {
		// ponytail: 非原子两步刷新（对齐 RuleFileLoader/Skills）。
		Optional<YuemoMdDefinition> newGlobal = loadGlobal();
		this.projectFilesByCwd.clear();
		this.globalYuemoMd = newGlobal;
		log.info("[YUEMO-MD-LOADER] reload 完成，全局存在={}", this.globalYuemoMd.isPresent());
	}

	/**
	 * 兼容开关热切换时清空缓存重扫（对齐 YuemoMcpClientManager 的事件监听模式）。
	 * <p>
	 * 仅监听 {@link CompatibilityChangedEvent}（三个外部兼容开关任一变化时发布），而非旧的整快照事件——避免改 无关配置（如
	 * ask/compaction）误触发 Yuemo.md 重扫。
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
		return "yuemo";
	}

	/**
	 * 计算感知指纹：监测 Yuemo.md 及各兼容根指令文件所在父目录。
	 * <p>
	 * 全局 Yuemo.md 位于 baseDir（感知 userSkills/rules 等同目录文件的变动——但因全局配置目录小，可接受）； 项目级感知 cwd 根（含
	 * Yuemo.md/CLAUDE.md/AGENTS.md）。指纹仅统计目录直接常规文件，不递归，成本低。 reload 幂等，误触发仅略重扫描。
	 * </p>
	 */
	@Override
	public ContentFingerprint fingerprint(Workspace workspace) {
		List<Path> dirs = new ArrayList<>();
		dirs.add(WorkspaceLayout.baseDir());
		if (workspace != null && workspace.cwd() != null) {
			dirs.add(workspace.cwd());
		}
		return ContentFingerprint.aggregate(dirs.stream().map(ContentFingerprintScanner::fingerprint).toList());
	}

}
