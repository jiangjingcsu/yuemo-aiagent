package com.yuemo.ai.chat.application.service;

import java.time.Instant;

import com.yuemo.ai.chat.application.event.EventBus;
import com.yuemo.ai.chat.domain.model.session.event.MemoryRecalled;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

/**
 * 记忆召回可见性协调器 —— turn 启动时发布「已注入记忆条数」事件。
 * <p>
 * 记忆注入已由 {@code MemoryIndexSectionProvider}（USER 通道全量 ACTIVE 索引，稳定前缀）接管，本协调器 不再负责向量召回与
 * ChatContext 写入（MemoryStore 已移除）；仅保留 P3 召回可见性职责：统计本 turn 注入的 记忆条数（常驻轻量索引）并发布
 * {@link MemoryRecalled}（live-only）事件，供前端展示「已召回 N 条记忆」轻量 提示，让用户感知记忆系统在生效。
 * </p>
 * <p>
 * 与 {@link MemoryExtractionCoordinator}（提取）/ {@link MemoryReflectionCoordinator}（反思）对称，
 * 三者各司记忆生命周期的一环。本协调器是顺序敏感项 —— 统计与事件发布须在 gateway 构造 LLM 消息（
 * {@code contextMessages()}）前完成，由编排器在当前 turn 调用栈内内联委托，不走异步。
 * </p>
 */
@Component
@Slf4j
public class MemoryRecallCoordinator {

	private final MemoryOperations memoryOperations;

	private final EventBus eventBus;

	public MemoryRecallCoordinator(MemoryOperations memoryOperations, EventBus eventBus) {
		this.memoryOperations = memoryOperations;
		this.eventBus = eventBus;
	}

	/**
	 * 发布「已注入记忆」可见性事件（turn 启动时调用一次）。
	 * <p>
	 * 以 {@code listActiveIndex} 全量 ACTIVE 记忆数为注入条数（与 {@code MemoryIndexSectionProvider}
	 * 同源）。 仅当条数大于 0 时发布，避免「召回 0 条」这类无意义信号刷屏。 记忆不可用/失败时降级跳过，不阻断主聊天流 （失败不向上传播，不新增故障面）。
	 * </p>
	 * @param sessionId 当前会话 ID（用于发布记忆召回可见性事件）
	 * @param workspaceId 当前工作区 ID（记忆作用域键）
	 */
	public void reportInjected(SessionId sessionId, WorkspaceId workspaceId) {
		try {
			int injected = memoryOperations.listActiveIndex(workspaceId).size();
			if (injected > 0) {
				eventBus.publish(new MemoryRecalled(sessionId, injected, Instant.now()), sessionId);
			}
		}
		catch (Exception e) {
			log.warn("[chatStream] 记忆召回可见性统计失败，跳过 | sessionId={}", sessionId, e);
		}
	}

}
