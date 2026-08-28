package com.yuemo.ai.chat.infrastructure.config;

import com.yuemo.ai.chat.domain.model.configuration.ModelConfigChangedEvent;
import com.yuemo.ai.chat.infrastructure.ai.chat.ChatClientRegistry;

import lombok.extern.slf4j.Slf4j;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 模型配置变更副作用消费者（监听 {@link ModelConfigChangedEvent}）。
 *
 * <p>
 * 当 model 段（providers/defaultModel/defaultAgent）通过 PATCH
 * 修改后，{@code BusinessConfigHolder.patchSegment} 发布 {@link ModelConfigChangedEvent}。本监听器调
 * {@link ChatClientRegistry#reload()} 重建所有 ChatModel/ChatClient，让新配置立即生效。
 * </p>
 *
 * <p>
 * <b>幂等性</b>：每次都全量 reload（model 段无 previous/current diff 需求，providers 变化即需重建）。
 * 副作用失败不影响配置写盘结果（配置已生效，仅模型重建失败），异常被捕获记录 WARN 日志后吞掉。
 * </p>
 */
@Component
@Slf4j
public class ModelConfigChangedListener {

	private final ChatClientRegistry chatClientRegistry;

	public ModelConfigChangedListener(ChatClientRegistry chatClientRegistry) {
		this.chatClientRegistry = chatClientRegistry;
	}

	@EventListener
	public void onModelConfigChanged(ModelConfigChangedEvent event) {
		try {
			// ChatClientRegistry.reload() 内部先 reload ChatModelRegistry 再重建 ChatClient 缓存，
			// 两端同步刷新，保证聊天时能取到新配置的 ChatClient（只 reload ChatModel 会导致 ChatClient
			// 仍是启动时空缓存，getChatClient 抛"未预构建"）。
			chatClientRegistry.reload();
			log.info("[CONFIG-CHANGE] model 段变更，已重建 ChatModel/ChatClient");
		}
		catch (Exception e) {
			log.warn("[CONFIG-CHANGE] ChatModel/ChatClient 重建失败（不影响配置写盘）: {}", e.getMessage(), e);
		}
	}

}
