package com.yuemo.ai.chat.infrastructure.asr.config;

import com.yuemo.ai.chat.domain.model.configuration.AsrConfigChangedEvent;
import com.yuemo.ai.chat.infrastructure.asr.registry.AsrProviderRegistry;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * ASR 配置变更监听器 -- 监听 {@link AsrConfigChangedEvent}，调 {@link AsrProviderRegistry#reload()}
 * 重建所有 AsrProvider 实例，让新配置立即生效。
 * <p>
 * 对齐 {@code TtsConfigChangedListener} 的设计：幂等全量 reload，异常被捕获记 WARN 后吞掉（配置已写盘生效，仅 provider
 * 重建失败）。
 * </p>
 */
@Slf4j
@Component
public class AsrConfigChangedListener {

	private final AsrProviderRegistry asrProviderRegistry;

	public AsrConfigChangedListener(AsrProviderRegistry asrProviderRegistry) {
		this.asrProviderRegistry = asrProviderRegistry;
	}

	@EventListener
	public void onAsrConfigChanged(AsrConfigChangedEvent event) {
		try {
			asrProviderRegistry.reload();
			log.info("[CONFIG-CHANGE] asr 段变更，已重建 AsrProvider");
		}
		catch (Exception e) {
			log.warn("[CONFIG-CHANGE] AsrProvider 重建失败（不影响配置写盘）: {}", e.getMessage(), e);
		}
	}

}