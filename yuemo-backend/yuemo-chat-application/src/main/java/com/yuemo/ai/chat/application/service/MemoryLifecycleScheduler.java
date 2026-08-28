package com.yuemo.ai.chat.application.service;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.memory.MemoryStateStore;

import lombok.extern.slf4j.Slf4j;

/**
 * 记忆生命周期调度器 —— 定时执行保留评分计算、过期清理与蒸馏检查。
 * <p>
 * <b>桌面端调度形态</b>：不使用凌晨 cron（桌面端应用白天运行、夜间关机，凌晨 cron 永远错过且 {@code @Scheduled} 无 missed-fire
 * 补偿）。改为运行期 fixedDelay 检查（每 1 小时一次，仅读状态文件 比较时间戳，近零成本）+ 「距上次成功执行 &ge; 24
 * 小时才真正执行」的每日任务语义；fixedDelay 在应用 启动后立即首跑，开机即补跑错过的任务（启动补偿）。
 * </p>
 * <p>
 * 三类每日任务（单次检查内按「归档 → 蒸馏 → 清理」顺序执行，对齐原 cron 时序 3:00/3:30/4:00）：
 * <ul>
 * <li>保留评分计算 + 自动归档</li>
 * <li>蒸馏检查（ACTIVE 过多或长期未蒸馏）</li>
 * <li>物理清理已删除超过阈值的记忆（不可恢复）</li>
 * </ul>
 * <p>
 * 任务执行时间基线持久化在 {@link MemoryStateStore}（记忆存储目录），重启不丢；阈值参数通过 {@link BusinessConfigPort}
 * 合并后的 memory.lifecycle 段读取（yml 默认 + settings.json 覆盖项）， <b>PATCH
 * 后即时生效</b>（每次任务执行读取最新值，无需重启）。
 * </p>
 */
@Slf4j
@Component
public class MemoryLifecycleScheduler {

	/** 运行期检查间隔（1 小时）：仅读状态文件比较时间戳，近零成本 */
	private static final long CHECK_INTERVAL_HOURS = 1;

	/** 每日任务最小执行间隔 */
	private static final Duration DAILY_INTERVAL = Duration.ofDays(1);

	private final MemoryOperations memoryOperations;

	private final MemoryDistillCoordinator distillCoordinator;

	private final BusinessConfigPort configPort;

	private final MemoryStateStore stateStore;

	public MemoryLifecycleScheduler(MemoryOperations memoryOperations, MemoryDistillCoordinator distillCoordinator,
			BusinessConfigPort configPort, MemoryStateStore stateStore) {
		this.memoryOperations = memoryOperations;
		this.distillCoordinator = distillCoordinator;
		this.configPort = configPort;
		this.stateStore = stateStore;
	}

	/** 当前生效的 lifecycle 配置（merge 后必非 null，字段值由 yml 完整默认保证） */
	private ChatSettings.MemorySection.Lifecycle lifecycle() {
		return configPort.current().memory().lifecycle();
	}

	/**
	 * 运行期生命周期检查（fixedDelay，启动后立即首跑 → 天然含开机补偿）。
	 * <p>
	 * 按顺序执行到期的每日任务并持久化执行时间；任务内部自捕获异常（视为本周期已尝试，次日重试）， 不因单任务失败跳过后续任务。
	 * </p>
	 */
	@Scheduled(fixedDelay = CHECK_INTERVAL_HOURS, timeUnit = TimeUnit.HOURS)
	public void runLifecycleCheck() {
		MemoryStateStore.State state = stateStore.load();
		Instant now = Instant.now();
		if (due(state.archiveRunAt(), now)) {
			doArchive();
			state = state.withArchiveRunAt(Instant.now());
		}
		if (due(state.distillRunAt(), now)) {
			doDistillCheck();
			state = state.withDistillRunAt(Instant.now());
		}
		if (due(state.purgeRunAt(), now)) {
			doPurge();
			state = state.withPurgeRunAt(Instant.now());
		}
		stateStore.save(state);
	}

	/** 任务是否到期执行：从未执行（null）或距上次执行超过每日间隔 */
	private boolean due(Instant lastRunAt, Instant now) {
		return lastRunAt == null || Duration.between(lastRunAt, now).compareTo(DAILY_INTERVAL) >= 0;
	}

	/**
	 * 保留评分计算与自动归档。
	 * <p>
	 * 规则：retentionScore &lt; archiveScoreBelow（默认 0.2）且闲置 archiveAfterDays（默认 30 天）-&gt;
	 * ARCHIVED；importance &gt;= minImportance（默认 0.9）豁免（对齐设计文档 §7.3 任务 1）。
	 * </p>
	 */
	private void doArchive() {
		log.info("[MEMORY-LIFECYCLE] 开始保留评分检查...");
		try {
			ChatSettings.MemorySection.Lifecycle lc = lifecycle();
			int archived = memoryOperations.recalculateAndArchive(lc.archiveScoreBelow(), lc.archiveAfterDays(),
					lc.minImportance());
			log.info("[MEMORY-LIFECYCLE] 保留评分检查完成，归档 {} 条记忆", archived);
		}
		catch (Exception e) {
			log.error("[MEMORY-LIFECYCLE] 保留评分检查失败", e);
		}
	}

	/**
	 * 蒸馏检查（对齐设计文档 §7.3 任务 2）。
	 * <p>
	 * 触发条件（满足任一）：ACTIVE 总数超过蒸馏阈值；距上次蒸馏 &gt; 7 天且新增记忆 &gt; 20 条。 蒸馏时间基线由
	 * {@link MemoryDistillCoordinator} 持久化管理（真正完成蒸馏才推进）。
	 * </p>
	 */
	private void doDistillCheck() {
		log.info("[MEMORY-LIFECYCLE] 开始蒸馏检查...");
		try {
			distillCoordinator.checkAndDistill();
		}
		catch (Exception e) {
			log.error("[MEMORY-LIFECYCLE] 蒸馏检查失败", e);
		}
	}

	/**
	 * 物理清理过期删除记忆。
	 * <p>
	 * 规则：DELETED 状态超过 purgeDeletedAfterDays（默认 14 天）的记忆物理删除（不可恢复，对齐设计文档 §7.3 任务 1 状态机）。
	 * </p>
	 */
	private void doPurge() {
		log.info("[MEMORY-LIFECYCLE] 开始过期删除清理...");
		try {
			int purged = memoryOperations.purgeExpiredDeleted(lifecycle().purgeDeletedAfterDays());
			log.info("[MEMORY-LIFECYCLE] 过期清理完成，物理删除 {} 条记忆", purged);
		}
		catch (Exception e) {
			log.error("[MEMORY-LIFECYCLE] 过期清理失败", e);
		}
	}

}
