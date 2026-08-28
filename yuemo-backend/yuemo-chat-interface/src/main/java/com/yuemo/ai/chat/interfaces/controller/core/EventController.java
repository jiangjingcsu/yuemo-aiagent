package com.yuemo.ai.chat.interfaces.controller.core;

import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.interfaces.controller.SseHeartbeat;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import reactor.core.publisher.Flux;

/**
 * 事件流控制器（全局 SSE）。
 * <p>
 * 全局 SSE 架构：1 条全局 SSE 连接承载所有 workspace、所有 session 的 durable + live 事件， envelope 顶层带
 * workspaceId 供前端按 (workspaceId, sessionId) 路由。 彻底绕过浏览器同源 SSE 连接数限制（HTTP/1.1 每 origin
 * 最多 6 条 TCP），无论开多少 workspace/session 都只占 1 条连接。
 * </p>
 * <ul>
 * <li>GET /api/events — 全局事件流（SSE，durable + live 全量推送）</li>
 * <li>前端用 HTTP 快照做首屏基线：GET /api/session/{id}/events 拿 cutoff seq（见 SessionController）</li>
 * </ul>
 * <p>
 * SSE wire 格式（完全照搬 opencode）：
 * </p>
 * <pre>
 * event: message
 * data: {"id":"evt_xxx","type":"session.next.text.delta","data":{...},"seq":1,"workspaceId":"ws_xxx"}
 * </pre>
 * <p>
 * 心跳用 {@code : ping} 注释行（30 秒间隔），前端自动忽略。
 * </p>
 *
 * <p>
 * SSE 三流合并流程（termination 信号桥设计）：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TB
 *     A["客户端 GET /api/events"] --> B["EventController.globalEvents"]
 *     B --> C["connected Flux（初始 comment 事件，立即发射）"]
 *     B --> D["dataStream（订阅 applicationService.subscribeGlobal）"]
 *     B --> T["termination Sinks.Empty（终止信号桥）"]
 *     B --> E["heartbeat Flux.interval(30s)"]
 *
 *     C --> F["concatWith(dataStream.mergeWith(heartbeat))"]
 *     D --> F
 *     E --> F
 *
 *     D -.->|onError| H["log.error（mergeWith 自动取消 heartbeat）"]
 *     D -.->|onComplete| I["log.warn + termination.tryEmitEmpty"]
 *     T -.->|信号触发| E2["heartbeat takeUntilOther 取消"]
 *
 *     F -.->|onError| J["log.error SSE 流异常"]
 *     F -.->|onCancel| K["log.info 客户端断开"]
 *
 *     Note over D,T: heartbeat 生命周期绑定到 dataStream 终止事件<br/>dataStream complete/error 时通过 termination 取消 heartbeat<br/>避免 mergeWith 中 heartbeat 永不终止导致 SSE 连接泄漏
 * ```
 * @formatter:on
 */
@Slf4j
@RestController
@RequestMapping("/api")
public class EventController {

	private final SessionApplicationService applicationService;

	private final BusinessConfigPort configPort;

	public EventController(SessionApplicationService applicationService, BusinessConfigPort configPort) {
		this.applicationService = applicationService;
		this.configPort = configPort;
	}

	/**
	 * 全局事件流（SSE，durable + live 全量推送，跨所有 workspace/session）。
	 * <p>
	 * 全局 SSE 架构：1 条全局 SSE 连接承载所有事件，envelope 顶层带 workspaceId 供前端按 (workspaceId, sessionId)
	 * 路由。 前端用 HTTP 快照做首屏基线（拿 cutoff seq），SSE 中 seq &gt; cutoff 的 durable 事件增量 apply，按 seq
	 * 去重。
	 * </p>
	 * <p>
	 * 前端应用启动即订阅，切换 session/workspace 不断开 SSE。 断线重连后对当前 session 补一次 HTTP 拉取即可 （seq 不用于续传）。
	 * </p>
	 * <p>
	 * 连接建立时立即发送一个 {@code : connected} comment 事件，触发 reactor-netty 立即发送 HTTP 响应头。 否则当 data
	 * Flux 无元素（如无活跃 session）时，响应头要等 heartbeat 第一个 ping（30秒）才发送， 导致前端 EventSource.onopen
	 * 超时。
	 * </p>
	 * <p>
	 * heartbeat 生命周期绑定到 dataStream 终止事件：dataStream error 时 mergeWith 会自动取消
	 * heartbeat（Flux.error 终止合并流）；dataStream complete（异常情况，sink 不应 complete）时通过
	 * {@code termination.tryEmitEmpty} 让 heartbeat 被 {@code takeUntilOther} 取消， 避免
	 * mergeWith 让 heartbeat 永远运行导致 SSE 连接泄漏。
	 * </p>
	 * @return SSE 事件流（durable + live 全量，按 envelope.workspaceId + data.sessionId 路由）
	 */
	@GetMapping(value = "/events", produces = "text/event-stream")
	public Flux<ServerSentEvent<EventEnvelope>> globalEvents() {
		log.info("[SSE] 客户端订阅全局事件流");

		Flux<EventEnvelope> data = applicationService.subscribeGlobal()
			// 需求隔离：globalSink 是 multicast，Reactor 按「最慢订阅者」分发（conforming to lowest
			// demand）。
			// 客户端 SSE 卡顿/停摆时 WebFlux writer 的 demand 会归零（reactor-netty 尊重 channel
			// writability），
			// 若不隔离会把整个 sink 拖停、连带飞书等镜像通道一起停摆。
			// onBackpressureBuffer(MAX) 使本订阅对上游始终持有无界请求，客户端积压只发生在自身缓冲（断开时随连接释放），
			// 不再传导回 globalSink（约定同 LarkChannelService，此处无阻塞 IO 故无需 publishOn）。
			.onBackpressureBuffer(Integer.MAX_VALUE);
		Flux<ServerSentEvent<EventEnvelope>> dataStream = data.map(this::toSse);
		return SseHeartbeat.withHeartbeat(dataStream, configPort, "[SSE]");
	}

	/** 将 EventEnvelope 包装为 SSE event:message 格式 */
	private ServerSentEvent<EventEnvelope> toSse(EventEnvelope envelope) {
		return ServerSentEvent.<EventEnvelope>builder().event("message").data(envelope).build();
	}

}
