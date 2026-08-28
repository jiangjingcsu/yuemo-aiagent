package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.domain.model.session.identity.AskId;

/**
 * 权限询问回复响应 DTO。
 *
 * @param askId 询问 id
 * @param resolved 是否回复成功（true=成功，false=askId 不存在或已超时）
 */
public record PermissionResolveResponse(AskId askId, boolean resolved) {
}
