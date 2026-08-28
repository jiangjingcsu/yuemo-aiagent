package com.yuemo.ai.chat.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingTestResult;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.config.ObjectStorageConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ChatSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.EmbeddingSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.TtsSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.AsrSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.RuleFileProvider;
import com.yuemo.ai.chat.domain.port.gateway.YuemoMdProvider;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;
import com.yuemo.ai.chat.domain.port.registry.AsrProviderRegistryPort;
import com.yuemo.ai.chat.domain.port.registry.EmbeddingProviderRegistryPort;
import com.yuemo.ai.chat.domain.port.registry.ModelRegistry;
import com.yuemo.ai.chat.domain.port.registry.SkillRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.domain.port.registry.TtsProviderRegistryPort;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.domain.port.sandbox.SandboxStatusPort;
import com.yuemo.ai.chat.domain.port.tts.TtsTextSink;
import com.yuemo.ai.chat.domain.port.tts.SystemVoicePort;

/**
 * {@link AdminApplicationService} 记忆段保存前校验测试（mock 端口）。
 * <p>
 * 覆盖规则：MEMORY 段 PATCH 写盘前，合并后 enabled=true 时嵌入模型必须已选择且探活可用； 校验失败抛
 * {@link IllegalArgumentException} 且 {@code businessConfigPort.patchSegment} 不执行（配置不生效）。
 * </p>
 */
@DisplayName("AdminApplicationService MEMORY 段嵌入模型校验")
class AdminApplicationServiceTest {

	private final BusinessConfigPort businessConfigPort = mock(BusinessConfigPort.class);

	private final EmbeddingProviderRegistryPort embeddingProviderRegistryPort = mock(
			EmbeddingProviderRegistryPort.class);

	/** 构造被测服务（除 businessConfigPort/embeddingProviderRegistryPort 外的依赖均不影响本测试路径） */
	private AdminApplicationService newService() {
		return new AdminApplicationService(mock(ModelRegistry.class), mock(AgentRegistry.class),
				mock(SkillRegistry.class), mock(ToolRegistry.class), mock(RuleFileProvider.class),
				mock(YuemoMdProvider.class), mock(ChatSettingsProvider.class), mock(TtsSettingsProvider.class),
				mock(AsrSettingsProvider.class), mock(EmbeddingSettingsProvider.class), mock(TtsTextSink.class),
				mock(SystemVoicePort.class), businessConfigPort, mock(WorkspaceRepository.class),
				mock(SandboxStatusPort.class), mock(ObjectStorageConfigPort.class), mock(TtsProviderRegistryPort.class),
				mock(AsrProviderRegistryPort.class), embeddingProviderRegistryPort);
	}

