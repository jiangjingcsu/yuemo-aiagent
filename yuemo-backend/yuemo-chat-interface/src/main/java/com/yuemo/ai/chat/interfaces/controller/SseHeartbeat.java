package com.yuemo.ai.chat.interfaces.controller;

import java.time.Duration;

import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.codec.ServerSentEvent;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/**
 * SSE 心跳/事件流装配工具。
 * <p>
 * 供 {@code EventController} 与 {@code McpController} 共享，消除两处重复的 SSE 三流合并逻辑： 初始 connected
 * comment + dataStream + heartbeat，并通过 termination 信号桥避免连接泄漏。
 * </p>
 * <p>
 * <b>心跳间隔</b>：从 {@code chat.sse.heartbeatIntervalSeconds} 读取，配置缺失或非法时兜底 30 秒。
 * </p>
 */
public final class SseHeartbeat {

	/** 默认心跳间隔（秒），配置缺失或非法时兜底（对齐原硬编码默认值） */
	private static final long DEFAULT_HEARTBEAT_SECONDS = 30L;

	private static final Logger log = LoggerFactory.getLogger(SseHeartbeat.class);

	private SseHeartbeat() {
	}

	/**
	 * 从配置读取 SSE 心跳间隔秒数（chat.sse.heartbeatIntervalSeconds）。
	 * <p>
	 * 配置缺失、chat/sse 为 null 或值非正时兜底 30 秒。
	 * </p>
	 * @param configPort 业务配置端口（非 null）
	 * @return 心跳间隔秒数
	 */
	public static long resolveSeconds(BusinessConfigPort configPort) {
		var chat = configPort.current().chat();
		if (chat != null && chat.sse() != null && chat.sse().heartbeatIntervalSeconds() > 0) {
			return chat.sse().heartbeatIntervalSeconds();
		}
		return DEFAULT_HEARTBEAT_SECONDS;
	}

	/**
	 * 装配标准 SSE 事件流：初始 connected comment + dataStream + heartbeat，heartbeat 生命周期绑定到
	 * dataStream 终止事件（termination 信号桥）。
	 * <p>
	 * <b>termination 信号桥</b>：dataStream error 时 mergeWith 自动取消 heartbeat；dataStream
	 * complete （异常情况，sink 不应 complete）时通过 {@code termination.tryEmitEmpty} 让 heartbeat 被
	 * {@code takeUntilOther} 取消， 避免 mergeWith 让 heartbeat 永远运行导致 SSE 连接泄漏。
	 * </p>
	 * @param dataStream 业务事件流（已包装为 SSE)
	 * @param configPort 业务配置端口（读心跳间隔）
	 * @param logPrefix 日志前缀（区分 Controller，如 "[SSE]" / "[MCP-SSE]"）
	 * @param <T> SSE 载荷类型
	 * @return 合并后的 SSE 事件流
	 */
	public static <T> Flux<ServerSentEvent<T>> withHeartbeat(Flux<ServerSentEvent<T>> dataStream,
			BusinessConfigPort configPort, String logPrefix) {
		// 终止信号桥：dataStream complete 时通知 heartbeat 取消（error 路径 mergeWith 自动取消 heartbeat）。
		// ponytail: 用 Sinks.Empty 而非 takeUntilOther(dataStream.then()) 是为了避免重复订阅
		// dataStream（dataStream 已被 mergeWith 订阅一次，再 takeUntilOther(dataStream.then()) 会触发
		// defer 块二次执行）。
		Sinks.Empty<Void> termination = Sinks.empty();

		Flux<ServerSentEvent<T>> data = dataStream.doOnError(e -> log.error(logPrefix + " data 流异常", e))
			.doOnComplete(() -> {
				log.warn(logPrefix + " data 流完成（sink 不应 complete，请检查）");
				termination.tryEmitEmpty();
			});

		// 初始 comment 事件：立即发射，触发 reactor-netty 发送 HTTP 响应头
		Flux<ServerSentEvent<T>> connected = Flux.just(ServerSentEvent.<T>builder().comment("connected").build());

		// heartbeat 独立运行，生命周期绑定到 dataStream 终止事件；间隔从配置读取，支持运行时热更新
		long heartbeatSeconds = resolveSeconds(configPort);
		Flux<ServerSentEvent<T>> heartbeat = Flux.interval(Duration.ofSeconds(heartbeatSeconds))
			.map(i -> ServerSentEvent.<T>builder().comment("ping").build())
			.takeUntilOther(termination.asMono());

		return connected.concatWith(data.mergeWith(heartbeat))
			.doOnError(e -> log.error(logPrefix + " SSE 流异常", e))
			.doOnCancel(() -> log.info(logPrefix + " 客户端断开连接"));
	}

}