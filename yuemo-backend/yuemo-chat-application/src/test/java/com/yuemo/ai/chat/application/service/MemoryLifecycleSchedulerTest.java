package com.yuemo.ai.chat.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.memory.MemoryStateStore;

/**
 * {@link MemoryLifecycleScheduler} 单元测试 —— 桌面端调度语义验证。
 * <p>
 * 核心断言（对齐设计：fixedDelay 检查 + 状态持久化 + 「距上次执行 ≥ 24h 才真正执行」）：
 * <ul>
 * <li>空状态首跑 = 启动补偿：三类每日任务全部执行并持久化时间戳</li>
 * <li>24 小时内重复检查不重复执行（节流）</li>
 * <li>距上次执行超过 24 小时再次执行（跨重启由状态文件保证时间基线连续）</li>
 * <li>单任务异常不阻断后续任务，且状态仍推进（次日不再重试同任务）</li>
 * </ul>
 * </p>
 */
@DisplayName("MemoryLifecycleScheduler 记忆生命周期调度器")
class MemoryLifecycleSchedulerTest {

	/** 内存态状态存储桩：save 即覆盖当前状态，用于观测调度器推进的时间基线 */
	private static final class InMemoryStateStore implements MemoryStateStore {

		private State state = State.empty();

		@Override
		public State load() {
			return state;
		}

		@Override
		public void save(State state) {
			this.state = state;
		}

	}

	private MemoryOperations memoryOperations;

	private MemoryDistillCoordinator distillCoordinator;

	private MemoryLifecycleScheduler scheduler;

	private InMemoryStateStore stateStore;

	@BeforeEach
	void setUp() {
		memoryOperations = mock(MemoryOperations.class);
		distillCoordinator = mock(MemoryDistillCoordinator.class);
		BusinessConfigPort configPort = mock(BusinessConfigPort.class);
		ChatSettings.MemorySection.Lifecycle lifecycle = new ChatSettings.MemorySection.Lifecycle(0.2f, 30, 14, 0.9f,
				true, 0.85f);
		ChatSettings.MemorySection memory = new ChatSettings.MemorySection(true, true, null, MemoryStorageMode.VECTOR,
				null, new ChatSettings.MemorySection.VectorStoreSection(VectorStoreEngine.FILE, "store", null), 2000,
				null, lifecycle, null, null);
		when(configPort.current())
			.thenReturn(new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of()));
		stateStore = new InMemoryStateStore();
		scheduler = new MemoryLifecycleScheduler(memoryOperations, distillCoordinator, configPort, stateStore);
	}

	@Test
	void 空状态首跑执行全部任务并持久化时间戳() {
		scheduler.runLifecycleCheck();

		verify(memoryOperations).recalculateAndArchive(0.2f, 30, 0.9f);
		verify(distillCoordinator).checkAndDistill();
		verify(memoryOperations).purgeExpiredDeleted(14);
		assertThat(stateStore.load().archiveRunAt()).isNotNull();
		assertThat(stateStore.load().distillRunAt()).isNotNull();
		assertThat(stateStore.load().purgeRunAt()).isNotNull();
	}

	@Test
	void 未满二十四小时不重复执行() {
		scheduler.runLifecycleCheck();
		scheduler.runLifecycleCheck();

		verify(memoryOperations, times(1)).recalculateAndArchive(anyFloat(), anyInt(), anyFloat());
		verify(distillCoordinator, times(1)).checkAndDistill();
		verify(memoryOperations, times(1)).purgeExpiredDeleted(anyInt());
	}

	@Test
	void 距上次执行超24小时再次执行() {
		Instant ago = Instant.now().minus(25, ChronoUnit.HOURS);
		stateStore.save(new MemoryStateStore.State(ago, ago, ago, null, 0));

		scheduler.runLifecycleCheck();

		verify(memoryOperations, times(1)).recalculateAndArchive(anyFloat(), anyInt(), anyFloat());
		verify(distillCoordinator, times(1)).checkAndDistill();
		verify(memoryOperations, times(1)).purgeExpiredDeleted(anyInt());
	}

	@Test
	void 单任务异常不阻断后续任务且状态仍推进() {
		when(memoryOperations.recalculateAndArchive(anyFloat(), anyInt(), anyFloat()))
			.thenThrow(new RuntimeException("归档失败"));

		scheduler.runLifecycleCheck();

		verify(distillCoordinator).checkAndDistill();
		verify(memoryOperations).purgeExpiredDeleted(anyInt());
		assertThat(stateStore.load().archiveRunAt()).isNotNull();
	}

}
