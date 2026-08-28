package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

/**
 * 记忆搜索请求 DTO。
 *
 * @param query 搜索关键词（用于语义搜索）
 * @param types 类型过滤（可选）
 * @param statuses 状态过滤（可选）
 * @param workspaceId 工作区 ID 过滤（可选；PROJECT 作用域记忆归属）
 * @param topK 返回数量上限（默认 10，上限 20）
 * @param similarityThreshold 相似度阈值（0.0~1.0，可选，缺省用默认 0.6）
 */
public record SearchMemoryRequest(String query, List<String> types, List<String> statuses, String workspaceId,
		Integer topK, Double similarityThreshold) {
}