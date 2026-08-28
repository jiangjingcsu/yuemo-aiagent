package com.yuemo.ai.chat.infrastructure.tts.registry;

import com.yuemo.ai.chat.domain.model.configuration.TtsProviderDefinition;
import com.yuemo.ai.chat.domain.port.tts.TtsProvider;
import com.yuemo.ai.chat.infrastructure.tts.provider.baidu.BaiduTtsProvider;
import com.yuemo.ai.chat.infrastructure.tts.provider.dashscope.DashScopeTtsProvider;
import com.yuemo.ai.chat.infrastructure.tts.provider.edge.EdgeTtsProvider;
import com.yuemo.ai.chat.infrastructure.tts.provider.system.SystemTtsProvider;
import com.yuemo.ai.chat.infrastructure.tts.provider.volcengine.VolcengineTtsProvider;

import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

/**
 * TTS Provider 工厂 -- 根据 TtsProviderDefinition.type() 创建对应的 TtsProvider 实例。
 * <p>
 * 新增 provider 类型只需在本工厂的 switch 中加 case + 对应实现类，不改配置结构。
 * </p>
 * <p>
 * ponytail: 简单 switch 工厂，provider 类型有限且稳定，无需注册中心模式。 类型增多时可重构为 Map&lt;String,
 * Function&lt;TtsProviderDefinition, TtsProvider&gt;&gt; 注册中心。
 * </p>
 */
@Component
public class TtsProviderFactory {

	private final ObjectMapper objectMapper;

	public TtsProviderFactory(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	/**
	 * 根据 provider 定义创建 TtsProvider 实例。
	 * @param def provider 定义（type/baseUrl/apiKey/voice/extra 等）
	 * @return TtsProvider 实例
	 * @throws IllegalStateException 未知 type 时
	 */
	public TtsProvider create(TtsProviderDefinition def) {
		return switch (def.type()) {
			case "dashscope" -> new DashScopeTtsProvider(def);
			case "baidu" -> new BaiduTtsProvider(def, objectMapper);
			case "volcengine" -> new VolcengineTtsProvider(def, objectMapper);
			case "system" -> new SystemTtsProvider(def);
			case "edge-tts" -> new EdgeTtsProvider(def);
			default -> throw new IllegalStateException("未知 TTS provider 类型: " + def.type());
		};
	}

}
