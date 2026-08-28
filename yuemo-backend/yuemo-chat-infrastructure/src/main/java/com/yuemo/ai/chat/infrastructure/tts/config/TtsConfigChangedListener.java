package com.yuemo.ai.chat.infrastructure.tts.config;

import com.yuemo.ai.chat.domain.model.configuration.TtsConfigChangedEvent;
import com.yuemo.ai.chat.infrastructure.tts.registry.TtsProviderRegistry;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * TTS 配置变更监听器 -- 监听 {@link TtsConfigChangedEvent}，调 {@link TtsProviderRegistry#reload()}
 * 重建所有 TtsProvider 实例，让新配置立即生效。
 * <p>
 * 对齐 {@code ModelConfigChangedListener} 的设计：幂等全量 reload，异常被捕获记 WARN 后吞掉 （配置已写盘生效，仅
 * provider 重建失败）。
 * </p>
 */
@Slf4j
@Component
public class TtsConfigChangedListener {

	private final TtsProviderRegistry ttsProviderRegistry;

	public TtsConfigChangedListener(TtsProviderRegistry ttsProviderRegistry) {
		this.ttsProviderRegistry = ttsProviderRegistry;
	}

	@EventListener
	public void onTtsConfigChanged(TtsConfigChangedEvent event) {
		try {
			ttsProviderRegistry.reload();
			log.info("[CONFIG-CHANGE] tts 段变更，已重建 TtsProvider");
		}
		catch (Exception e) {
			log.warn("[CONFIG-CHANGE] TtsProvider 重建失败（不影响配置写盘）: {}", e.getMessage(), e);
		}
	}

}
