package com.yuemo.ai.chat.infrastructure.persistence;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.yuemo.ai.chat.domain.event.WorkspaceDeletedEvent;
import com.yuemo.ai.chat.domain.model.shared.Timestamps;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * 基于 workspaces.json 的工作区仓储实现（策略 A：内存缓存 + 写时加锁持久化）。
 * <p>
 * 实现 domain 层的 {@link WorkspaceRepository} 端口。 所有 workspace 元信息集中存储在
 * ~/.yuemoagent/workspaces.json 文件中（用户级配置）， 不再为每个 workspace 创建独立 jsonl 文件。
 * </p>
 * <p>
 * <b>缓存策略</b>：首次访问时从 workspaces.json 加载到 {@link #cache}（volatile，不可变 List），
 * 后续 {@link #findById} / {@link #findAll} / {@link #findByCwd} 直接读内存，不读盘。
 * {@link #save} 和 {@link #deleteById} 在 {@link #writeLock} 保护下更新缓存并持久化，
 * 保证 read-modify-write 原子性。
 * </p>
 * <p>
 * 文件格式（JSON）：
 * </p>
 * <pre>
 * {"workspaces":[
 *   {"id":"...","name":"...","cwd":"...","additionalDirs":["..."],"settings":{...},"createdAt":"...","updatedAt":"..."}
 * ]}
 * </pre>
 * <p>
 * 写入策略：覆盖式写入 + 原子替换（先写临时文件，再 Files.move with ATOMIC_MOVE）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["save(workspace)"] --> B["writeLock.lock()"]
 *     B --> C["读取 cache 当前列表"]
 *     C --> D["替换或追加目标 workspace"]
 *     D --> E["更新 cache + 持久化"]
 *     E --> F["writeLock.unlock()"]
 *     G["findById(id)"] --> H["读取 cache（内存）"]
 *     H --> I["按 id 查找"]
 *     I --> J["返回 Optional"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public final class YuemoJsonlWorkspaceRepository implements WorkspaceRepository {

	/** workspaces.json 顶层字段名 */
	private static final String FIELD_WORKSPACES = "workspaces";

	/** workspace 字段名常量 */
	private static final String FIELD_ID = "id";

	private static final String FIELD_NAME = "name";

	private static final String FIELD_CWD = "cwd";

	private static final String FIELD_ADDITIONAL_DIRS = "additionalDirs";

	private static final String FIELD_CREATED_AT = "createdAt";

	private static final String FIELD_UPDATED_AT = "updatedAt";

	private final ObjectMapper objectMapper;

	private final ApplicationEventPublisher eventPublisher;

	/** 内存缓存（不可变 List），volatile 保证多线程可见性。首次访问时懒加载 */
	private volatile List<Workspace> cache;

	/** 保护 cache 读取 + 文件持久化的复合操作（read-modify-write） */
	private final ReentrantLock writeLock = new ReentrantLock();

	public YuemoJsonlWorkspaceRepository(ObjectMapper objectMapper, ApplicationEventPublisher eventPublisher) {
		this.objectMapper = objectMapper;
		this.eventPublisher = eventPublisher;
	}

	@Override
	public WorkspaceId save(Workspace workspace) {
		writeLock.lock();
		try {
			List<Workspace> all = loadAllInternal();
			// 替换已存在的或追加新的
			List<Workspace> updated = new ArrayList<>();
			boolean replaced = false;
			for (Workspace w : all) {
				if (w.id().equals(workspace.id())) {
					updated.add(workspace);
					replaced = true;
				}
				else {
					updated.add(w);
				}
			}
			if (!replaced) {
				updated.add(workspace);
			}
			updateCacheAndPersist(updated);
			return workspace.id();
		}
		finally {
			writeLock.unlock();
		}
	}

	@Override
	public WorkspaceUpsert findOrCreateByCwd(Path cwd, Workspace candidate) {
		// 在 writeLock 内完成 查重+保存，保证并发下同一 cwd 只会注册一个工作区
		writeLock.lock();
		try {
			Path normalized = cwd.toAbsolutePath().normalize();
			Workspace existing = loadAllInternal().stream()
				.filter(w -> w.cwd().equals(normalized))
				.findFirst()
				.orElse(null);
			if (existing != null) {
				return new WorkspaceUpsert(existing, false);
			}
			List<Workspace> updated = new ArrayList<>(loadAllInternal());
			updated.add(candidate);
			updateCacheAndPersist(updated);
			return new WorkspaceUpsert(candidate, true);
		}
		finally {
			writeLock.unlock();
		}
	}

	@Override
	public Optional<Workspace> findById(WorkspaceId id) {
		return loadAllInternal().stream().filter(w -> w.id().equals(id)).findFirst();
	}

	@Override
	public Optional<Workspace> findByCwd(Path cwd) {
		if (cwd == null) {
			return Optional.empty();
		}
		// 与 Workspace 构造器一致：规范化为绝对路径再比较，避免因 .. 或符号链接造成误判
		Path normalized = cwd.toAbsolutePath().normalize();
		return loadAllInternal().stream().filter(w -> w.cwd().equals(normalized)).findFirst();
	}

	@Override
	public List<Workspace> findAll() {
		return loadAllInternal();
	}

	@Override
	public void deleteById(WorkspaceId id) {
		writeLock.lock();
		try {
			List<Workspace> all = loadAllInternal();
			// 定位被删 workspace 的 cwd（用于删除 projects 目录）；不存在则幂等返回
			Workspace target = all.stream().filter(w -> w.id().equals(id)).findFirst().orElse(null);
			if (target == null) {
				return;
			}
			// 先删 projects 数据目录（events/meta/todos/snapshots/tool-output/workflows 等）：
			// 失败时 workspaces.json 尚未修改，整个删除抛异常回滚，用户可重试。
			// session 级文件已由 application 层 deleteSession 逐个清理，此处兜底删除项目级共享残留。
			// 注意：LLM HTTP 流量日志为全局文件（~/.yuemoagent/logs/llm-http/），不随 workspace 删除。
			deleteProjectDir(target.cwd());
			// 再删 workspaces.json 条目
			List<Workspace> updated = all.stream().filter(w -> !w.id().equals(id)).toList();
			updateCacheAndPersist(updated);
			// 发布删除事件：WorkspaceCwdResolver 监听清理 cwdCache，避免缓存残留
			eventPublisher.publishEvent(new WorkspaceDeletedEvent(id));
			log.info("[WORKSPACE] 已删除工作区元数据 + 项目数据目录: id={} cwd={}", id, target.cwd());
		}
		finally {
			writeLock.unlock();
		}
	}

	/**
	 * 递归删除 projects 数据目录（~/.yuemoagent/projects/&lt;sanitize(cwd)&gt;/）。
	 * <p>
	 * 包含该 workspace 的运行时数据：session 文件、subagents、snapshots、tool-output、workflows 等。 注意：LLM
	 * HTTP 流量日志为全局文件（~/.yuemoagent/logs/llm-http/），不随 workspace 删除。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @throws IllegalStateException 目录删除失败（IO 错误）
	 */
	private void deleteProjectDir(Path cwd) {
		deleteRecursively(WorkspaceLayout.resolveProjectDir(cwd));
	}

	/**
	 * 递归删除指定目录及其所有内容（反向排序：先删文件再删目录）。
	 * @param dir 待删除目录；不存在时静默返回
	 * @throws IllegalStateException 目录删除失败（IO 错误）
	 */
	private void deleteRecursively(Path dir) {
		if (!Files.exists(dir)) {
			return;
		}
		try (Stream<Path> walk = Files.walk(dir)) {
			walk.sorted(Comparator.reverseOrder()).forEach(p -> {
				try {
					Files.deleteIfExists(p);
				}
				catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			});
		}
		catch (IOException | UncheckedIOException e) {
			throw new IllegalStateException("删除目录失败: " + dir, e);
		}
	}

	// ============ 缓存与持久化 ============

	/**
	 * 获取缓存中的 workspace 列表（懒加载）。
	 * <p>
	 * 读操作不加锁：cache 是 volatile 不可变 List，读取线程要么看到 null（首次），要么看到完整列表。 首次为 null 时在 writeLock
	 * 内从文件加载。
	 * </p>
	 */
	private List<Workspace> loadAllInternal() {
		List<Workspace> cached = cache;
		if (cached != null) {
			return cached;
		}
		writeLock.lock();
		try {
			if (cache == null) {
				cache = List.copyOf(loadAllFromFile());
			}
			return cache;
		}
		finally {
			writeLock.unlock();
		}
	}

	/**
	 * 更新缓存并持久化到文件（调用方需持有 writeLock）。
	 * @param workspaces 新的完整 workspace 列表
	 */
	private void updateCacheAndPersist(List<Workspace> workspaces) {
		persist(workspaces);
		cache = List.copyOf(workspaces);
	}

	// ============ 文件 IO ============

	/** 从 workspaces.json 加载所有 workspace（不经过缓存） */
	private List<Workspace> loadAllFromFile() {
		Path file = WorkspaceLayout.workspacesFile();
		if (!Files.exists(file)) {
			return new ArrayList<>();
		}
		try {
			String content = Files.readString(file);
			if (content.isBlank()) {
				return new ArrayList<>();
			}
			ObjectNode root = (ObjectNode) objectMapper.readTree(content);
			if (!root.has(FIELD_WORKSPACES) || root.get(FIELD_WORKSPACES).isNull()) {
				return new ArrayList<>();
			}
			ArrayNode array = (ArrayNode) root.get(FIELD_WORKSPACES);
			List<Workspace> workspaces = new ArrayList<>();
			for (int i = 0; i < array.size(); i++) {
				try {
					workspaces.add(fromJson((ObjectNode) array.get(i)));
				}
				catch (Exception e) {
					log.warn("跳过损坏的 workspace 记录: index={}", i, e);
				}
			}
			return workspaces;
		}
		catch (IOException e) {
			throw new IllegalStateException("读取 workspaces.json 失败", e);
		}
	}

	/** 持久化所有 workspace 到 workspaces.json */
	private void persist(List<Workspace> workspaces) {
		Path file = WorkspaceLayout.workspacesFile();
		try {
			AtomicFileWriter.ensureDirectoryExists(file.getParent());
			ObjectNode root = objectMapper.createObjectNode();
			ArrayNode array = objectMapper.createArrayNode();
			for (Workspace w : workspaces) {
				array.add(toJson(w));
			}
			root.set(FIELD_WORKSPACES, array);
			String json = objectMapper.writeValueAsString(root);
			AtomicFileWriter.atomicWrite(file, json);
		}
		catch (IOException e) {
			throw new IllegalStateException("保存 workspaces.json 失败", e);
		}
	}

	/** 将 Workspace 序列化为 JSON 节点 */
	private ObjectNode toJson(Workspace workspace) {
		ObjectNode node = objectMapper.createObjectNode();
		node.put(FIELD_ID, workspace.id().toString());
		node.put(FIELD_NAME, workspace.name());
		node.put(FIELD_CWD, workspace.cwd().toString());
		ArrayNode dirsNode = objectMapper.createArrayNode();
		for (Path dir : workspace.additionalDirs()) {
			dirsNode.add(dir.toString());
		}
		node.set(FIELD_ADDITIONAL_DIRS, dirsNode);
		node.put(FIELD_CREATED_AT, workspace.timestamps().createdAt().toString());
		node.put(FIELD_UPDATED_AT, workspace.timestamps().updatedAt().toString());
		return node;
	}

	/** 从 JSON 节点反序列化为 Workspace */
	private Workspace fromJson(ObjectNode node) {
		WorkspaceId id = WorkspaceId.of(node.get(FIELD_ID).asString());
		String name = node.get(FIELD_NAME).asString();
		Path cwd = Path.of(node.get(FIELD_CWD).asString());
		Set<Path> additionalDirs = parseAdditionalDirs(node);
		Instant createdAt = Instant.parse(node.get(FIELD_CREATED_AT).asString());
		Instant updatedAt = Instant.parse(node.get(FIELD_UPDATED_AT).asString());
		return Workspace.reconstitute(id, name, cwd, additionalDirs, Timestamps.of(createdAt, updatedAt));
	}

	/** 解析附加目录集合 */
	private Set<Path> parseAdditionalDirs(ObjectNode node) {
		Set<Path> dirs = new LinkedHashSet<>();
		if (node.has(FIELD_ADDITIONAL_DIRS) && !node.get(FIELD_ADDITIONAL_DIRS).isNull()) {
			ArrayNode dirsNode = (ArrayNode) node.get(FIELD_ADDITIONAL_DIRS);
			for (int i = 0; i < dirsNode.size(); i++) {
				dirs.add(Path.of(dirsNode.get(i).asString()));
			}
		}
		return dirs;
	}

}
