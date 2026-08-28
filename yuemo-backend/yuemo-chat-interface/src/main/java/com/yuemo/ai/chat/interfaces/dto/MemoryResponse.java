package com.yuemo.ai.chat.interfaces.dto;

import java.time.Instant;
import java.util.List;

import com.yuemo.ai.chat.domain.model.memory.Memory;

/**
 * 记忆详情响应 DTO。
 *
 * @param id 记忆 ID
 * @param content 记忆内容
 * @param type 记忆类型
 * @param scope 作用域
 * @param status 状态
 * @param importance 重要性（0.0~1.0）
 * @param accessCount 访问次数
 * @param lastAccessedAt 上次访问时间
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 * @param workspaceId 工作区 ID（记忆作用域键；展示路径由前端经工作区信息映射）
 * @param sessionId 会话 ID
 * @param tags 标签集合
 * @param source 来源
 * @param vectorSimilarity 向量相似度（仅语义搜索时返回，其他接口为 null）
 * @param combinedScore 综合分（向量相似度 + 关键词命中加分，仅语义搜索时返回，其他接口为 null）
 */
public record MemoryResponse(String id, String content, String type, String scope, String status, float importance,
		int accessCount, Instant lastAccessedAt, Instant createdAt, Instant updatedAt, String workspaceId,
		String sessionId, List<String> tags, String source, Double vectorSimilarity, Double combinedScore) {

	/** 从领域对象转换（非语义搜索场景，相似度为 null） */
	public static MemoryResponse from(Memory memory) {
		return from(memory, null, null);
	}

	/** 从领域对象转换（语义搜索场景，携带向量相似度与综合分） */
	public static MemoryResponse from(Memory memory, Double vectorSimilarity, Double combinedScore) {
		List<String> tagList = memory.metadata().tags().keySet().stream().toList();
		return new MemoryResponse(memory.id().value(), memory.content(), memory.type().name(), memory.scope().name(),
				memory.status().name(), memory.importance(), memory.accessCount(), memory.lastAccessedAt(),
				memory.createdAt(), memory.updatedAt(), memory.metadata().workspaceId(), memory.metadata().sessionId(),
				tagList, memory.metadata().source(), vectorSimilarity, combinedScore);
	}
}