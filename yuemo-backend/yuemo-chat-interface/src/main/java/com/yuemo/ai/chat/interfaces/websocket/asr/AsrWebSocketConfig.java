package com.yuemo.ai.chat.interfaces.websocket.asr;

import java.util.Map;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.HandlerMapping;
import org.springframework.web.reactive.handler.SimpleUrlHandlerMapping;
import org.springframework.web.reactive.socket.WebSocketHandler;

/**
 * 双向流式 ASR WebSocket 端点路由配置。
 * <p>
 * 将 {@link AsrStreamWebSocketHandler} 注册到 {@code /api/asr/stream}。使用
 * {@link SimpleUrlHandlerMapping} 手工注册（WebFlux 手写 WebSocket 端点标准做法），order 置为负值保证优先于 其他
 * HandlerMapping 匹配。
 * </p>
 */
@Configuration
public class AsrWebSocketConfig {

	/** ASR 双向流式 WebSocket 端点路径 */
	private static final String ASR_STREAM_PATH = "/api/asr/stream";

	/** 路由优先级：负值确保优先于控制器等 HandlerMapping */
	private static final int MAPPING_ORDER = -2;

	@Bean
	public HandlerMapping asrStreamWebSocketMapping(AsrStreamWebSocketHandler handler) {
		Map<String, WebSocketHandler> urlMap = Map.of(ASR_STREAM_PATH, handler);
		SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping();
		mapping.setUrlMap(urlMap);
		mapping.setOrder(MAPPING_ORDER);
		return mapping;
	}

}