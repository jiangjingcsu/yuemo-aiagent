package com.yuemo.ai.chat.application.task;

import java.time.Duration;
import java.time.Instant;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;

import lombok.extern.slf4j.Slf4j;

/**
 * 不活跃 session 定时两阶段保留（retention）执行器 —— 自动归档 + 物理删除。
 * <p>
 * <b>设计动机</b>：对齐 Claude Code 的 30 天不活跃 session 机制，但采用「先归档、后删除」两阶段策略，
 * 避免直接删除丢失对话历史的差体验：
 * <ul>
 * <li><b>第一阶段 · 自动归档</b>：超期 session 仅将 status 置为 ARCHIVED（{@code Session.archive()}），
 * 事件流、快照、todos、per-session tool-output 外置文件等数据全部保留，用户可随时在会话列表
 * 「已归档」中手动恢复。</li>
 * <li><b>第二阶段 · 物理删除</b>：进一步超期的 session（含已归档）连同全部数据彻底清除，作为磁盘占用
 * 的硬上限，避免外置文件无限累积（事件流、快照、todos、tool-output 目录一并回收，杜绝「只有指针
 * 没有文件」的悬空引用）。</li>
 * </ul>
 * </p>
 *
 * <p>
 * <b>调度策略</b>：启动后 1 小时开始首次扫描，之后每小时扫描一次。两个保留天数均由前端「压缩」设置页
 * 配置（{@code chat.compaction} 段）：0=关闭对应阶段；&gt;0=按「最近 N 天内未活跃
 * （{@code timestamps().updatedAt()} 早于阈值）」判定。默认归档 30 天（对齐 Claude Code）、删除 180 天。
 * 归档阶段只处理活跃 session（已归档不重复处理）；删除阶段处理所有超期 session（含已归档），作为硬上限。
 * </p>
 *
 * <p>
 * <b>编排</b>：归档统一委托 {@link SessionApplicationService#archiveSession}，删除统一委托
 * {@link SessionApplicationService#deleteSession}，均与手动操作走同一入口，保证自动/手动规则一致。
 * </p>
 *
 * <p>
 * <b>容错</b>：单条 session 处理失败只记录日志不阻断整体扫描。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["@Scheduled 每小时触发"] --> B["读取 archiveDays / deleteDays"]
 *     B --> C{"archiveDays > 0?"}
 *     C -- 否 --> H{"deleteDays > 0?"}
 *     C -- 是 --> D["cutoffA = now - archiveDays，遍历主 session"]
 *     D --> E{"isActive 且 updatedAt < cutoffA?"}
 *     E -- 是 --> F["archiveSession 自动归档（仅改 status）"]
 *     F --> D
 *     E -- 否 --> D
 *     D --> H
 *     H -- 否 --> Z["跳过（两阶段均关闭）"]
 *     H -- 是 --> I["cutoffD = now - deleteDays，遍历主 session"]
 *     I --> J{"updatedAt < cutoffD?"}
 *     J -- 是 --> K["deleteSession 物理删除（含全部数据）"]
 *     K --> I
 *     J -- 否 --> I
 *     I --> Z
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class SessionInactiveCleanupTask {

	/** 扫描间隔：每小时一次（对齐旧 ToolOutputCleanup 的 SCAN_INTERVAL_MS） */
	private static final long SCAN_INTERVAL_MS = 3600_000L;

	private final WorkspaceRepository workspaceRepository;

	private final SessionRepository sessionRepository;

	private final BusinessConfigPort businessConfigPort;

	private final SessionApplicationService sessionApplicationService;

	public SessionInactiveCleanupTask(WorkspaceRepository workspaceRepository, SessionRepository sessionRepository,
			BusinessConfigPort businessConfigPort, SessionApplicationService sessionApplicationService) {
		this.workspaceRepository = workspaceRepository;
		this.sessionRepository = sessionRepository;
		this.businessConfigPort = businessConfigPort;
		this.sessionApplicationService = sessionApplicationService;
	}

	/**
	 * 定时执行两阶段保留（retention）。
	 * <p>
	 * 启动后延迟 1 小时执行首次扫描，之后每小时扫描一次。两阶段独立配置：
	 * </p>
	 * <ul>
	 * <li><b>自动归档</b>（{@code sessionInactiveArchiveDays}）：将最近 N 天内未活跃的活跃 session 归档
	 * （仅改状态，数据全保留，可手动恢复）。0=关闭</li>
	 * <li><b>物理删除</b>（{@code sessionInactiveDeleteDays}）：将最近 N 天内未活跃（含已归档）的 session
	 * 连同全部数据彻底清除（磁盘硬上限）。0=关闭</li>
	 * </ul>
	 */
	@Scheduled(fixedRate = SCAN_INTERVAL_MS, initialDelay = SCAN_INTERVAL_MS)
	public void cleanup() {
		ChatSettings.Compaction compaction = businessConfigPort.current().chat().compaction();
		int archived = archiveInactiveSessions(compaction.sessionInactiveArchiveDays());
		int deleted = deleteInactiveSessions(compaction.sessionInactiveDeleteDays());
		if (archived > 0 || deleted > 0) {
			log.info("[SESSION_RETENTION] 本次扫描完成: 自动归档 {} 个、物理删除 {} 个不活跃 session", archived, deleted);
		}
		else {
			log.debug("[SESSION_RETENTION] 本次扫描完成: 无不活跃 session 需处理");
		}
	}

	/**
	 * 第一阶段：自动归档不活跃的活跃 session。
	 * @param archiveDays 归档保留天数，&lt;=0 表示关闭该阶段
	 * @return 本次归档数
	 */
	private int archiveInactiveSessions(Integer archiveDays) {
		if (archiveDays <= 0) {
			log.debug("[SESSION_RETENTION] 自动归档已关闭（sessionInactiveArchiveDays={}），跳过归档阶段", archiveDays);
			return 0;
		}
		Instant cutoff = Instant.now().minus(Duration.ofDays(archiveDays));
		int archived = 0;
		for (Workspace workspace : workspaceRepository.findAll()) {
			for (Session session : sessionRepository.findAllByWorkspace(workspace.id())) {
				// 仅归档仍活跃的 session：已归档的跳过（archive() 对非 ACTIVE 状态会抛错），避免重复归档
				if (session.isActive() && session.timestamps().updatedAt().isBefore(cutoff)) {
					try {
						sessionApplicationService.archiveSession(session.id(), workspace.id());
						archived++;
					}
					catch (RuntimeException e) {
						// 单条归档失败不阻断整体扫描
						log.warn("[SESSION_RETENTION] 自动归档不活跃 session 失败: sessionId={} err={}", session.id(),
								e.getMessage());
					}
				}
			}
		}
		return archived;
	}

	/**
	 * 第二阶段：物理删除不活跃的 session（含已归档，作为磁盘硬上限）。
	 * @param deleteDays 物理删除保留天数，&lt;=0 表示关闭该阶段（永不删除）
	 * @return 本次删除数
	 */
	private int deleteInactiveSessions(Integer deleteDays) {
		if (deleteDays <= 0) {
			log.debug("[SESSION_RETENTION] 物理删除已关闭（sessionInactiveDeleteDays={}），跳过删除阶段", deleteDays);
			return 0;
		}
		Instant cutoff = Instant.now().minus(Duration.ofDays(deleteDays));
		int deleted = 0;
		for (Workspace workspace : workspaceRepository.findAll()) {
			for (Session session : sessionRepository.findAllByWorkspace(workspace.id())) {
				if (session.timestamps().updatedAt().isBefore(cutoff)) {
					try {
						sessionApplicationService.deleteSession(session.id(), workspace.id());
						deleted++;
					}
					catch (RuntimeException e) {
						// 单条删除失败不阻断整体扫描
						log.warn("[SESSION_RETENTION] 物理删除不活跃 session 失败: sessionId={} err={}", session.id(),
								e.getMessage());
					}
				}
			}
		}
		return deleted;
	}

}