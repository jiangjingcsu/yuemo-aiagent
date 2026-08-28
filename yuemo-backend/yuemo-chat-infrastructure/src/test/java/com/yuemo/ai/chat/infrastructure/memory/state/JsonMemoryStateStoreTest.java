package com.yuemo.ai.chat.infrastructure.memory.state;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.port.memory.MemoryStateStore;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;

import tools.jackson.databind.json.JsonMapper;

/**
 * {@link JsonMemoryStateStore} 单元测试 —— 状态文件读写与降级语义。
 * <p>
 * 核心断言：
 * <ul>
 * <li>save → load 往返一致，且 .tmp 临时文件被原子 rename 不残留</li>
 * <li>文件不存在 → 空状态（首启/任务未跑过）</li>
 * <li>文件损坏 → 降级空状态不抛错（任务重跑一次，幂等无害）</li>
 * </ul>
 * </p>
 */
@DisplayName("JsonMemoryStateStore 记忆运行状态 JSON 存储")
class JsonMemoryStateStoreTest {

	@TempDir
	Path tempDir;

	private JsonMemoryStateStore newStore() {
		BusinessConfigHolder holder = mock(BusinessConfigHolder.class);
		ChatSettings.MemorySection memory = new ChatSettings.MemorySection(true, true, null, MemoryStorageMode.VECTOR,
				null,
				new ChatSettings.MemorySection.VectorStoreSection(VectorStoreEngine.FILE, tempDir.toString(), null),
				null, null, null, null, null);
		when(holder.current()).thenReturn(new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of()));
		return new JsonMemoryStateStore(holder, JsonMapper.builder().build());
	}

	@Test
	void 保存后可原样读回且不残留临时文件() {
		JsonMemoryStateStore store = newStore();
		Instant at = Instant.parse("2026-08-23T00:00:00Z");
		MemoryStateStore.State saved = new MemoryStateStore.State(at, at.plusSeconds(60), at.plusSeconds(120),
				at.plusSeconds(180), 42);

		store.save(saved);

		assertThat(store.load()).isEqualTo(saved);
		assertThat(Files.exists(tempDir.resolve("lifecycle-state.json.tmp"))).isFalse();
	}

	@Test
	void 文件不存在返回空状态() {
		assertThat(newStore().load()).isEqualTo(MemoryStateStore.State.empty());
	}

	@Test
	void 文件损坏降级为空状态不抛错() throws IOException {
		Files.writeString(tempDir.resolve("lifecycle-state.json"), "{ 损坏内容");

		assertThat(newStore().load()).isEqualTo(MemoryStateStore.State.empty());
	}

}
