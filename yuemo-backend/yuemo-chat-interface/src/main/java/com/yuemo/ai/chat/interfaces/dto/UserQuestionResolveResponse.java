package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.domain.model.session.identity.AskId;

/**
 * 用户问题回复响应 DTO。
 *
 * @param askId 询问 id
 * @param resolved 是否回复成功（true=成功，false=askId 不存在或已超时）
 */
public record UserQuestionResolveResponse(AskId askId, boolean resolved) {
}
