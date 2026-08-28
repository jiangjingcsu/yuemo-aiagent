package com.yuemo.ai.chat.domain.model.capability.tool.memory;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * RecallMemory 工具输入 —— 主动查询记忆库。
 *
 * @param query 查询文本（必填）
 * @param maxResults 最大返回条数（默认 5）
 * @param scope 检索范围（可选，默认 "memory" 语义记忆库；"session" 检索当前会话历史原文）
 */
public record RecallMemoryInput(String query, Integer maxResults, String scope) implements ToolInput {

	/** 便捷构造：scope 默认走语义记忆库 */
	public RecallMemoryInput(String query, Integer maxResults) {
		this(query, maxResults, null);
	}
}
