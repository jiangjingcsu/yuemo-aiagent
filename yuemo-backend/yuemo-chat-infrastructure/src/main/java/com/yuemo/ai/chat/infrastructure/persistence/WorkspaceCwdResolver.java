package com.yuemo.ai.chat.infrastructure.persistence;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.yuemo.ai.chat.domain.event.WorkspaceDeletedEvent;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * WorkspaceId→cwd 反查器（infra 层共享组件）。
 * <p>
 * 职责：统一 WorkspaceId→cwd 反查与永效缓存，供 infra 层 Repository/Service 复用。 port 方法签名只持有
 * {@link WorkspaceId}（DDD 聚合根间只引用标识），但项目目录名以 cwd 转义生成， 需要 cwd 才能定位路径。
 * </p>
 *
 * <p>
 * 缓存语义：{@link Workspace#cwd()} 不可变，故缓存永效，避免每次路径解析都读 workspaces.json。
 * </p>
 *
 * <p>
 * ponytail: 选 {@link ConcurrentHashMap} + {@code computeIfAbsent} 而非 {@code synchronized}—— 读多写少，
 * {@code computeIfAbsent} 对已存在 key 无锁，命中路径零开销。
 * 缓存失效：workspace 删除时由 {@code YuemoJsonlWorkspaceRepository} 发布 {@link WorkspaceDeletedEvent}，
 * 本类通过 {@code @EventListener} 监听该事件自动调用 {@link #remove(WorkspaceId)}， 无需调用方显式清理。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Caller as infra 调用方
 *     participant Resolver as WorkspaceCwdResolver
 *     participant Repo as WorkspaceRepository
 *     participant Cache as cwdCache
 *
 *     Caller->>Resolver: cwdOf(workspaceId)
 *     alt 缓存命中
 *         Resolver->>Cache: computeIfAbsent（已存在 key，无锁读）
 *         Cache-->>Resolver: Path
 *         Resolver-->>Caller: 直接返回 cwd
 *     else 首次访问（缓存未命中）
 *         Resolver->>Repo: findById(workspaceId)
 *         Repo-->>Resolver: Workspace
 *         Resolver->>Cache: 写入 cwdCache
 *         Resolver-->>Caller: 返回 ws.cwd()
 *     end
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class WorkspaceCwdResolver {

	private final WorkspaceRepository workspaceRepository;

	/** WorkspaceId -> cwd 缓存。workspace.cwd 不可变，缓存永效，避免每次路径解析都读 workspaces.json */
	private final Map<WorkspaceId, Path> cwdCache = new ConcurrentHashMap<>();

	public WorkspaceCwdResolver(WorkspaceRepository workspaceRepository) {
		this.workspaceRepository = workspaceRepository;
	}

	/**
	 * 按 WorkspaceId 解析 cwd（带永效缓存）。
	 * <p>
	 * port 方法签名只持有 {@link WorkspaceId}（DDD 聚合根间只引用标识）， 但项目目录名以 cwd 转义生成，需要 cwd 才能定位路径。
	 * 通过注入的 {@link WorkspaceRepository} 查询，并以 {@link #cwdCache} 缓存（cwd 不可变，无失效问题）。
	 * </p>
	 * @param workspaceId 工作区 ID
	 * @return 工作区主工作目录
	 * @throws IllegalArgumentException workspaceId 为 null
	 * @throws IllegalStateException 工作区不存在
	 */
	public Path cwdOf(WorkspaceId workspaceId) {
		if (workspaceId == null) {
			throw new IllegalArgumentException("工作区 ID 不能为空");
		}
		return cwdCache.computeIfAbsent(workspaceId, k -> {
			Workspace ws = workspaceRepository.findById(k).orElseThrow(() -> new IllegalStateException("工作区不存在: " + k));
			return ws.cwd();
		});
	}

	/**
	 * 移除指定 workspaceId 的缓存项。
	 * <p>
	 * workspace 删除时调用，避免缓存残留导致后续访问返回已失效的 cwd。
	 * @param workspaceId 工作区 ID
	 */
	public void remove(WorkspaceId workspaceId) {
		if (workspaceId != null) {
			cwdCache.remove(workspaceId);
		}
	}

	/**
	 * 监听 Workspace 删除事件，自动清理对应 workspaceId 的 cwd 缓存。
	 * <p>
	 * 由 {@code YuemoJsonlWorkspaceRepository.deleteById} 发布 {@link WorkspaceDeletedEvent}
	 * 触发， 解耦 Repository 与本类之间的构造期循环依赖（原 Repository 直接注入本类形成二节点环）。
	 * </p>
	 * @param event 工作区删除事件
	 */
	@EventListener
	public void onWorkspaceDeleted(WorkspaceDeletedEvent event) {
		remove(event.workspaceId());
	}

}
