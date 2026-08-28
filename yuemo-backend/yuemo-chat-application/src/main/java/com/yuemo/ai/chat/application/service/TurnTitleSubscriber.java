package com.yuemo.ai.chat.application.service;

import java.util.List;

import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.Prompted;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.TitleGenerator;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

/**
 * 会话标题订阅器 —— 收到首条 prompt（Prompted 事件）且 session 尚无标题时触发异步标题生成。
 * <p>
 * 由编排器在 turn 启动时以闭包注册为 per-session 同步订阅者，turn 结束随 EventBus 统一注销。 仅作旁路动作，不参与 turn
 * 主流程；{@link TitleGenerator#generate} 直接操作传入的 session 实例，确保标题写回与 turn 结束 持久化共用同一对象。
 * </p>
 */
@Component
@Slf4j
public class TurnTitleSubscriber {

	private final TitleGenerator titleGenerator;

	public TurnTitleSubscriber(TitleGenerator titleGenerator) {
		this.titleGenerator = titleGenerator;
	}

	/**
	 * 处理事件批：仅在命中 Prompted 且 session 尚无标题时触发标题生成。
	 * @param envelopes 本次发布的 durable 事件批
	 * @param session 本 turn 的会话聚合根（直接操作该实例，与 turn 结束持久化共用同一对象）
	 * @param prompt 首条用户输入文本
	 * @param workspace 工作区聚合根
	 */
	public void onPrompted(List<EventEnvelope> envelopes, Session session, String prompt, Workspace workspace) {
		if (session.title() != null) {
			return;
		}
		boolean hasPrompted = envelopes.stream().anyMatch(e -> e.data() instanceof Prompted);
		if (!hasPrompted) {
			return;
		}
		try {
			titleGenerator.generate(session, prompt, workspace);
		}
		catch (Exception e) {
			log.warn("[chatStream] 标题生成失败，不阻断 turn: sessionId={}", session.id(), e);
		}
	}

}