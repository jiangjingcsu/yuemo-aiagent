package com.yuemo.ai.chat.infrastructure.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 会话路径缓存 -- infra 层内部组件（纯内存，不持久化）。
 * <p>
 * 解决 jsonl 实现下"仅凭 sessionId 定位路径"的问题：
 * </p>
 * <ul>
 * <li>{@link #lookupWorkspaceId}：反查 sessionId 所属 workspaceId</li>
 * <li>{@link #lookupParentSessionId}：反查 sessionId 的父 session（主 session 返回 null）</li>
 * <li>{@link #findChildren}：列出指定父 session 下的所有子 sessionId</li>
 * </ul>
 * <p>
 * 启动后首次访问时触发全量扫描所有 workspace 目录的 meta.json 重建缓存（懒加载 + double-check
 * locking）。后续 {@link #upsert} 在 saveMeta 时同步更新，{@link #remove} 在 deleteMetaById 时同步清理。
 * </p>
 * <p>
 * 不暴露到 domain 层，仅在 infra 层内部使用。sqlite 实现下本组件不需要（sessionId 是主键）。
 * </p>
 * <p>
 * 选 {@link ReentrantLock} 而非 {@code synchronized}：本组件的 {@link #ensureFullyLoaded}
 * 被 {@link YuemoJsonlEventStore#append} 调用，而 append 由 {@code EventBus.publishBatch}
 * 在 chat-stream 虚拟线程上触发（HTTP 线程的 loadAfter/currentVersion 路径同样路过）。
 * {@code synchronized} 在持锁阻塞时会 <b>pin</b> 虚拟线程到载体线程，rebuild 内部含
 * {@link Files#walk} 递归扫描 + {@link Files#readString} 文件读等阻塞 IO，pinning 持续可能数秒；
 * {@link ReentrantLock} 不触发 pinning。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Caller as infra 调用方
 *     participant Cache as SessionPathCache
 *     participant Repo as WorkspaceRepository
 *     participant FS as 文件系统
 *
 *     Caller->>Cache: lookupWorkspaceId(sid)
 *     Cache->>Cache: ensureFullyLoaded()
 *     alt 首次访问（fullyLoaded=false）
 *         Cache->>Repo: findAll()
 *         Repo-->>Cache: List<Workspace>
 *         loop 每个 workspace
 *             Cache->>FS: Files.walk(projectDir)
 *             FS-->>Cache: 所有 .meta.json 文件（含 subagents/ 子目录）
 *             Cache->>Cache: 解析 JSON 提取 sid/wid/parentSid 入缓存
 *         end
 *         Cache->>Cache: fullyLoaded=true
 *     end
 *     Cache-->>Caller: WorkspaceId
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class SessionPathCache {

	private final WorkspaceRepository workspaceRepository;

	private final ObjectMapper objectMapper;

	/** sessionId -> {workspaceId, parentSessionId} */
	private final Map<SessionId, Entry> cache = new ConcurrentHashMap<>();

	private volatile boolean fullyLoaded = false;

	/**
	 * rebuild 互斥锁。
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：rebuild 内含大量文件 IO，虚拟线程上
	 * synchronized 会 pin 载体线程，详见类注释。
	 * </p>
	 */
	private final ReentrantLock rebuildLock = new ReentrantLock();

	public SessionPathCache(WorkspaceRepository workspaceRepository, ObjectMapper objectMapper) {
		this.workspaceRepository = workspaceRepository;
		this.objectMapper = objectMapper;
	}

	/**
	 * 缓存条目。
	 *
	 * @param workspaceId 工作区 ID
	 * @param parentSessionId 父会话 ID（主 session 为 null）
	 */
	public record Entry(WorkspaceId workspaceId, SessionId parentSessionId) {
	}

	/** 查询 sessionId 对应的 workspaceId */
	public WorkspaceId lookupWorkspaceId(SessionId sessionId) {
		ensureFullyLoaded();
		Entry e = cache.get(sessionId);
		if (e == null) {
			throw new IllegalStateException("会话不存在于缓存: " + sessionId);
		}
		return e.workspaceId();
	}

	/** 查询 sessionId 对应的 parentSessionId（主 session 返回 null） */
	public SessionId lookupParentSessionId(SessionId sessionId) {
		ensureFullyLoaded();
		Entry e = cache.get(sessionId);
		if (e == null) {
			throw new IllegalStateException("会话不存在于缓存: " + sessionId);
		}
		return e.parentSessionId();
	}

	/** 查询指定父 session 的所有子 session ID */
	public List<SessionId> findChildren(SessionId parentSessionId) {
		ensureFullyLoaded();
		return cache.entrySet()
			.stream()
			.filter(e -> parentSessionId.equals(e.getValue().parentSessionId()))
			.map(Map.Entry::getKey)
			.toList();
	}

	/** saveMeta 时更新缓存 */
	public void upsert(Session session) {
		cache.put(session.id(), new Entry(session.workspaceId(), session.parentSessionId()));
	}

	/** deleteById 时删除缓存项 */
	public void remove(SessionId sessionId) {
		cache.remove(sessionId);
	}

	/**
	 * 确保缓存已全量加载。
	 * <p>
	 * 启动后首次访问时触发全量扫描（懒加载），double-check locking 保证多线程下只扫描一次。
	 * </p>
	 */
	private void ensureFullyLoaded() {
		if (fullyLoaded) {
			return;
		}
		rebuildLock.lock();
		try {
			if (fullyLoaded) {
				return;
			}
			rebuild();
			fullyLoaded = true;
		}
		finally {
			rebuildLock.unlock();
		}
	}

	/**
	 * 全量扫描所有 workspace 目录重建缓存。
	 * <p>
	 * ponytail: 使用 {@link Files#walk} 递归扫描，覆盖主 session meta（&lt;sid&gt;.meta.json 顶层） 与子
	 * session meta（&lt;parentSid&gt;/subagents/&lt;childSid&gt;.meta.json 嵌套）。
	 * 天花板：项目目录下文件数 O(n)，全量扫描成本与 session 总数线性相关，但启动后只扫一次，可接受。后续若 session 数量巨大可加索引文件。
	 * </p>
	 */
	private void rebuild() {
		log.info("[SessionPathCache] 开始全量扫描重建缓存");
		int count = 0;
		for (Workspace ws : workspaceRepository.findAll()) {
			Path projectDir = WorkspaceLayout.resolveProjectDir(ws.cwd());
			if (!Files.exists(projectDir)) {
				continue;
			}
			// 递归扫描：覆盖顶层 meta 与 subagents/ 子目录下的 meta
			try (Stream<Path> walk = Files.walk(projectDir)) {
				List<Path> metaFiles = walk.filter(WorkspaceLayout::isMetaFile).toList();
				for (Path metaFile : metaFiles) {
					try {
						String json = Files.readString(metaFile);
						JsonNode node = objectMapper.readTree(json);
						SessionId sid = SessionId.of(node.get("id").asString());
						WorkspaceId wid = WorkspaceId.of(node.get("workspaceId").asString());
						// 子 session 的父侧关系持久化在 parentInfo 对象内（父 session 无 parentInfo 字段）
						JsonNode parentInfo = node.get("parentInfo");
						JsonNode parent = (parentInfo != null && !parentInfo.isNull())
								? parentInfo.get("parentSessionId") : null;
						SessionId pid = (parent != null && !parent.isNull()) ? SessionId.of(parent.asString()) : null;
						cache.put(sid, new Entry(wid, pid));
						count++;
					}
					catch (Exception e) {
						log.warn("[SessionPathCache] 跳过损坏的 meta 文件: {}", metaFile, e);
					}
				}
			}
			catch (IOException e) {
				log.warn("[SessionPathCache] 扫描 workspace 目录失败: {}", ws.cwd(), e);
			}
		}
		log.info("[SessionPathCache] 全量扫描完成，加载了 {} 个 session", count);
	}

}
