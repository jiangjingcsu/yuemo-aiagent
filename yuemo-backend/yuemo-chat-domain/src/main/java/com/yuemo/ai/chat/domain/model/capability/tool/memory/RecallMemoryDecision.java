package com.yuemo.ai.chat.domain.model.capability.tool.memory;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * RecallMemory 决策 —— 查询记忆操作。
 *
 * @param query 查询文本
 * @param maxResults 最大返回条数
 * @param scope 检索范围（memory=语义记忆库，session=当前会话历史原文）
 */
public record RecallMemoryDecision(String query, int maxResults, String scope) implements Decision {
}
