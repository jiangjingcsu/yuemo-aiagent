package com.yuemo.ai.chat.application.service;

import java.util.Map;

import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.port.question.UserQuestionAskPort;

import org.springframework.stereotype.Component;

/**
 * 用户问题询问应用服务（薄委派）。
 *
 * <p>
 * 接口层 {@code UserQuestionController} 通过本服务调用 domain 端口 {@link UserQuestionAskPort}，
 * 避免接口层直接依赖 domain 端口，符合 DDD 严格分层（interface → application → domain）。
 * </p>
 *
 * <p>
 * 业务规则集中在 {@link UserQuestionAskPort} 实现内（Coordinator 完成 CompletableFuture 唤醒）， 本服务仅做委派。
 * </p>
 */
@Component
public final class UserQuestionApplicationService {

	private final UserQuestionAskPort userQuestionAskPort;

	public UserQuestionApplicationService(UserQuestionAskPort userQuestionAskPort) {
		this.userQuestionAskPort = userQuestionAskPort;
	}

	/**
	 * 回复用户问题询问，唤醒阻塞的工具执行线程。
	 * @param askId 询问 id（来自 SSE 事件）
	 * @param answers question 文本 → 选中 option label 的映射（多选时多个 label 以逗号分隔）
	 * @return true 表示唤醒成功，false 表示 askId 不存在或已超时
	 */
	public boolean resolveUserQuestion(AskId askId, Map<String, String> answers) {
		return userQuestionAskPort.resolve(askId, answers);
	}

}
