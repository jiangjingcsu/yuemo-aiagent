package com.yuemo.ai.chat.application.dto;

import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryType;

/**
 * 保存记忆命令 DTO。
 *
 * @param content 记忆内容（embedding 源文本）
 * @param type 记忆类型
 * @param scope 作用域
 * @param workspaceId 工作区 ID（PROJECT 作用域必填；记忆作用域键）
 * @param sessionId 会话 ID（SESSION 作用域可选）
 * @param tags 标签列表
 * @param source 来源（MANUAL / AUTO / AGENT）
 * @param importance 明确重要性（0.0~1.0；null 走类型默认值）
 */
public record SaveMemoryCommand(String content, MemoryType type, MemoryScope scope, String workspaceId,
		String sessionId, List<String> tags, String source, Float importance) {

	/** 便捷构造：importance 走类型默认值 */
	public SaveMemoryCommand(String content, MemoryType type, MemoryScope scope, String workspaceId, String sessionId,
			List<String> tags, String source) {
		this(content, type, scope, workspaceId, sessionId, tags, source, null);
	}

	/** 校验方法 */
	public void validate() {
		if (content == null || content.isBlank()) {
			throw new IllegalArgumentException("记忆内容不能为空");
		}
		if (type == null) {
			throw new IllegalArgumentException("记忆类型不能为空");
		}
		if (scope == null) {
			throw new IllegalArgumentException("作用域不能为空");
		}
		if (scope == MemoryScope.PROJECT && (workspaceId == null || workspaceId.isBlank())) {
			throw new IllegalArgumentException("项目级记忆必须指定 workspaceId");
		}
		if (scope == MemoryScope.SESSION && (sessionId == null || sessionId.isBlank())) {
			throw new IllegalArgumentException("会话级记忆必须指定 sessionId");
		}
	}

	/** 转换为标签 Map */
	public Map<String, String> tagMap() {
		if (tags == null || tags.isEmpty()) {
			return Map.of();
		}
		var map = new java.util.HashMap<String, String>();
		for (var t : tags) {
			map.put(t, t);
		}
		return Map.copyOf(map);
	}
}
