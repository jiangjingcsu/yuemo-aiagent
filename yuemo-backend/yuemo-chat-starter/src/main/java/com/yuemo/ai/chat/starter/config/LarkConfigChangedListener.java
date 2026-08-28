package com.yuemo.ai.chat.starter.config;

import com.yuemo.ai.chat.application.channel.LarkChannelService;
import com.yuemo.ai.chat.domain.model.configuration.LarkConfigChangedEvent;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 飞书配置变更监听（组合根侧）。
 * <p>
 * 监听 {@link LarkConfigChangedEvent}（由 {@code LarkConfigSettingsLoader.patchAndSave} 发布），调
 * {@link LarkChannelService#reconfigure()} 按新配置在运行时启停飞书连接。此监听放在 starter 组合根，因为其依赖 应用层的
 * {@code LarkChannelService}，而 infrastructure 层仅依赖 domain（分层约束）。
 * </p>
 */
@Slf4j
@Component
public class LarkConfigChangedListener {

	private final LarkChannelService channelService;

	public LarkConfigChangedListener(LarkChannelService channelService) {
		this.channelService = channelService;
	}

	@EventListener
	public void onConfigChanged(LarkConfigChangedEvent event) {
		log.info("[LarkChannel] 收到配置变更事件，重建连接状态");
		channelService.reconfigure();
	}

}