package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

/**
 * 创建记忆请求 DTO。
 *
 * @param content 记忆内容文本
 * @param type 记忆类型（USER_PROFILE/USER_PREFERENCE 等）
 * @param scope 作用域（GLOBAL/PROJECT/SESSION）
 * @param workspaceId 工作区 ID（PROJECT 作用域必填；记忆作用域键）
 * @param sessionId 会话 ID（SESSION 作用域必填）
 * @param tags 标签集合
 */
public record CreateMemoryRequest(String content, String type, String scope, String workspaceId, String sessionId,
		List<String> tags) {
}