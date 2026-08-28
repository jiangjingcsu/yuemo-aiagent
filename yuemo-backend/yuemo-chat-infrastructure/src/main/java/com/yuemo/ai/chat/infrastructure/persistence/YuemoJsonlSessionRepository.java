package com.yuemo.ai.chat.infrastructure.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.usage.UsageSnapshot;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.mapper.SessionMetaMapper;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * jsonl 会话仓储实现 -- 仅管理 Session 元信息 + usage 快照。
 * <p>
 * 实现 domain 层的 {@link SessionRepository} 端口。每个会话使用两个文件：
 * </p>
 * <ul>
 * <li>主 session：
 * <ul>
 * <li>&lt;sessionId&gt;.events.jsonl（事件流，由 EventStore 管理）</li>
 * <li>&lt;sessionId&gt;.meta.json（元信息 + usage 快照，由本类管理）</li>
 * </ul>
 * </li>
 * <li>子 session（subagent）：
 * <ul>
 * <li>&lt;parentSessionId&gt;/subagents/&lt;sessionId&gt;.events.jsonl（事件流）</li>
 * <li>&lt;parentSessionId&gt;/subagents/&lt;sessionId&gt;.meta.json（元信息）</li>
 * </ul>
 * </li>
 * </ul>
 * <p>
 * 路径定位：通过 {@link SessionPathCache} 反查 sessionId 对应的 workspaceId + parentSessionId，
 * 再按主/子路径分别 resolve。port 签名不携带 WorkspaceId，保持 domain 层纯净。
 * </p>
 * <p>
 * 写入策略：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["saveMeta(session)"] --> B["sessionPathCache.upsert(session)"]
 *     B --> C{"session.parentSessionId != null?"}
 *     C -- 是（子） --> D["resolveSubagentMetaFile"]
 *     C -- 否（主） --> E["resolveMetaFile"]
 *     D --> F["原子写入 meta.json"]
 *     E --> F
 * ```
 * @formatter:on
 * <p>
 * 读取策略：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     K["loadMeta(sessionId)"] --> L["sessionPathCache.lookupWorkspaceId"]
 *     L --> M["sessionPathCache.lookupParentSessionId"]
 *     M --> N{"parentSid != null?"}
 *     N -- 是（子） --> O["resolveSubagentMetaFile"]
 *     N -- 否（主） --> P["resolveMetaFile"]
 *     O --> Q["反序列化为 Session"]
 *     P --> Q
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public final class YuemoJsonlSessionRepository implements SessionRepository {

	private final SessionMetaMapper metaMapper;

	private final WorkspaceRepository workspaceRepository;

	private final SessionPathCache sessionPathCache;

	/** WorkspaceId -> cwd 缓存。workspace.cwd 不可变，缓存永效，避免每次路径解析都读 workspaces.json */
	private final Map<WorkspaceId, Path> cwdCache = new ConcurrentHashMap<>();

	public YuemoJsonlSessionRepository(SessionMetaMapper metaMapper, WorkspaceRepository workspaceRepository,
			SessionPathCache sessionPathCache) {
		this.metaMapper = metaMapper;
		this.workspaceRepository = workspaceRepository;
		this.sessionPathCache = sessionPathCache;
	}

	@Override
	public void saveMeta(Session session) {
		sessionPathCache.upsert(session);
		Path metaFile = resolveMetaFileFor(session);
		// 本重载的语义是「本次变更不涉及 usage」而非「清空 usage」：先读文件上既有 usage 基线随本次
		// 元数据一并写回。基线只存于 meta.json（原子重写整文件），若被抹成 null，turn 中途崩溃后累计账本
		// 永久丢失——switchModel/switchToolMode/archive/plan 切换/标题生成/动态工具装载等全部经此重载。
		saveMetaToFile(metaFile, session, readUsageSnapshot(metaFile));
	}

	@Override
	public void saveMeta(Session session, UsageSnapshot usage) {
		sessionPathCache.upsert(session);
		Path metaFile = resolveMetaFileFor(session);
		saveMetaToFile(metaFile, session, usage);
	}

	@Override
	public Optional<Session> loadMeta(SessionId sessionId) {
		WorkspaceId wsId = sessionPathCache.lookupWorkspaceId(sessionId);
		SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
		Path cwd = cwdOf(wsId);
		Path metaFile = WorkspaceLayout.resolveMetaFile(cwd, sessionId, parentSid);
		return loadMetaFromFile(metaFile, sessionId.value());
	}

	@Override
	public Optional<UsageSnapshot> loadUsageSnapshot(SessionId sessionId) {
		WorkspaceId wsId = sessionPathCache.lookupWorkspaceId(sessionId);
		SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
		Path cwd = cwdOf(wsId);
		Path metaFile = WorkspaceLayout.resolveMetaFile(cwd, sessionId, parentSid);
		return Optional.ofNullable(readUsageSnapshot(metaFile));
	}

	/** 读取 meta 文件上已持久化的 usage 快照（文件不存在、无 usage 节点或解析失败返回 null）。 */
	private UsageSnapshot readUsageSnapshot(Path metaFile) {
		if (!Files.exists(metaFile)) {
			return null;
		}
		try {
			return metaMapper.extractUsageSnapshot(Files.readString(metaFile));
		}
		catch (Exception e) {
			log.warn("读取 usage 快照失败: {}", metaFile, e);
			return null;
		}
	}

	@Override
	public List<Session> findAllByWorkspace(WorkspaceId workspaceId) {
		Path projectDir = WorkspaceLayout.resolveProjectDir(cwdOf(workspaceId));
		if (!Files.exists(projectDir)) {
			return List.of();
		}
		List<Session> sessions = new ArrayList<>();
		// ponytail: 遍历项目目录下的子目录（每个子目录是一个主 session 目录），读其 meta.json。
		// 仅含 meta.json 的目录视为 session 目录（自动过滤 workflows/ 等非会话目录）。
		// 子 session 在 <parentSid>/subagents/ 嵌套目录下，不参与列表。
		try (Stream<Path> dirs = Files.list(projectDir)) {
			dirs.filter(Files::isDirectory)
				.map(YuemoJsonlSessionRepository::resolveMetaInside)
				.filter(Optional::isPresent)
				.map(Optional::get)
				.sorted((a, b) -> Long.compare(getLastModifiedTime(b), getLastModifiedTime(a)))
				.forEach(metaFile -> {
					try {
						String metaJson = Files.readString(metaFile);
						Session s = metaMapper.fromMetaJson(metaJson);
						// 仅返回主 session（parentSessionId 为 null）
						if (s.parentSessionId() == null) {
							sessions.add(s);
						}
					}
					catch (Exception e) {
						log.warn("跳过损坏的会话 meta 文件: {}", metaFile, e);
					}
				});
		}
		catch (IOException e) {
			throw new IllegalStateException("列出会话失败", e);
		}
		return sessions;
	}

	@Override
	public long countByWorkspace(WorkspaceId workspaceId) {
		Path projectDir = WorkspaceLayout.resolveProjectDir(cwdOf(workspaceId));
		if (!Files.exists(projectDir)) {
			return 0;
		}
		// ponytail: 统计含 meta.json 的子目录数（主 session），子 session 在 subagents/ 嵌套目录下不参与计数
		try (Stream<Path> dirs = Files.list(projectDir)) {
			return dirs.filter(Files::isDirectory)
				.map(YuemoJsonlSessionRepository::resolveMetaInside)
				.filter(Optional::isPresent)
				.count();
		}
		catch (IOException e) {
			throw new IllegalStateException("统计会话数量失败", e);
		}
	}

	/**
	 * 定位会话目录下的 meta 文件（目录内存在 meta.json 则返回，否则返回 empty）。
	 * <p>
	 * ponytail: 通过是否存在 meta.json 判断目录是否为会话目录，避免硬编码 workflows 等非会话目录名。
	 * </p>
	 * @param sessionDir 候选会话目录
	 * @return meta 文件路径；目录内无 meta.json 时返回 empty
	 */
	private static Optional<Path> resolveMetaInside(Path sessionDir) {
		try (Stream<Path> files = Files.list(sessionDir)) {
			return files.filter(WorkspaceLayout::isMetaFile).findFirst();
		}
		catch (IOException e) {
			return Optional.empty();
		}
	}

	@Override
	public List<Session> findByParent(SessionId parentSessionId) {
		List<SessionId> childIds = sessionPathCache.findChildren(parentSessionId);
		List<Session> children = new ArrayList<>();
		for (SessionId childId : childIds) {
			loadMeta(childId).ifPresent(children::add);
		}
		return children;
	}

	@Override
	public void deleteMetaById(SessionId sessionId) {
		WorkspaceId wsId = sessionPathCache.lookupWorkspaceId(sessionId);
		SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
		Path cwd = cwdOf(wsId);
		Path metaFile = WorkspaceLayout.resolveMetaFile(cwd, sessionId, parentSid);
		try {
			Files.deleteIfExists(metaFile);
		}
		catch (IOException e) {
			throw new IllegalStateException("删除会话元信息失败: " + sessionId, e);
		}
		sessionPathCache.remove(sessionId);
	}

	// ============ 私有方法 ============

	/**
	 * 按 WorkspaceId 解析 cwd（带缓存）。
	 * <p>
	 * workspace.cwd 不可变，缓存永效，避免每次路径解析都读 workspaces.json。
	 * </p>
	 */
	private Path cwdOf(WorkspaceId workspaceId) {
		if (workspaceId == null) {
			throw new IllegalArgumentException("工作区 ID 不能为空");
		}
		return cwdCache.computeIfAbsent(workspaceId, k -> {
			Workspace ws = workspaceRepository.findById(k)
				.orElseThrow(() -> new IllegalStateException("工作区不存在，无法定位项目目录: " + k));
			return ws.cwd();
		});
	}

	/**
	 * 根据 session 的 parentSessionId 解析 meta 文件路径。
	 * <p>
	 * 主 session：&lt;sessionDir&gt;/meta.json 子 session：
	 * &lt;parentSessionId&gt;/subagents/&lt;sessionId&gt;/meta.json
	 * </p>
	 */
	private Path resolveMetaFileFor(Session session) {
		Path cwd = cwdOf(session.workspaceId());
		return WorkspaceLayout.resolveMetaFile(cwd, session.id(), session.parentSessionId());
	}

	/**
	 * 原子写入元信息到指定 meta 文件。
	 * @param metaFile meta 文件路径
	 * @param session 会话聚合根
	 * @param usage usage 快照，null 表示不写入 usage 节点（子 session 或不涉及 usage 变更场景）
	 */
	private void saveMetaToFile(Path metaFile, Session session, UsageSnapshot usage) {
		try {
			AtomicFileWriter.ensureDirectoryExists(metaFile.getParent());
			String metaJson = metaMapper.toMetaJson(session, usage);
			AtomicFileWriter.atomicWrite(metaFile, metaJson);
		}
		catch (IOException e) {
			throw new IllegalStateException("保存会话元信息失败: " + session.id(), e);
		}
	}

	/** 读取指定 meta 文件重构 Session */
	private Optional<Session> loadMetaFromFile(Path metaFile, String idForError) {
		if (!Files.exists(metaFile)) {
			return Optional.empty();
		}
		try {
			String metaJson = Files.readString(metaFile);
			return Optional.of(metaMapper.fromMetaJson(metaJson));
		}
		catch (Exception e) {
			log.warn("会话元信息反序列化失败: {}", idForError, e);
			return Optional.empty();
		}
	}

	private long getLastModifiedTime(Path path) {
		try {
			return Files.getLastModifiedTime(path).toMillis();
		}
		catch (IOException e) {
			return 0;
		}
	}

}
