package com.yuemo.ai.chat.domain.model.memory;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * 记忆元数据 —— 存储非核心字段（标签、来源、关联 ID 等）。
 * <p>
 * 所有元数据字段以 Map 形式存储，便于向 VectorStore Document.metadata 直接映射。
 * </p>
 *
 * @param tags 标签集合（用于分类与过滤）
 * @param source 来源（MANUAL / AUTO / AGENT）
 * @param workspaceId 关联工作区 ID（PROJECT 作用域必填；记忆作用域键，而非磁盘路径）
 * @param sessionId 关联会话 ID（SESSION 作用域必填）
 * @param extra 扩展属性
 */
public record MemoryMetadata(Map<String, String> tags, String source, String workspaceId, String sessionId,
		Map<String, Object> extra) {

	/** 创建元数据 */
	public static MemoryMetadata create(Map<String, String> tags, String source, String workspaceId, String sessionId,
			Map<String, Object> extra) {
		return new MemoryMetadata(tags != null ? Map.copyOf(tags) : Map.of(), source != null ? source : "MANUAL",
				workspaceId, sessionId, extra != null ? Map.copyOf(extra) : Map.of());
	}

	/** 转换为 VectorStore Document metadata Map */
	public Map<String, Object> toDocumentMetadata() {
		var map = new HashMap<String, Object>();
		map.put("source", source);
		if (workspaceId != null)
			map.put("workspaceId", workspaceId);
		if (sessionId != null)
			map.put("sessionId", sessionId);
		if (tags != null && !tags.isEmpty())
			map.put("tags", String.join(",", tags.keySet()));
		if (extra != null)
			map.putAll(extra);
		return Map.copyOf(map);
	}

	/**
	 * Document metadata 中的核心字段 —— 由 Memory 自身字段承载，不得混入 extra。
	 * <p>
	 * 历史事故（2026-08-22 删除失效）：fromDocumentMetadata 曾把核心字段一并收进 extra， round-trip 写回时
	 * {@link #toDocumentMetadata()} 的 putAll 用 extra 里的旧值覆盖了 Memory 上的最新值 —— 软删除后
	 * save，status 被 extra 里的旧 ACTIVE 覆盖， 导致删除/恢复/更新/访问计数等一切「读-改-写」静默失效。
	 * </p>
	 * <p>
	 * 该清单须与 SpringAiVectorMemoryRepository.toDocument 写入的核心字段保持一致。
	 * </p>
	 */
	private static final Set<String> CORE_DOCUMENT_KEYS = Set.of("id", "type", "scope", "status", "importance",
			"createdAt", "updatedAt", "lastAccessedAt", "accessCount", "source", "workspaceId", "sessionId", "tags",
			// SimpleVectorStore 检索时附加的相似度距离，非业务数据
			"distance");

	/** 从 VectorStore Document metadata 解析 */
	public static MemoryMetadata fromDocumentMetadata(Map<String, Object> metadata) {
		if (metadata == null) {
			return new MemoryMetadata(Map.of(), "MANUAL", null, null, Map.of());
		}
		var tags = Map.<String, String>of();
		var tagStr = metadata.get("tags");
		if (tagStr instanceof String s && !s.isBlank()) {
			var tagMap = new HashMap<String, String>();
			for (var t : s.split(",")) {
				tagMap.put(t, t);
			}
			tags = Map.copyOf(tagMap);
		}
		var source = (String) metadata.getOrDefault("source", "MANUAL");
		var workspaceId = (String) metadata.get("workspaceId");
		var sessionId = (String) metadata.get("sessionId");
		// extra 仅收真正的扩展字段：剔除本类字段与 Memory 核心字段（见 CORE_DOCUMENT_KEYS 注释）
		var extra = new HashMap<String, Object>(metadata);
		extra.keySet().removeAll(CORE_DOCUMENT_KEYS);
		return new MemoryMetadata(tags, source, workspaceId, sessionId, Map.copyOf(extra));
	}
}
