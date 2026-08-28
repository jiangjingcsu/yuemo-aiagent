package com.yuemo.ai.chat.infrastructure.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.SnapshotId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.domain.port.snapshot.FileSnapshotPort;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * 文件快照服务实现（基础设施层）。
 * <p>
 * 实现 {@link FileSnapshotPort}，负责文件快照的创建、查询、回滚。 快照存储在项目运行时数据目录
 * {@code ~/.yuemoagent/projects/<sanitize(cwd)>/snapshots/} 下，每个快照以 UUID 命名， 内容为 JSON（含原文件路径、时间戳、大小、内容、关联的 turnId/rootTurnId/sessionId、deleted 标记）。
 * </p>
 * <p>
 * <b>路径定位</b>：通过 {@link WorkspaceRepository#findById} 反查 cwd，缓存在 {@link #cwdCache} 中避免重复 IO。
 * 路径定位是 infra 层内部细节，port 签名只暴露 {@link WorkspaceId}，保持 domain 层纯净。
 * </p>
 *
 * <p>
 * 快照生命周期：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["createSnapshot(filePath, ws, turnId, rootTurnId, sessionId)"] --> B{"文件存在?"}
 *     B -- 否 --> C["deleted=true 标记快照"]
 *     B -- 是 --> D["读取原文件内容"]
 *     C --> E["序列化快照 JSON（含 rootTurnId/sessionId/deleted）"]
 *     D --> E
 *     E --> F["写入 snapshots/{uuid}.json"]
 *     F --> G["返回快照 ID"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class YuemoFileSnapshotService implements FileSnapshotPort {

	/** 快照文件后缀 */
	private static final String SNAPSHOT_FILE_EXT = ".json";

	private final ObjectMapper objectMapper;

	private final WorkspaceRepository workspaceRepository;

	/** 用于按 sessionId 反查 parentSessionId（定位子 session 的快照目录） */
	private final SessionPathCache sessionPathCache;

	/** workspaceId -> cwd 缓存，避免每次快照操作都查 WorkspaceRepository */
	private final Map<WorkspaceId, Path> cwdCache = new ConcurrentHashMap<>();

	/**
	 * 构造 YuemoFileSnapshotService。
	 * @param objectMapper Jackson 序列化器（用于快照 JSON 读写）
	 * @param workspaceRepository 工作区仓储（反查 cwd 定位项目目录）
	 * @param sessionPathCache 会话路径缓存（反查 parentSessionId 定位子 session 快照目录）
	 */
	public YuemoFileSnapshotService(ObjectMapper objectMapper, WorkspaceRepository workspaceRepository,
			SessionPathCache sessionPathCache) {
		this.objectMapper = objectMapper;
		this.workspaceRepository = workspaceRepository;
		this.sessionPathCache = sessionPathCache;
	}

	@Override
	public SnapshotId createSnapshot(String originalFilePath, WorkspaceId workspaceId, TurnId turnId, TurnId rootTurnId,
			SessionId sessionId) {
		// fast-fail：turnId/rootTurnId 不应为 null（内部业务流程禁止 null 兜底）
		// null 会导致 rollbackByRootTurn 找不到快照，回退失效
		if (turnId == null) {
			throw new IllegalStateException("turnId must not be null");
		}
		if (rootTurnId == null) {
			throw new IllegalStateException("rootTurnId must not be null");
		}
		try {
			Path originalFile = Path.of(originalFilePath);
			// 新建文件场景：deleted=true 标记，回滚时删除文件还原"turn 开始前不存在"状态
			boolean deleted = !Files.isRegularFile(originalFile);
			String content = deleted ? null : Files.readString(originalFile);
			long size = deleted ? 0 : Files.size(originalFile);
			SnapshotId snapshotId = SnapshotId.create();
			long timestamp = System.currentTimeMillis();

			SnapshotData data = new SnapshotData(snapshotId, originalFilePath, timestamp, size, content, turnId,
					rootTurnId, sessionId, deleted);

			Path snapshotDir = sessionSnapshotsDir(cwdOf(workspaceId), sessionId);
			Files.createDirectories(snapshotDir);
			Path snapshotFile = snapshotDir.resolve(snapshotId.value() + SNAPSHOT_FILE_EXT);
			// ponytail: 复用 AtomicFileWriter 保证原子写（.tmp + ATOMIC_MOVE），避免崩溃留下半截 JSON
			AtomicFileWriter.atomicWrite(snapshotFile, objectMapper.writeValueAsString(data));

			log.info("[SNAPSHOT] 已创建快照: id={} file={} size={} turnId={} rootTurnId={} deleted={}", snapshotId,
					originalFilePath, size, turnId, rootTurnId, deleted);
			return snapshotId;
		}
		catch (IOException e) {
			throw new IllegalStateException("创建快照失败: " + originalFilePath, e);
		}
	}

	@Override
	public List<SnapshotEntry> listSnapshots(String originalFilePath, WorkspaceId workspaceId, SessionId sessionId) {
		// 按时间倒序（最新的在前），按 sessionId 隔离（前端文件历史面板按 session 展示）
		Path snapDir = sessionSnapshotsDir(cwdOf(workspaceId), sessionId);
		return scanDir(snapDir,
				data -> data.originalPath().equals(originalFilePath) && sessionId.equals(data.sessionId()),
				(a, b) -> Long.compare(b.timestamp(), a.timestamp()));
	}

	@Override
	public List<SnapshotEntry> listSnapshotsByRootTurn(TurnId rootTurnId, WorkspaceId workspaceId) {
		if (rootTurnId == null) {
			return List.of();
		}
		// 按时间升序（最早的在前——rollbackByRootTurn 依赖此顺序保证首次获胜）
		Comparator<SnapshotEntry> sort = Comparator.comparingLong(FileSnapshotPort.SnapshotEntry::timestamp);
		// rootTurnId 绑定主 session 的 turnId，子 session（subagent）的快照 rootTurnId 也指向主 session，
		// 故需递归遍历项目目录下所有 session 的快照目录匹配。
		Path projectDir = WorkspaceLayout.resolveProjectDir(cwdOf(workspaceId));
		if (!Files.isDirectory(projectDir)) {
			return List.of();
		}
		List<SnapshotEntry> entries = new ArrayList<>();
		try (Stream<Path> walk = Files.walk(projectDir)) {
			walk.filter(Files::isDirectory)
				.filter(WorkspaceLayout::isSnapshotsDir)
				.forEach(snapDir -> entries
					.addAll(scanDir(snapDir, data -> rootTurnId.equals(data.rootTurnId()), sort)));
		}
		catch (IOException e) {
			log.warn("[SNAPSHOT] 遍历项目目录扫描快照失败: {}", e.getMessage());
			return List.of();
		}
		entries.sort(sort);
		return entries;
	}

	/**
	 * 扫描单个快照目录并按条件过滤、排序。
	 * <p>
	 * ponytail: 抽取 listSnapshots / listSnapshotsByRootTurn 的公共扫描逻辑，
	 * 调用方仅提供过滤谓词和排序器。无效快照文件（JSON 解析失败）跳过并 debug 日志。
	 * </p>
	 * @param snapshotDir 快照目录
	 * @param filter 快照过滤谓词（返回 true 才加入结果）
	 * @param sort 结果排序器
	 * @return 过滤排序后的快照条目列表，目录不存在或扫描失败返回空列表
	 */
	private List<SnapshotEntry> scanDir(Path snapshotDir, Predicate<SnapshotData> filter,
			Comparator<SnapshotEntry> sort) {
		if (!Files.isDirectory(snapshotDir)) {
			return List.of();
		}
		List<SnapshotEntry> entries = new ArrayList<>();
		try (Stream<Path> files = Files.list(snapshotDir)) {
			files.filter(f -> f.toString().endsWith(SNAPSHOT_FILE_EXT)).forEach(f -> {
				try {
					SnapshotData data = objectMapper.readValue(Files.readString(f), SnapshotData.class);
					if (filter.test(data)) {
						entries.add(new SnapshotEntry(data.id(), data.originalPath(), data.timestamp(), data.size(),
								data.turnId(), data.rootTurnId(), data.sessionId(), data.deleted()));
					}
				}
				catch (Exception e) {
					log.debug("[SNAPSHOT] 跳过无效快照文件: {}", f);
				}
			});
		}
		catch (IOException e) {
			log.warn("[SNAPSHOT] 扫描快照目录失败: {}", e.getMessage());
			return List.of();
		}
		entries.sort(sort);
		return entries;
	}

	@Override
	public void rollback(SnapshotId snapshotId, WorkspaceId workspaceId) {
		try {
			Path snapshotFile = findSnapshotFile(cwdOf(workspaceId), snapshotId);
			if (snapshotFile == null) {
				throw new IllegalArgumentException("快照不存在: " + snapshotId);
			}

			SnapshotData data = objectMapper.readValue(Files.readString(snapshotFile), SnapshotData.class);
			Path originalFile = Path.of(data.originalPath());

			if (data.deleted()) {
				// 原文件不存在（新建文件场景），删除当前文件还原"turn 开始前不存在"状态
				Files.deleteIfExists(originalFile);
				log.info("[SNAPSHOT] 已回滚(删除新建文件): id={} file={}", snapshotId, data.originalPath());
			}
			else {
				// 原文件存在，确保父目录存在 + 恢复 content（复用 AtomicFileWriter 保证原子写）
				Path parent = originalFile.getParent();
				if (parent != null) {
					Files.createDirectories(parent);
				}
				// ponytail: 复用 AtomicFileWriter 保证原子写（.tmp + ATOMIC_MOVE），避免崩溃损坏用户文件
				AtomicFileWriter.atomicWrite(originalFile, data.content());
				log.info("[SNAPSHOT] 已回滚: id={} file={}", snapshotId, data.originalPath());
			}
		}
		catch (IOException e) {
			throw new IllegalStateException("回滚失败: " + snapshotId, e);
		}
	}

	@Override
	public int rollbackByRootTurn(TurnId rootTurnId, WorkspaceId workspaceId) {
		// listSnapshotsByRootTurn 保证按 timestamp 升序排序
		List<SnapshotEntry> entries = listSnapshotsByRootTurn(rootTurnId, workspaceId);
		if (entries.isEmpty()) {
			return 0;
		}
		// ponytail: 借鉴 opencode plan 函数首次获胜逻辑
		// 同一文件在同一个 rootTurnId 内可能有多个快照（无 Phase 1 去重）
		// 升序遍历，首次遇到的快照是 turn 开始前最早的版本，后续同文件快照跳过
		Set<String> rolledBackFiles = new HashSet<>();
		List<SnapshotId> snapshotIdsToDelete = new ArrayList<>();
		int count = 0;
		for (SnapshotEntry entry : entries) {
			if (rolledBackFiles.contains(entry.originalPath())) {
				// 该文件已回滚到最早版本，此快照多余，标记删除
				snapshotIdsToDelete.add(entry.id());
				continue;
			}
			// 失败抛 IllegalStateException，中断循环（已回滚的文件状态保留，用户可重试）
			rollback(entry.id(), workspaceId);
			rolledBackFiles.add(entry.originalPath());
			snapshotIdsToDelete.add(entry.id());
			count++;
		}
		// 所有 rollback 成功后，统一删除 snapshot 文件（修复孤儿累积）
		// rollback 失败时抛异常，snapshot 文件未被删除，用户可重试
		for (SnapshotEntry entry : entries) {
			deleteSnapshotFile(entry.id(), workspaceId, entry.sessionId());
		}
		log.info("[SNAPSHOT] 按 rootTurn 批量回滚完成: rootTurnId={} total={} rolledBack={}", rootTurnId, entries.size(),
				count);
		return count;
	}

	@Override
	public void deleteBySession(WorkspaceId workspaceId, SessionId sessionId) {
		// 快照按 session 物理隔离，删除该 session 的快照目录即可（目录不存在返回）
		Path snapshotDir = sessionSnapshotsDir(cwdOf(workspaceId), sessionId);
		if (!Files.isDirectory(snapshotDir)) {
			return;
		}
		try (Stream<Path> walk = Files.walk(snapshotDir)) {
			// 反向排序后逐个删除，先删子文件/子目录再删目录本身
			walk.sorted(Comparator.reverseOrder()).forEach(p -> {
				try {
					Files.deleteIfExists(p);
				}
				catch (IOException e) {
					log.warn("[SNAPSHOT] 删除快照文件失败: {}", p);
				}
			});
		}
		catch (IOException e) {
			log.warn("[SNAPSHOT] 按 session 删除快照目录失败: sessionId={} {}", sessionId, e.getMessage());
		}
	}

	/**
	 * 删除快照文件（清理孤儿快照，修复 truncateAtTurn 截断事件但 snapshot 文件残留问题）。
	 * <p>
	 * ponytail: 删除失败只 warn 不抛异常——snapshot 文件残留不影响功能（rollbackByRootTurn 已回滚文件内容）， 未来可加 GC
	 * 完整清理。天花板：失败时磁盘空间累积，但功能不受影响。
	 * </p>
	 * @param snapshotId 快照 ID
	 * @param workspaceId 工作区 ID
	 * @param sessionId 快照所属 session ID（定位 per-session 快照目录）
	 */
	private void deleteSnapshotFile(SnapshotId snapshotId, WorkspaceId workspaceId, SessionId sessionId) {
		try {
			Path snapshotDir = sessionSnapshotsDir(cwdOf(workspaceId), sessionId);
			Path snapshotFile = snapshotDir.resolve(snapshotId.value() + SNAPSHOT_FILE_EXT);
			Files.deleteIfExists(snapshotFile);
		}
		catch (IOException e) {
			log.warn("[SNAPSHOT] 删除快照文件失败: id={} {}", snapshotId, e.getMessage());
		}
	}

	/**
	 * 定位快照文件（跨所有 session 目录递归查找）。
	 * <p>
	 * 快照按 session 隔离存储，但 {@link #rollback} 端口只持有 {@link SnapshotId}，无法直接反推 session，
	 * 故递归遍历项目目录下所有 session 的快照目录，按文件名（{uuid}.json）匹配。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @param snapshotId 快照 ID
	 * @return 快照文件路径；未找到返回 null
	 */
	private Path findSnapshotFile(Path cwd, SnapshotId snapshotId) {
		Path projectDir = WorkspaceLayout.resolveProjectDir(cwd);
		if (!Files.isDirectory(projectDir)) {
			return null;
		}
		String targetName = snapshotId.value() + SNAPSHOT_FILE_EXT;
		try (Stream<Path> walk = Files.walk(projectDir)) {
			return walk.filter(Files::isRegularFile)
				.filter(f -> targetName.equals(f.getFileName().toString()))
				.findFirst()
				.orElse(null);
		}
		catch (IOException e) {
			log.warn("[SNAPSHOT] 遍历项目目录查找快照失败: id={} {}", snapshotId, e.getMessage());
			return null;
		}
	}

	/**
	 * 解析会话快照目录（主/子 session 统一入口，经 SessionPathCache 反查 parentSessionId）。
	 * @param cwd 工作区主工作目录
	 * @param sessionId 会话 ID
	 * @return 该 session 的快照目录
	 */
	private Path sessionSnapshotsDir(Path cwd, SessionId sessionId) {
		SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
		return WorkspaceLayout.snapshotsDir(cwd, sessionId, parentSid);
	}

	/**
	 * 通过 workspaceId 反查 cwd（带缓存）。
	 * @param workspaceId 工作区 ID
	 * @return 工作区主工作目录
	 * @throws IllegalStateException 工作区不存在
	 */
	private Path cwdOf(WorkspaceId workspaceId) {
		return cwdCache.computeIfAbsent(workspaceId,
				k -> workspaceRepository.findById(k)
					.orElseThrow(() -> new IllegalStateException("工作区不存在: " + k))
					.cwd());
	}

	/**
	 * 快照持久化数据（含文件内容，仅内部使用）。
	 *
	 * @param id 快照 ID
	 * @param originalPath 原始文件绝对路径
	 * @param timestamp 快照时间戳（毫秒）
	 * @param size 原文件大小（字节，deleted=true 时为 0）
	 * @param content 原文件内容（deleted=true 时为 null）
	 * @param turnId 关联的 turn ID（子 session 自己的 turnId，用于子 session 独立回退）
	 * @param rootTurnId 根 turn ID（主 session 的 turnId，用于父回退时级联回滚）
	 * @param sessionId 创建快照的 session ID（用于跨 session 隔离 listSnapshots）
	 * @param deleted 原文件是否不存在（true 表示原文件不存在，新建文件场景）
	 */
	private record SnapshotData(SnapshotId id, String originalPath, long timestamp, long size, String content,
			TurnId turnId, TurnId rootTurnId, SessionId sessionId, boolean deleted) {
	}

}
