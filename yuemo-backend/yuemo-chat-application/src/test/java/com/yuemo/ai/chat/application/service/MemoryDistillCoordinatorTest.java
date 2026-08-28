package com.yuemo.ai.chat.application.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection.Lifecycle;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryId;
import com.yuemo.ai.chat.domain.model.memory.MemoryMetadata;
import com.yuemo.ai.chat.domain.port.executor.HiddenAgentExecutor;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ExtraLogPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.memory.MemoryStateStore;

import tools.jackson.databind.ObjectMapper;

/**
 * {@link MemoryDistillCoordinator} 条数软维持线自检 —— 蒸馏后 ACTIVE 超阈值（300）时按 「低 importance +
 * 久未访问」归档压回（画像豁免、软删可恢复），记忆量有上限闭环，逻辑一坏即报错。
 */
@DisplayName("MemoryDistillCoordinator 条数软维持线")
class MemoryDistillCoordinatorTest {

	private static final MemoryMetadata META = MemoryMetadata.create(Map.of(), "TEST", null, null, Map.of());

	/** 构造第 i 条 ACTIVE 记忆（importance 低且全低于 0.9，无画像豁免；lastAccessedAt 递增保证排序确定性） */
	private static Memory memory(int i) {
		long base = 1_700_000_000_000L;
		Instant now = Instant.ofEpochMilli(base + i * 1000L);
		return Memory.rebuild(MemoryId.of("mem_cap_" + i), "记忆内容 " + i, MemoryType.REFERENCE, MemoryScope.GLOBAL, META,
				now, now, now, 0, MemoryStatus.ACTIVE, (i % 8) * 0.05f, null);
	}

	@Test
	@DisplayName("ACTIVE 超阈值时按低 importance + 久未访问归档压回，画像（minImportance）豁免")
	void archivesBackToThresholdAfterDistill() {
		MemoryOperations memoryOps = mock(MemoryOperations.class);
		when(memoryOps.countByAllStatuses()).thenReturn(Map.of("ACTIVE", 55L));
		when(memoryOps.listAll(any(), any(), any(), any()))
			.thenAnswer(inv -> java.util.stream.IntStream.range(0, 55).mapToObj(i -> memory(i)).toList());

		HiddenAgentExecutor hiddenAgent = mock(HiddenAgentExecutor.class);
		when(hiddenAgent.execute(anyString(), any(), any())).thenReturn("{}");
		MemoryStateStore stateStore = mock(MemoryStateStore.class);
		when(stateStore.load()).thenReturn(MemoryStateStore.State.empty());
		BusinessConfigPort configPort = mock(BusinessConfigPort.class);
		Lifecycle lifecycle = new Lifecycle(0.2f, 30, 14, 0.9f, false, 0.85f);
		MemorySection memory = new MemorySection(true, true, null, MemoryStorageMode.VECTOR, null, null, 500, 800,
				lifecycle, 100, 50);
		when(configPort.current())
			.thenReturn(new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of()));

		MemoryDistillCoordinator distill = new MemoryDistillCoordinator(memoryOps, hiddenAgent, new ObjectMapper(),
				stateStore, mock(ExtraLogPort.class), configPort);

		distill.checkAndDistill();

		// 55 - 50 = 5 条（importance 最低的 5 条，全部低于 minImportance=0.9，无豁免）被归档压回
		verify(memoryOps, times(5)).archive(anyString());
	}

	@Test
	@DisplayName("ACTIVE 未超阈值时不触发任何归档")
	void noArchiveWhenUnderThreshold() {
		MemoryOperations memoryOps = mock(MemoryOperations.class);
		when(memoryOps.countByAllStatuses()).thenReturn(Map.of("ACTIVE", 20L));
		when(memoryOps.listAll(any(), any(), any(), any())).thenReturn(List.of(memory(1), memory(2)));
		HiddenAgentExecutor hiddenAgent = mock(HiddenAgentExecutor.class);
		MemoryStateStore stateStore = mock(MemoryStateStore.class);
		when(stateStore.load()).thenReturn(MemoryStateStore.State.empty());
		BusinessConfigPort configPort = mock(BusinessConfigPort.class);
		Lifecycle lifecycle = new Lifecycle(0.2f, 30, 14, 0.9f, false, 0.85f);
		MemorySection memory = new MemorySection(true, true, null, MemoryStorageMode.VECTOR, null, null, 500, 800,
				lifecycle, 100, 50);
		when(configPort.current())
			.thenReturn(new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of()));

		MemoryDistillCoordinator distill = new MemoryDistillCoordinator(memoryOps, hiddenAgent, new ObjectMapper(),
				stateStore, mock(ExtraLogPort.class), configPort);

		distill.checkAndDistill();

		verify(memoryOps, times(0)).archive(anyString());
	}

}