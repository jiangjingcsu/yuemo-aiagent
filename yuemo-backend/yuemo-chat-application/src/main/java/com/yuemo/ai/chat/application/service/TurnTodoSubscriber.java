package com.yuemo.ai.chat.application.service;

import java.util.List;

import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.TurnStarted;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.repository.TodoRepository;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

/**
 * 会话待办清单订阅器 —— 收到 TurnStarted 事件时清空上一 turn 的 todos。
 * <p>
 * 由编排器在 turn 启动时以闭包注册为 per-session 同步订阅者，turn 结束随 EventBus 统一注销。 覆盖式写入空列表， 确保每个 turn 的
 * todos 只反映当前 turn 的任务清单，不污染下一个 turn。仅作旁路动作，不参与 turn 主流程。
 * </p>
 */
@Component
@Slf4j
public class TurnTodoSubscriber {

	private final TodoRepository todoRepository;

	public TurnTodoSubscriber(TodoRepository todoRepository) {
		this.todoRepository = todoRepository;
	}

	/**
	 * 处理事件批：仅在命中 TurnStarted 时清空 todos。
	 * @param envelopes 本次发布的 durable 事件批
	 * @param workspaceId 工作区 ID（定位项目目录）
	 * @param sessionId 会话 ID
	 */
	public void onTurnStarted(List<EventEnvelope> envelopes, WorkspaceId workspaceId, SessionId sessionId) {
		boolean hasStarted = envelopes.stream().anyMatch(e -> e.data() instanceof TurnStarted);
		if (!hasStarted) {
			return;
		}
		try {
			todoRepository.save(workspaceId, sessionId, List.of());
		}
		catch (Exception e) {
			log.warn("[chatStream] 清空 todos 失败，不阻断 turn: sessionId={}", sessionId, e);
		}
	}

}