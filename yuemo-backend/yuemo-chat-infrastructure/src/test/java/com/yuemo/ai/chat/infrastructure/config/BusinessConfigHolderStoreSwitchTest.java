package com.yuemo.ai.chat.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection.Lifecycle;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection.VectorStoreSection;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.domain.model.configuration.MemoryStoreConfigChangedEvent;
import com.yuemo.ai.chat.domain.port.gateway.MemoryStoreProbePort;

/**
 * {@link BusinessConfigHolder} 存储引擎热切换触发条件单元测试（对齐「file↔chroma 切换 + 已在 chroma 时改连接参数都
 * 要热切换」）。
 * <p>
 * 对齐设计（{@code publishSegmentEvent} MEMORY 分支）：
 * </p>
 * <ul>
 * <li>同样处于 {@code chroma} 但连接参数（url/token/collection）变化 → 必须发布
 * {@link MemoryStoreConfigChangedEvent}（否则新 url 写盘但运行时仍持旧连接，直至重启）。</li>
 * <li>均为 {@code file} 且未动任何 chroma 字段 → 不发布（无副作用）。</li>
 * </ul>
 * <p>
 * {@code publishSegmentEvent} 为 private 方法，通过反射调用；不启动 Spring 容器。embedding 选择保持不变（null），
 * 故仅验证存储引擎切换分支。事件由 {@code MemoryStoreConfigChangedListener} 消费调 {@code switchStore()}，
 * 本测试只验证 Holder 是否按条件发布事件（解耦语义）。
 * </p>
 */
@DisplayName("BusinessConfigHolder 存储引擎热切换触发条件")
class BusinessConfigHolderStoreSwitchTest {

	/** 基础 lifecycle（本测试不涉及其语义，仅占位补齐 MemorySection 必填字段） */
	private static final Lifecycle LIFECYCLE = new Lifecycle(0.2f, 30, 14, 0.9f, true, 0.85f);

	private static MemorySection memory(VectorStoreEngine engine, Map<String, String> chromaParams) {
		return new MemorySection(true, true, null, MemoryStorageMode.VECTOR, null,
				new VectorStoreSection(engine, "store", chromaParams != null ? Map.of("chroma", chromaParams) : null),
				2000, null, LIFECYCLE, null, null);
	}

	private static BusinessConfigSnapshot snapshot(MemorySection memory) {
		return new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of());
	}

	@Test
	@DisplayName("已在 chroma 且改 url：发布存储引擎热切换事件")
	void switch_store_when_chroma_connection_changed() {
		Map<String, String> before = Map.of("url", "http://old:8000", "collection", "col");
		Map<String, String> after = Map.of("url", "http://new:8000", "collection", "col");

		RecordingPublisher publisher = invokePublishSegment(snapshot(memory(VectorStoreEngine.CHROMA, before)),
				snapshot(memory(VectorStoreEngine.CHROMA, after)));

		assertThat(publisher.events).hasSize(1);
		assertThat(publisher.events.get(0)).isInstanceOf(MemoryStoreConfigChangedEvent.class);
	}

	@Test
	@DisplayName("已是 chroma 且改 collection：发布存储引擎热切换事件")
	void switch_store_when_chroma_collection_changed() {
		Map<String, String> before = Map.of("url", "http://host:8000", "collection", "col-a");
		Map<String, String> after = Map.of("url", "http://host:8000", "collection", "col-b");

		RecordingPublisher publisher = invokePublishSegment(snapshot(memory(VectorStoreEngine.CHROMA, before)),
				snapshot(memory(VectorStoreEngine.CHROMA, after)));

		assertThat(publisher.events).hasSize(1);
		assertThat(publisher.events.get(0)).isInstanceOf(MemoryStoreConfigChangedEvent.class);
	}

	@Test
	@DisplayName("均为 file 且未动 chroma 字段：不发布存储引擎热切换事件")
	void no_switch_when_file_unchanged() {
		RecordingPublisher publisher = invokePublishSegment(snapshot(memory(VectorStoreEngine.FILE, null)),
				snapshot(memory(VectorStoreEngine.FILE, null)));

		assertThat(publisher.events).isEmpty();
	}

	/** 反射调用 private publishSegmentEvent(MEMORY, prev, curr)，返回记录事件的发布器 */
	private static RecordingPublisher invokePublishSegment(BusinessConfigSnapshot prev, BusinessConfigSnapshot curr) {
		RecordingPublisher publisher = new RecordingPublisher();
		ObjectProvider<MemoryStoreProbePort> probeProvider = mock(ObjectProvider.class);
		BusinessConfigHolder holder = new BusinessConfigHolder(null, null, publisher, probeProvider);
		try {
			Method m = BusinessConfigHolder.class.getDeclaredMethod("publishSegmentEvent", ConfigSegment.class,
					BusinessConfigSnapshot.class, BusinessConfigSnapshot.class);
			m.setAccessible(true);
			m.invoke(holder, ConfigSegment.MEMORY, prev, curr);
		}
		catch (ReflectiveOperationException e) {
			throw new IllegalStateException("反射调用 publishSegmentEvent 失败", e);
		}
		return publisher;
	}

	/** 记录发布事件的简易事件发布器（免 Mockito 捕获，直接断言事件类型） */
	private static class RecordingPublisher implements ApplicationEventPublisher {

		final List<Object> events = new ArrayList<>();

		@Override
		public void publishEvent(Object event) {
			events.add(event);
		}

	}

}
