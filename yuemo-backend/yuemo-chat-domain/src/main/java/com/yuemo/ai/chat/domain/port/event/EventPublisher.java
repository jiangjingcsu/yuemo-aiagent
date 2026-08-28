package com.yuemo.ai.chat.domain.port.event;

import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 事件发布器端口（driven port / 发布侧窄接口）。
 * <p>
 * 暴露给 infrastructure 层需要发布事件的适配器（如 {@code YuemoPermissionAskCoordinator}、
 * {@code YuemoUserQuestionCoordinator}），避免 infra 反向依赖 application 层的 {@code EventBus}。
 * application 层 {@code EventBus} 实现本接口，内部委托 {@code publishBatch} 统一处理 durable / live 路径。
 * </p>
 * <p>
 * <b>单入口 publish 语义</b>（设计文档 4.4 节）：落盘决策归事件自身的 {@code durable} 标志，不污染发布接口。
 * {@link #publish} 是唯一的事件发布入口——durable 事件落盘 + SSE + 同步通知，transient 事件仅 SSE。 落盘判定由
 * {@code @SessionEventType} 注解 + {@code SessionEventTypeRegistry} 反射完成，发布方无感。
 * </p>
 * <p>
 * subagent 场景的 live 事件透传也走 {@link #publish} 单入口：调用方传入父 session id 作为推送目标， transient 事件
 * （durable=false）自动不落盘、不分配 version，仅推 SSE + 同步通知（durable 列表为空， SyncSubscriber 通知为 no-op）。
 * </p>
 * <p>
 * <b>职责边界</b>：本接口仅承担"发布"语义，不暴露 subscribe / registerSyncSubscriber 等编排能力—— 后者是 application
 * 层独有职责，infra 层无需感知。
 * </p>
 *
 * @author yuemo
 */
public interface EventPublisher {

	/**
	 * 发布单个事件到事件流（单入口）。
	 * <p>
	 * <b>单入口 publish</b>（设计文档 4.4 节）：落盘与否由事件自身的 {@code durable} 标志决定， 不由调用方或发布接口决定。 实现内部按
	 * durable 标志路由：
	 * </p>
	 * <ul>
	 * <li>durable 事件 → EventStore.append（持久化 + 分配 version）+ SSE 推送 + SyncSubscriber
	 * 同步通知</li>
	 * <li>transient 事件 → 仅 SSE 推送 + SyncSubscriber 同步通知（不落盘、不分配 version）</li>
	 * </ul>
	 * <p>
	 * 所有场景（main agent / subagent / TTS 流式 / 压缩增量）均走本方法：事件推送目标由 {@code sessionId} 参数指定，
	 * 落盘与否由事件自身的 {@code durable} 标志自动路由。 subagent 场景传入父 session id 即可将 live 事件透传到父 SSE。
	 * </p>
	 * @param event 会话事件
	 * @param sessionId 会话 ID（事件推送目标 session；subagent 场景=父 session id）
	 */
	void publish(SessionEvent event, SessionId sessionId);

}
