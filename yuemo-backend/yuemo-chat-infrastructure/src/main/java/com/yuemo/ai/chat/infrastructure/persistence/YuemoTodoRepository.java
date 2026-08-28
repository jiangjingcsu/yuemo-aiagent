package com.yuemo.ai.chat.infrastructure.persistence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.configuration.TodoItem;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.repository.TodoRepository;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Todo 任务清单持久化服务（{@link TodoRepository} 的基础设施层实现）。
 * <p>
 * 每个会话维护一份独立的 todo 列表，存储在 {@code ~/.yuemoagent/projects/<sanitize(cwd)>/<sessionId>.todos.json}
 * 文件中，与 {@code .meta.json} 和 {@code .events.jsonl} 文件平级。
 * </p>
 *
 * <p>
 * <b>覆盖式写入</b>：每次 {@link #save} 调用原子地替换整个文件（写临时文件 + ATOMIC_MOVE）， 与 LLM 传入完整列表的"覆盖式更新"语义一致。
 * turn 开始时编排器调用 {@link #save} 传入空列表即可清空上一 turn 的任务。
 * </p>
 *
 * <p>
 * 路径定位：port 方法签名只持有 {@link WorkspaceId}（DDD 聚合根间只引用标识）， 本实现注入
 * {@link WorkspaceRepository} 按 id 查 cwd，并以 {@link #cwdCache} 缓存（workspace.cwd 不可变，缓存永效）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TB
 *     A["save(workspaceId, sessionId, todos)"] --> B["cwdOf(workspaceId) 查 cwd"]
 *     B --> C["序列化为 JSON"]
 *     C --> D["写入临时文件 .tmp"]
 *     D --> E["Files.move ATOMIC_MOVE 原子替换"]
 *     E --> F["完成"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class YuemoTodoRepository implements TodoRepository {

	private final ObjectMapper mapper;

	/** 用于按 WorkspaceId 查询 cwd（port 签名只持有 id，目录名需要 cwd 转义） */
	private final WorkspaceRepository workspaceRepository;

	/** 用于按 sessionId 反查 parentSessionId（定位子 session 的 todo 文件路径） */
	private final SessionPathCache sessionPathCache;

	/** WorkspaceId -> cwd 缓存。workspace.cwd 不可变，缓存永效，避免每次路径解析都读 workspaces.json */
	private final Map<WorkspaceId, Path> cwdCache = new ConcurrentHashMap<>();

	public YuemoTodoRepository(ObjectMapper mapper, WorkspaceRepository workspaceRepository,
			SessionPathCache sessionPathCache) {
		this.mapper = mapper;
		this.workspaceRepository = workspaceRepository;
		this.sessionPathCache = sessionPathCache;
	}

	/**
	 * 按 WorkspaceId 解析 cwd（带缓存）。
	 * <p>
	 * port 方法签名只持有 {@link WorkspaceId}（DDD 聚合根间只引用标识）， 但项目目录名以 cwd 转义生成，需要 cwd 才能定位路径。
	 * 通过注入的 {@link WorkspaceRepository} 查询，并以 {@link #cwdCache} 缓存（cwd 不可变，无失效问题）。
	 * </p>
	 * @param workspaceId 工作区 ID
	 * @return 工作区主工作目录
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

	@Override
	public List<TodoItem> load(WorkspaceId workspaceId, SessionId sessionId) {
		Path file = resolveTodoFile(workspaceId, sessionId);
		if (!Files.exists(file)) {
			return new ArrayList<>();
		}
		try {
			String json = Files.readString(file, StandardCharsets.UTF_8);
			if (json.isBlank()) {
				return new ArrayList<>();
			}
			return mapper.readValue(json, new TypeReference<>() {
			});
		}
		catch (IOException e) {
			log.warn("[TODO-LOAD] 读取 todo 文件失败，返回空列表: workspaceId={} sessionId={} file={}", workspaceId, sessionId,
					file, e);
			return new ArrayList<>();
		}
	}

	@Override
	public void save(WorkspaceId workspaceId, SessionId sessionId, List<TodoItem> todos) {
		if (todos == null) {
			throw new IllegalArgumentException("todos 不能为 null");
		}

		Path file = resolveTodoFile(workspaceId, sessionId);
		try {
			AtomicFileWriter.ensureDirectoryExists(file.getParent());
			String json = mapper.writeValueAsString(todos);
			AtomicFileWriter.atomicWrite(file, json);
		}
		catch (IOException e) {
			throw new IllegalStateException("写入 todo 文件失败: " + file, e);
		}
	}

	@Override
	public void delete(WorkspaceId workspaceId, SessionId sessionId) {
		Path file = resolveTodoFile(workspaceId, sessionId);
		try {
			Files.deleteIfExists(file);
		}
		catch (IOException e) {
			throw new IllegalStateException("删除 todo 文件失败: " + file, e);
		}
	}

	/**
	 * 解析会话 todo 文件路径（按 session 隔离，主/子 session 统一入口）。
	 * <p>
	 * 通过 {@link SessionPathCache} 反查 parentSessionId，定位子 session 的 todo 文件。
	 * </p>
	 * @param workspaceId 工作区 ID
	 * @param sessionId 会话 ID
	 * @return todo 文件路径
	 */
	private Path resolveTodoFile(WorkspaceId workspaceId, SessionId sessionId) {
		SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
		return WorkspaceLayout.resolveTodoFile(cwdOf(workspaceId), sessionId, parentSid);
	}

}
