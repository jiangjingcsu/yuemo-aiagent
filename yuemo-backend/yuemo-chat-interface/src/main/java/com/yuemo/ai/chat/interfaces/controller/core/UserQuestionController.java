package com.yuemo.ai.chat.interfaces.controller.core;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.yuemo.ai.chat.application.service.UserQuestionApplicationService;
import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.interfaces.dto.UserQuestionResolveRequest;
import com.yuemo.ai.chat.interfaces.dto.UserQuestionResolveResponse;

import jakarta.validation.Valid;

import lombok.extern.slf4j.Slf4j;

/**
 * 用户问题询问控制器（REST）。
 *
 * <p>
 * 提供 AskUserQuestion 工具阻塞-回复机制的 REST 端点。 前端收到 {@code session.next.user_question.asked}
 * SSE 事件后展示多问题选择对话框， 用户选择后调用本端点提交答案，唤醒阻塞的工具执行线程。
 * </p>
 *
 * <p>
 * 对齐 5.0 的 {@code POST /sessions/{id}/questions/{askId}/resolve} 端点， 6.0 调整路径为
 * {@code /api/session/{id}/questions/{askId}/resolve} 与 SessionController 路径前缀一致。
 * </p>
 *
 * <p>
 * 端点列表：
 * </p>
 * <ul>
 * <li>POST /api/session/:id/questions/:askId/resolve — 回复用户问题询问</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/session")
@Slf4j
public class UserQuestionController {

	private final UserQuestionApplicationService userQuestionApplicationService;

	public UserQuestionController(UserQuestionApplicationService userQuestionApplicationService) {
		this.userQuestionApplicationService = userQuestionApplicationService;
	}

	/**
	 * 回复用户问题询问。
	 * <p>
	 * 前端收到 {@code session.next.user_question.asked} 事件后展示多问题选择对话框， 用户选择后调用此端点提交答案。
	 * answers 为 question 文本 → 选中 option label 的映射（多选时多个 label 以逗号分隔）。
	 * </p>
	 * @param id 会话 id
	 * @param askId 询问 id（来自 SSE 事件）
	 * @param request 答案请求体
	 * @return 回复结果（resolved=true 表示唤醒阻塞线程成功，false 表示 askId 不存在或已超时）
	 */
	@PostMapping("/{id}/questions/{askId}/resolve")
	public ResponseEntity<UserQuestionResolveResponse> resolveUserQuestion(@PathVariable String id,
			@PathVariable String askId, @Valid @RequestBody UserQuestionResolveRequest request) {
		AskId askIdValue = AskId.of(askId);
		log.info("[USER-QUESTION-RESOLVE] session={} askId={} answers={}", id, askIdValue, request.answers());
		boolean resolved = userQuestionApplicationService.resolveUserQuestion(askIdValue, request.answers());
		return ResponseEntity.ok(new UserQuestionResolveResponse(askIdValue, resolved));
	}

}
