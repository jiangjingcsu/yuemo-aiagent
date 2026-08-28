package com.yuemo.ai.chat.interfaces.controller.core;

import com.yuemo.ai.chat.application.command.AdmitPromptCommand;
import com.yuemo.ai.chat.application.result.AdmittedResult;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.interfaces.dto.AdmitPromptRequest;
import com.yuemo.ai.chat.interfaces.dto.AdmitPromptResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * prompt admit 控制器。
 * <p>
 * 对齐 opencode 的 prompt admit 模式：POST /api/session/:id/prompt 同步返回 Admitted（含 messageId）， 异步触发
 * chatStream，客户端通过 GET /api/session/:id/event 订阅事件流。
 * </p>
 * <p>
 * 流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant FE as 前端
 *     participant PC as PromptController
 *     participant APP as SessionApplicationService
 *
 *     FE->>PC: POST /api/session/:id/prompt {prompt}
 *     PC->>APP: admitPrompt(sessionId, cmd)
 *     APP-->>PC: AdmittedResult{messageId}
 *     PC-->>FE: 202 {messageId}
 *
 *     Note over APP: 异步触发 chatStream
 *     Note over FE: 客户端打开 SSE 订阅事件流
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/session/{id}/prompt")
public class PromptController {

	private final SessionApplicationService applicationService;

	public PromptController(SessionApplicationService applicationService) {
		this.applicationService = applicationService;
	}

	/**
	 * 提交 prompt。
	 * <p>
	 * 同步返回 Admitted（含 messageId），异步触发 chatStream 推送事件到 SSE 事件流。
	 * </p>
	 * <p>
	 * workspaceId 不再由前端传入：后端以 session 归属的 workspaceId 为唯一事实源自行确定 （见
	 * {@code SessionApplicationService.admitPrompt}），避免请求参数与 session 归属不一致。
	 * </p>
	 * @param id 会话 ID
	 * @param request prompt 请求
	 * @return Admitted 响应
	 */
	@PostMapping
	public ResponseEntity<AdmitPromptResponse> admit(@PathVariable String id, @RequestBody AdmitPromptRequest request) {
		// 跨字段校验：prompt 和 parts 至少有一个非空（JSR-303 无法表达跨字段约束，在 controller 层手动校验）
		boolean hasPrompt = request.prompt() != null && !request.prompt().isBlank();
		boolean hasParts = request.parts() != null && !request.parts().isEmpty();
		if (!hasPrompt && !hasParts) {
			throw new BusinessException(AppError.PARAM_MISSING, "prompt 和 parts 至少有一个非空");
		}
		AdmitPromptCommand command = request.toCommand();
		AdmittedResult result = applicationService.admitPrompt(SessionId.of(id), command);
		return ResponseEntity.status(HttpStatus.ACCEPTED).body(AdmitPromptResponse.from(result));
	}

	/**
	 * 中断当前 turn。
	 * @param id 会话 ID
	 */
	@PostMapping("/interrupt")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void interrupt(@PathVariable String id) {
		applicationService.interrupt(SessionId.of(id));
	}

}
