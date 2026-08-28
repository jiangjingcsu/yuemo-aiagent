package com.yuemo.ai.chat.infrastructure.memory.hook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveRequest;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveResult;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveResult.Action;

/**
 * {@link MemoryCompactionHookImpl} 自检 —— 聚焦压缩摘要入库前的「长度治理」（非平凡逻辑：配置上限读取、超限截断附标记、
 * compactionId 指针保留、配置缺失回退原样），逻辑一坏即报错，无需框架装配。
 */
class MemoryCompactionHookImplTest {

	/** 打桩 configPort，仅携带 compactionSummaryMaxChars（其余字段留空，截断逻辑只读该值） */
	private static BusinessConfigPort stubConfig(Integer compactionSummaryMaxChars) {
		BusinessConfigPort port = mock(BusinessConfigPort.class);
		MemorySection memory = new MemorySection(true, true, null, MemoryStorageMode.VECTOR, null, null, 500,
				compactionSummaryMaxChars, null, null, null);
		when(port.current()).thenReturn(new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of()));
		return port;
	}

	private static MemoryOperations stubMemoryOps() {
		MemoryOperations ops = mock(MemoryOperations.class);
		when(ops.save(any(SaveRequest.class))).thenReturn(new SaveResult("m1", Action.CREATE, 0f));
		return ops;
	}

	private static SaveRequest captureSaved(MemoryOperations ops) {
		ArgumentCaptor<SaveRequest> captor = ArgumentCaptor.forClass(SaveRequest.class);
		verify(ops).save(captor.capture());
		return captor.getValue();
	}

	@Test
	@DisplayName("摘要超过配置上限时截断并附标记，compactionId 指针仍保留在尾部")
	void truncatesOverLimit() {
		MemoryOperations ops = stubMemoryOps();
		MemoryCompactionHookImpl hook = new MemoryCompactionHookImpl(ops, stubConfig(800));

		hook.onCompacted("ses_test_1", "x".repeat(2000), "c1", "t1");

		SaveRequest req = captureSaved(ops);
		assertThat(req.content()).startsWith("[压缩摘要] " + "x".repeat(800))
			.contains("（摘要过长已截断")
			.endsWith("\n[compactionId: c1]");
	}

	@Test
	@DisplayName("摘要未超限时原样入库，不受上限影响")
	void keepsUnderLimit() {
		MemoryOperations ops = stubMemoryOps();
		MemoryCompactionHookImpl hook = new MemoryCompactionHookImpl(ops, stubConfig(800));

		hook.onCompacted("ses_test_1", "短摘要内容", "c1", "t1");

		SaveRequest req = captureSaved(ops);
		assertThat(req.content()).isEqualTo("[压缩摘要] 短摘要内容\n[compactionId: c1]");
	}

	@Test
	@DisplayName("配置缺失时不做截断，保持原有业务行为")
	void noTruncationWhenUnconfigured() {
		MemoryOperations ops = stubMemoryOps();
		MemoryCompactionHookImpl hook = new MemoryCompactionHookImpl(ops, stubConfig(null));

		hook.onCompacted("ses_test_1", "x".repeat(2000), null, "t1");

		SaveRequest req = captureSaved(ops);
		assertThat(req.content()).isEqualTo("[压缩摘要] " + "x".repeat(2000));
	}

	@Test
	@DisplayName("空白摘要不触发保存")
	void skipsBlankSummary() {
		MemoryOperations ops = stubMemoryOps();
		MemoryCompactionHookImpl hook = new MemoryCompactionHookImpl(ops, stubConfig(800));

		hook.onCompacted("ses_test_1", "   ", "c1", "t1");

		verify(ops, never()).save(any(SaveRequest.class));
	}

}