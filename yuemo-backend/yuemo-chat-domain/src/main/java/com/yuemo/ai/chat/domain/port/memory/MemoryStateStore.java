package com.yuemo.ai.chat.domain.port.memory;

import java.time.Instant;

/**
 * 记忆模块运行状态存储端口 —— 持久化生命周期调度与蒸馏的时间基线（桌面端重启不丢）。
 * <p>
 * 桌面端应用随时可能被关闭，内存态的运行状态（任务上次执行时间、上次蒸馏时间与记忆基数）重启即清零， 会导致「距上次蒸馏 &gt; 7
 * 天」等时间条件永远从重启时刻重新起算而无法满足。本端口把状态落到 记忆存储目录下的 JSON 文件（infrastructure 层实现，原子写），application
 * 层的调度器与蒸馏协调器读写， 保证跨重启的时间基线连续。
 * </p>
 * <p>
 * 写方仅有生命周期调度线程（fixedDelay 单线程顺序执行），load-modify-save 无并发冲突。
 * </p>
 */
public interface MemoryStateStore {

	/** 读取全量状态（文件不存在或损坏时返回空状态，不抛错 —— 状态丢失仅意味着任务重跑一次，幂等无害） */
	State load();

	/** 全量保存（实现方保证原子写，避免半截文件） */
	void save(State state);

	/**
	 * 记忆模块运行状态值对象。
	 *
	 * @param archiveRunAt 上次执行保留评分归档的时间（null = 从未执行）
	 * @param distillRunAt 上次执行蒸馏检查的时间（null = 从未执行）
	 * @param purgeRunAt 上次执行过期删除清理的时间（null = 从未执行）
	 * @param lastDistillAt 上次<b>真正完成蒸馏</b>的时间（null = 从未蒸馏；检查未触发/蒸馏失败不推进）
	 * @param lastDistillCount 上次蒸馏时的记忆总数（增量触发基线）
	 */
	record State(Instant archiveRunAt, Instant distillRunAt, Instant purgeRunAt, Instant lastDistillAt,
			int lastDistillCount) {

		/** 初始空状态（所有任务未执行、从未蒸馏） */
		public static State empty() {
			return new State(null, null, null, null, 0);
		}

		/** 更新归档任务执行时间 */
		public State withArchiveRunAt(Instant at) {
			return new State(at, distillRunAt, purgeRunAt, lastDistillAt, lastDistillCount);
		}

		/** 更新蒸馏检查任务执行时间 */
		public State withDistillRunAt(Instant at) {
			return new State(archiveRunAt, at, purgeRunAt, lastDistillAt, lastDistillCount);
		}

		/** 更新清理任务执行时间 */
		public State withPurgeRunAt(Instant at) {
			return new State(archiveRunAt, distillRunAt, at, lastDistillAt, lastDistillCount);
		}

		/** 更新蒸馏完成时间与记忆基数（两者同时推进，保持增量计算一致） */
		public State withDistillCompleted(Instant at, int totalMemories) {
			return new State(archiveRunAt, distillRunAt, purgeRunAt, at, totalMemories);
		}
	}

}
