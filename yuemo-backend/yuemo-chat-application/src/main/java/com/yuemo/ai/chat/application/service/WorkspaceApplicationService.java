package com.yuemo.ai.chat.application.service;

import java.nio.file.Path;
import java.util.List;

import com.yuemo.ai.chat.application.command.CreateWorkspaceCommand;
import com.yuemo.ai.chat.application.result.WorkspaceResult;
import com.yuemo.ai.chat.application.result.WorkspaceSummaryResult;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.configuration.AppContext;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.repository.ContextRepository;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.domain.port.sandbox.SandboxStatusPort;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

/**
 * 工作区应用服务。
 * <p>
 * 职责：编排工作区用例（创建、查询、删除、列出、切换），协调领域对象与仓储端口。 参考 TRAE Work CN / Codex 的设计： 工作区是独立的项目容器，用户必须先创建工作区，再在工作区内创建会话。
 * </p>
 * <p>
 * 工作区创建与切换流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["createWorkspace(cmd)"] --> B["Workspace.create(name, cwd)"]
 *     B --> C["workspaceRepository.save(workspace)"]
 *     C --> D["preheater.preheatProjectCaches(workspace)"]
 *     D --> E["返回 WorkspaceResult"]
 *
 *     F["switchWorkspace(targetId)"] --> G["findById(targetId)"]
 *     G -- 不存在 --> H["抛出 BusinessException(WORKSPACE_NOT_FOUND)"]
 *     G -- 存在 --> I["更新 currentWorkspaceId(context)"]
 *     I --> J["preheater.preheatProjectCaches(workspace)"]
 *     J --> K["返回 WorkspaceResult"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public final class WorkspaceApplicationService {

	private final WorkspaceRepository workspaceRepository;

	private final ContextRepository contextRepository;

	private final WorkspaceCachePreheater cachePreheater;

	private final SessionRepository sessionRepository;

	private final SessionApplicationService sessionApplicationService;

	private final SandboxStatusPort sandboxStatusPort;

	public WorkspaceApplicationService(WorkspaceRepository workspaceRepository, ContextRepository contextRepository,
			WorkspaceCachePreheater cachePreheater, SessionRepository sessionRepository,
			SessionApplicationService sessionApplicationService, SandboxStatusPort sandboxStatusPort) {
		this.workspaceRepository = workspaceRepository;
		this.contextRepository = contextRepository;
		this.cachePreheater = cachePreheater;
		this.sessionRepository = sessionRepository;
		this.sessionApplicationService = sessionApplicationService;
		this.sandboxStatusPort = sandboxStatusPort;
	}

	/**
	 * 创建工作区。
	 * <p>
	 * 创建后立即预热项目级目录与缓存(目录初始化 + skills/agents/rules/yuemoMd 懒加载), 与
	 * {@link #switchWorkspace} 行为对齐,避免首次访问时各 Loader 静默返回空 + 写入时才创建目录。
	 * </p>
	 */
	public WorkspaceResult createWorkspace(CreateWorkspaceCommand command) {
		// 幂等复用：按 cwd 原子查找或创建（仓储锁内 check-and-save，无并发窗口），同一 cwd 只会注册一个工作区
		Path cwd = Path.of(command.cwd());
		Workspace candidate = Workspace.create(command.name(), cwd);
		WorkspaceRepository.WorkspaceUpsert upsert = workspaceRepository.findOrCreateByCwd(cwd, candidate);
		// 仅本次新建才预热项目级缓存；复用的是既有工作区，其缓存已在首次创建/切换时预热过
		if (upsert.created()) {
			cachePreheater.preheatProjectCaches(upsert.workspace());
		}
		return toResult(upsert.workspace());
	}

	/** 查询所有工作区 */
	public List<WorkspaceResult> listWorkspaces() {
		return workspaceRepository.findAll().stream().map(this::toResult).toList();
	}

	/**
	 * 查询所有工作区摘要（含 session 计数），供前端启动时一次性加载。
	 * <p>
	 * 与 {@link #listWorkspaces} 的区别：本方法额外聚合主 session 数量，避免前端初始化阶段为每个 workspace 单独调用
	 * listSessions 端点。session 计数仅含主 session（不含子 session）。
	 * </p>
	 * <p>
	 * 单次调用内部为 N 次 countByWorkspace（N=workspace 数量），workspace 数量通常很小（个位数），可接受。
	 * </p>
	 * @return 工作区摘要列表（含 session 计数）
	 */
	public List<WorkspaceSummaryResult> listWorkspaceSummary() {
		return workspaceRepository.findAll().stream().map(ws -> {
			long count = sessionRepository.countByWorkspace(ws.id());
			return new WorkspaceSummaryResult(ws.id().value().toString(), ws.name(), ws.cwd().toString(), count);
		}).toList();
	}

	/**
	 * 删除工作区：级联删除所有 session + projects 数据目录 + workspaces.json 条目 + 清理 context 指针。
	 * <p>
	 * 删除顺序（任一步失败抛异常，已完成的物理删除不回滚——文件操作非事务性，但顺序保证 workspaces.json 最后改）：
	 * </p>
	 * <ol>
	 * <li>校验 workspace 存在</li>
	 * <li>级联删除该 workspace 下所有主 session（复用
	 * {@link SessionApplicationService#deleteSession}， 含关闭 runtime + 删
	 * events/meta/todos/snapshots/subagents + 清 EventBus 映射）</li>
	 * <li>{@link WorkspaceRepository#deleteById} 删除 projects 数据目录 + workspaces.json 条目 +
	 * 发布 {@code WorkspaceDeletedEvent}（infra 层清理 cwdCache）</li>
	 * <li>若删除的是当前激活 workspace，清空 context.json 的 currentWorkspaceId/currentSessionId
	 * （避免悬空指针导致下次启动告警）</li>
	 * </ol>
	 * @param id 工作区 ID
	 * @throws BusinessException 工作区不存在（errorCode={@link AppError#WORKSPACE_NOT_FOUND}）
	 */
	public void deleteWorkspace(WorkspaceId id) {
		// 先校验存在，避免静默删除不存在的资源返回 204 误导客户端
		Workspace workspace = workspaceRepository.findById(id)
			.orElseThrow(() -> new BusinessException(AppError.WORKSPACE_NOT_FOUND, id));
		// 级联删除该 workspace 下所有主 session（deleteSession 内部递归清理子 session）
		List<Session> sessions = sessionRepository.findAllByWorkspace(id);
		for (Session session : sessions) {
			sessionApplicationService.deleteSession(session.id(), id);
		}
		// 删除沙箱容器（stop + rm，彻底清理容器层）
		sandboxStatusPort.removeSandbox(workspace.cwd());
		// 删除 projects 数据目录 + workspaces.json 条目 + 发布 WorkspaceDeletedEvent
		workspaceRepository.deleteById(id);
		// 若删除的是当前激活 workspace，清空 context 指针避免悬空
		clearContextIfCurrent(id);
		log.info("[WORKSPACE] 工作区已删除: id={} sessionCount={}", id, sessions.size());
	}

	/**
	 * 若被删除的 workspace 是当前激活 workspace，清空 context.json 的 currentWorkspaceId 与
	 * currentSessionId（保留 lastCwd），避免下次启动时激活指针指向已删对象。
	 * <p>
	 * 使用 {@link ContextRepository#update} 原子操作，避免并发切换/删除时丢失更新。 未命中时返回同一引用，仓储层跳过持久化。
	 * </p>
	 */
	private void clearContextIfCurrent(WorkspaceId deletedId) {
		contextRepository.update(
				ctx -> deletedId.equals(ctx.currentWorkspaceId()) ? new AppContext(ctx.lastCwd(), null, null) : ctx);
	}

	/**
	 * 切换工作区：更新当前激活工作区 ID（持久化到 context.json 作为 SSOT）并预热新工作区 cwd 下的 skills/agents/rules
	 * 项目级缓存。
	 * <p>
	 * 旧工作区的项目级缓存保留（切回去时直接命中，无需重扫），仅预热新工作区。预热逻辑封装在
	 * {@link WorkspaceCachePreheater#preheatProjectCaches(Workspace)}，与启动预热共用。
	 * </p>
	 * @param id 目标工作区 ID
	 * @return 切换后的工作区信息
	 * @throws BusinessException 工作区不存在时抛出，errorCode={@link AppError#WORKSPACE_NOT_FOUND}
	 */
	public WorkspaceResult switchWorkspace(WorkspaceId id) {
		Workspace workspace = workspaceRepository.findById(id)
			.orElseThrow(() -> new BusinessException(AppError.WORKSPACE_NOT_FOUND, id));
		// 更新 currentWorkspaceId（SSOT 在 context.json，原子 read-modify-write）
		contextRepository.update(ctx -> ctx.merge(null, id, null));
		// 预热新工作区的项目级 skills/agents/rules 缓存（封装在 WorkspaceCachePreheater，与启动预热共用）
		cachePreheater.preheatProjectCaches(workspace);
		log.info("[WORKSPACE] 切换工作区: id={} cwd={}", id, workspace.cwd());
		return toResult(workspace);
	}

	private WorkspaceResult toResult(Workspace workspace) {
		return new WorkspaceResult(workspace.id(), workspace.name(), workspace.cwd().toString(),
				workspace.timestamps().createdAt(), workspace.timestamps().updatedAt());
	}

}
