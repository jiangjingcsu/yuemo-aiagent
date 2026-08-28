package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.application.result.AdmittedResult;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;

/**
 * prompt admit 响应 DTO。
 * <p>
 * POST /api/session/:id/prompt 同步返回，客户端拿到 messageId 后打开 SSE 订阅事件流。
 * </p>
 *
 * @param messageId 分配的消息 ID（"msg_" 前缀）
 */
public record AdmitPromptResponse(PromptMessageId messageId) {

	/** 从应用层结果转换 */
	public static AdmitPromptResponse from(AdmittedResult result) {
		return new AdmitPromptResponse(result.messageId());
	}

}
