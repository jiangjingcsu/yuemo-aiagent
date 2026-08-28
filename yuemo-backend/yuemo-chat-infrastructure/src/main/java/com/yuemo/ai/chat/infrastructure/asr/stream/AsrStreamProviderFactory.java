package com.yuemo.ai.chat.infrastructure.asr.stream;

import com.yuemo.ai.chat.domain.model.configuration.AsrProviderDefinition;
import com.yuemo.ai.chat.domain.port.asr.AsrProvider;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamProvider;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;
import com.yuemo.ai.chat.infrastructure.asr.provider.volcengine.VolcengineAsrStreamProvider;
import com.yuemo.ai.chat.infrastructure.asr.registry.AsrProviderFactory;

import org.springframework.stereotype.Component;

/**
 * 流式 ASR Provider 工厂 —— 依 provider type 分发到流式实现或降级包装。
 * <p>
 * 仅 DashScope 有原生流式实现（{@link DashScopeAsrStreamProvider}）；其余 provider （Volcengine/System
 * 等）复用 {@link AsrProviderFactory} 创建同步实现，包装为 {@link FallbackAsrStreamProvider} 接入语音模式。
 * </p>
 */
@Component
public class AsrStreamProviderFactory {

	/** DashScope provider type 标识（对齐 {@link AsrProviderDefinition#type()}） */
	private static final String TYPE_DASHSCOPE = "dashscope";

	/** 火山引擎 provider type 标识 */
	private static final String TYPE_VOLCENGINE = "volcengine";

	private final AsrProviderFactory syncFactory;

	public AsrStreamProviderFactory(AsrProviderFactory syncFactory) {
		this.syncFactory = syncFactory;
	}

	/**
	 * 创建流式 ASR provider。
	 * @param definition provider 定义（含 type/apiKey/models）
	 * @param storage 对象存储端口（供 url 模式取音频字节）
	 * @return 流式 ASR provider
	 */
	public AsrStreamProvider create(AsrProviderDefinition definition, ObjectStoragePort storage) {
		if (TYPE_DASHSCOPE.equals(definition.type())) {
			return new DashScopeAsrStreamProvider(definition, storage);
		}
		if (TYPE_VOLCENGINE.equals(definition.type())) {
			return new VolcengineAsrStreamProvider(definition, storage);
		}
		// 其余 provider 降级：复用同步工厂创建实现，包装为流式语义
		AsrProvider syncProvider = syncFactory.create(definition);
		return new FallbackAsrStreamProvider(syncProvider);
	}

}