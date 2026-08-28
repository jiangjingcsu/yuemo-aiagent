package com.yuemo.ai.chat.infrastructure.asr.stream;

import com.yuemo.ai.chat.domain.model.configuration.AsrDefaultModel;
import com.yuemo.ai.chat.domain.model.configuration.AsrProviderDefinition;
import com.yuemo.ai.chat.domain.model.configuration.AsrSettings;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamProvider;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamProviderResolver;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;
import com.yuemo.ai.chat.infrastructure.asr.registry.AsrProviderRegistry;

import org.springframework.stereotype.Component;

/**
 * 默认流式 ASR Provider 解析器 —— 依据当前 ASR 配置解析默认流式 provider 与模型 key。
 * <p>
 * 实现 {@link AsrStreamProviderResolver}，包装 {@link AsrProviderRegistry}（当前配置持有者）与
 * {@link AsrStreamProviderFactory}（按 provider 定义创建流式实例）。每次调用读取 {@code volatile}
 * {@code currentSettings}，保证配置变更（reload）后立即生效。
 * </p>
 * <p>
 * <b>fast-fail</b>：未配置 provider / defaultModel，或默认 provider 不存在时抛
 * {@link IllegalStateException}，由 Orchestrator 在 receiveUtterance 时暴露给前端，不做静默兜底。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Orch as VoiceCallOrchestrator
 *     participant Res as DefaultAsrStreamProviderResolver
 *     participant Reg as AsrProviderRegistry
 *     participant Fac as AsrStreamProviderFactory
 *
 *     Orch->>Res: resolveStreamProvider()
 *     Res->>Reg: currentSettings()
 *     Reg-->>Res: AsrSettings
 *     Res->>Res: 校验 enabled + defaultModel + provider 存在
 *     Res->>Fac: create(def, storage)
 *     Fac-->>Res: AsrStreamProvider
 *
 *     Orch->>Res: resolveDefaultModelKey()
 *     Res->>Reg: getDefaultModel()
 *     Reg-->>Res: AsrDefaultModel
 * ```
 * @formatter:on
 *
 * @author yuemo
 */
@Component
public final class DefaultAsrStreamProviderResolver implements AsrStreamProviderResolver {

	private final AsrProviderRegistry registry;

	private final AsrStreamProviderFactory streamFactory;

	private final ObjectStoragePort storage;

	/**
	 * 构造默认流式 ASR provider 解析器。
	 * @param registry ASR provider 注册中心（当前配置 + 同步 provider 实例）
	 * @param streamFactory 流式 ASR provider 工厂（按 provider 定义创建流式实例）
	 * @param storage 对象存储端口（供 url 模式取音频字节）
	 */
	public DefaultAsrStreamProviderResolver(AsrProviderRegistry registry, AsrStreamProviderFactory streamFactory,
			ObjectStoragePort storage) {
		this.registry = registry;
		this.streamFactory = streamFactory;
		this.storage = storage;
	}

	@Override
	public AsrStreamProvider resolveStreamProvider() {
		AsrSettings settings = registry.currentSettings();
		if (settings == null || settings.providers().isEmpty()) {
			throw new IllegalStateException("ASR 未配置任何 provider，无法进行语音转写");
		}
		AsrDefaultModel defaultModel = settings.defaultModel();
		if (defaultModel == null || defaultModel.provider() == null) {
			throw new IllegalStateException("未配置 ASR defaultModel，请在 ASR 配置中设置默认模型");
		}
		AsrProviderDefinition definition = settings.providers().get(defaultModel.provider());
		if (definition == null) {
			throw new IllegalStateException("ASR 默认 provider 不存在: " + defaultModel.provider());
		}
		return streamFactory.create(definition, storage);
	}

	@Override
	public String resolveDefaultModelKey() {
		AsrDefaultModel defaultModel = registry.getDefaultModel();
		return defaultModel == null ? null : defaultModel.model();
	}

}