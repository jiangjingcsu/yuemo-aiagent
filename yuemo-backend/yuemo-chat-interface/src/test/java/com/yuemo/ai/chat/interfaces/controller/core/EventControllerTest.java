package com.yuemo.ai.chat.interfaces.controller.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.SessionTitleUpdated;
import com.yuemo.ai.chat.domain.model.session.identity.EventId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;

import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;

import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

/**
 * {@link EventController#globalEvents} 的 SSE 流装配单测。
 * <p>
 * <b>为何不用 {@code @WebFluxTest}</b>：SSE 流式接口不在此类测试范围（见 api-test-generator skill：SSE 归 L3
 * 层）， 且 {@link EventEnvelope#data} 是 sealed {@code SessionEvent}（无 {@code @JsonTypeInfo}
 * 判别字段）， WebTestClient 做类型化解码会因多态反序列化失败。故采用与 {@code LarkChannelServiceTest} 同风格的可编程
 * {@link FluxSink} 单测，直接验证 controller 返回的 Flux 装配语义。
 * </p>
 * <p>
 * 本测验证的点（对应背压需求隔离改动）：
 * </p>
 * <ul>
 * <li>连接建立后首元素是 {@code : connected} 注释（触发 HTTP 响应头）；</li>
 * <li>经 {@code onBackpressureBuffer(MAX)} 需求隔离后，全局事件流投递的事件信封仍按
 * {@code event:message + 原样信封} 到达下游。</li>
 * </ul>
 */
class EventControllerTest {

	/**
	 * 可编程全局事件流 sink（controller 订阅 {@code subscribeGlobal} 后由 {@link Flux#create} 回调赋值）。
	 */
	private FluxSink<EventEnvelope> globalSink;

	/** 全局事件流订阅返回的可编程 Flux（订阅时把 sink 交给测试线程，后续可随时投递信封）。 */
	private Flux<EventEnvelope> subscribeFlux() {
		return Flux.create(sink -> globalSink = sink, FluxSink.OverflowStrategy.BUFFER);
	}

	/** 构造有效配置快照（心跳间隔 30 秒，避免测试期间收到 ping 干扰断言）。 */
	private BusinessConfigSnapshot snapshot() {
		ChatSettings.ChatSection chat = new ChatSettings.ChatSection(null, null, null, null, null, null, null,
				new ChatSettings.Sse(30L), null, null, null, null, null, null);
		return new BusinessConfigSnapshot(chat, null, null, null, null, null, List.of());
	}

	/** 等待 controller 完成对全局事件流的订阅（Flux.create 回调触发，随后 sink 可安全投递）。 */
	private void awaitSink() throws InterruptedException {
		long deadline = System.currentTimeMillis() + 5000;
		while (globalSink == null && System.currentTimeMillis() < deadline) {
			Thread.sleep(10);
		}
		assertThat(globalSink).as("controller 应已订阅全局事件流").isNotNull();
	}

	/** 等待事件信封到达订阅列表（有界轮询，超时即断言失败）。 */
	private void awaitEnvelope(List<ServerSentEvent<EventEnvelope>> received, EventEnvelope envelope)
			throws InterruptedException {
		long deadline = System.currentTimeMillis() + 5000;
		boolean found = false;
		while (System.currentTimeMillis() < deadline) {
			if (received.stream().anyMatch(sse -> envelope.equals(sse.data()))) {
				found = true;
				break;
			}
			Thread.sleep(10);
		}
		assertThat(found).as("应收到事件信封").isTrue();
	}

	/** 连接建立首元素为 connected 注释；发布的事件信封经需求隔离后按 event:message 原样到达。 */
	@Test
	void should_emit_connected_comment_then_published_envelope() throws InterruptedException {
		SessionApplicationService sessionService = mock(SessionApplicationService.class);
		BusinessConfigPort configPort = mock(BusinessConfigPort.class);
		when(sessionService.subscribeGlobal()).thenReturn(subscribeFlux());
		when(configPort.current()).thenReturn(snapshot());
		EventController controller = new EventController(sessionService, configPort);

		EventEnvelope envelope = new EventEnvelope(EventId.of("evt_1"), "session.title.updated",
				new SessionTitleUpdated(SessionId.of("ses_1"), "标题", Instant.now()), 1L,
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));

		List<ServerSentEvent<EventEnvelope>> received = new CopyOnWriteArrayList<>();
		Disposable subscription = controller.globalEvents().subscribe(received::add);

		// 订阅建立后投递事件信封（onBackpressureBuffer 无界缓冲不影响透传）
		awaitSink();
		globalSink.next(envelope);
		awaitEnvelope(received, envelope);
		subscription.dispose();

		// 首个元素必须是 connected 注释（触发 SSE 响应头，reactor-netty 立即 flush）
		assertThat(received.get(0).comment()).isEqualTo("connected");
		// 事件信封以 event:message + 原样 envelope 推送（穿过 onBackpressureBuffer 不丢、不篡改）
		assertThat(received).anyMatch(sse -> "message".equals(sse.event()) && envelope.equals(sse.data()));
	}

	/** 同一连接重复投递多个信封应全部按序到达（验证无界缓冲不丢事件）。 */
	@Test
	void should_deliver_multiple_envelopes_in_order() throws InterruptedException {
		SessionApplicationService sessionService = mock(SessionApplicationService.class);
		BusinessConfigPort configPort = mock(BusinessConfigPort.class);
		when(sessionService.subscribeGlobal()).thenReturn(subscribeFlux());
		when(configPort.current()).thenReturn(snapshot());
		EventController controller = new EventController(sessionService, configPort);

		EventEnvelope first = new EventEnvelope(EventId.of("evt_1"), "session.title.updated",
				new SessionTitleUpdated(SessionId.of("ses_1"), "标题A", Instant.now()), 1L,
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));
		EventEnvelope second = new EventEnvelope(EventId.of("evt_2"), "session.title.updated",
				new SessionTitleUpdated(SessionId.of("ses_1"), "标题B", Instant.now()), 2L,
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));

		List<ServerSentEvent<EventEnvelope>> received = new CopyOnWriteArrayList<>();
		Disposable subscription = controller.globalEvents().subscribe(received::add);

		awaitSink();
		globalSink.next(first);
		globalSink.next(second);
		awaitEnvelope(received, second);
		subscription.dispose();

		// 去掉 connected 注释后，按投递顺序收到两个事件信封
		List<EventEnvelope> envelopes = received.stream()
			.filter(sse -> sse.data() != null)
			.map(ServerSentEvent::data)
			.toList();
		assertThat(envelopes).containsExactly(first, second);
	}

}