	/** 构造指定记忆段状态的快照并打桩 businessConfigPort.current() */
	private void stubSnapshot(Boolean enabled, ModelSelector selector) {
		ChatSettings.MemorySection memory = new ChatSettings.MemorySection(enabled, true, selector,
				MemoryStorageMode.VECTOR, null,
				new ChatSettings.MemorySection.VectorStoreSection(VectorStoreEngine.FILE, null, null), null, null, null,
				null, null);
		BusinessConfigSnapshot snapshot = new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of());
		when(businessConfigPort.current()).thenReturn(snapshot);
	}

	private static final ModelSelector SELECTOR = new ModelSelector("本地", "本地2");

	private static final EmbeddingTestResult PROBE_OK = new EmbeddingTestResult(3, new float[] { 0.1f, 0.2f, 0.3f },
			12);

	@Test
	@DisplayName("开启记忆开关但未选嵌入模型：抛 IAE 且不写盘")
	void shouldRejectWhenEnabledWithoutEmbeddingModel() {
		stubSnapshot(false, null);
		AdminApplicationService service = newService();

		// embeddingModel 显式传 null（Map.of 不允许 null 值，用 HashMap 构造）
		Map<String, Object> patches = new HashMap<>();
		patches.put("enabled", true);
		patches.put("embeddingModel", null);

		assertThatThrownBy(() -> service.patchSegment(ConfigSegment.MEMORY, patches))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("必须选择嵌入模型");
		verify(businessConfigPort, never()).patchSegment(any(), any());
	}

	@Test
	@DisplayName("开启记忆开关且嵌入模型探活失败：抛 IAE 且不写盘")
	void shouldRejectWhenProbeFails() {
		stubSnapshot(false, SELECTOR);
		when(embeddingProviderRegistryPort.testEmbedding(eq("本地"), eq("本地2"), any()))
			.thenThrow(new IllegalStateException("connect timeout"));
		AdminApplicationService service = newService();

		assertThatThrownBy(() -> service.patchSegment(ConfigSegment.MEMORY, Map.of("enabled", true)))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("嵌入模型不可用")
			.hasMessageContaining("connect timeout");
		verify(businessConfigPort, never()).patchSegment(any(), any());
	}

	@Test
	@DisplayName("开启记忆开关且探活通过：正常写盘")
	void shouldPatchWhenProbePasses() {
		stubSnapshot(false, SELECTOR);
		when(embeddingProviderRegistryPort.testEmbedding(eq("本地"), eq("本地2"), any())).thenReturn(PROBE_OK);
		AdminApplicationService service = newService();

		service.patchSegment(ConfigSegment.MEMORY, Map.of("enabled", true));
		verify(businessConfigPort).patchSegment(eq(ConfigSegment.MEMORY), any());
	}

	@Test
	@DisplayName("关闭记忆开关：无嵌入模型约束，不探活直接写盘")
	void shouldSkipProbeWhenDisabled() {
		stubSnapshot(true, null);
		AdminApplicationService service = newService();

		service.patchSegment(ConfigSegment.MEMORY, Map.of("enabled", false));
		verify(embeddingProviderRegistryPort, never()).testEmbedding(any(), any(), any());
		verify(businessConfigPort).patchSegment(eq(ConfigSegment.MEMORY), any());
	}

	@Test
	@DisplayName("patches 未含开关但当前快照已开启（如仅改 storePath）：仍校验探活")
	void shouldValidateWhenPatchOmitsEnabledButSnapshotEnabled() {
		stubSnapshot(true, SELECTOR);
		when(embeddingProviderRegistryPort.testEmbedding(eq("本地"), eq("本地2"), any()))
			.thenThrow(new IllegalStateException("401 unauthorized"));
		AdminApplicationService service = newService();

		assertThatThrownBy(() -> service.patchSegment(ConfigSegment.MEMORY, Map.of("storePath", "/tmp/other")))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("嵌入模型不可用");
		verify(businessConfigPort, never()).patchSegment(any(), any());
	}

	@Test
	@DisplayName("patches 携带不完整 embeddingModel（缺 model）：视为未选择，抛 IAE")
	void shouldTreatIncompleteSelectorAsUnselected() {
		stubSnapshot(false, SELECTOR);
		AdminApplicationService service = newService();

		assertThatThrownBy(() -> service.patchSegment(ConfigSegment.MEMORY,
				Map.of("enabled", true, "embeddingModel", Map.of("provider", "本地"))))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("必须选择嵌入模型");
		verify(businessConfigPort, never()).patchSegment(any(), any());
	}

	@Test
	@DisplayName("探活通过后返回段值（getSegment 路径不受影响）")
	void shouldReturnMemorySectionAfterSuccessfulPatch() {
		stubSnapshot(true, SELECTOR);
		when(embeddingProviderRegistryPort.testEmbedding(eq("本地"), eq("本地2"), any())).thenReturn(PROBE_OK);
		AdminApplicationService service = newService();

		Object result = service.patchSegment(ConfigSegment.MEMORY,
				Map.of("enabled", true, "embeddingModel", Map.of("provider", "本地", "model", "本地2")));
		assertThat(result).isInstanceOf(ChatSettings.MemorySection.class);
		assertThat(((ChatSettings.MemorySection) result).enabled()).isTrue();
	}

}
