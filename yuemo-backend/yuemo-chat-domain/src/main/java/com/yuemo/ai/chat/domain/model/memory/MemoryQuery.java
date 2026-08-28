package com.yuemo.ai.chat.domain.model.memory;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;

/**
 * 记忆查询条件值对象 —— 用于召回与列表查询。
 *
 * @param query 语义查询文本（用于向量搜索）
 * @param types 类型过滤（为空表示不过滤）
 * @param scopes 作用域过滤（为空表示不过滤）
 * @param statuses 状态过滤（为空表示不过滤）
 * @param workspaceId 工作区 ID 过滤（记忆作用域键，PROJECT 作用域记忆归属）
 * @param sessionId 会话 ID 过滤
 * @param topK 返回数量上限
 * @param similarityThreshold 相似度阈值（0.0~1.0）
 * @param excludeSessionTypes 是否排除会话历史类（自动召回时为 true）
 * @param includeGlobal 当前工作区上下文下是否同时可见 GLOBAL 记忆（无 workspaceId）；仅当 workspaceId 非空且为 true
 * 时生效 —— 过滤变为「workspaceId 为空 OR = 当前工作区」
 */
public record MemoryQuery(String query, List<MemoryType> types, List<MemoryScope> scopes, List<MemoryStatus> statuses,
		String workspaceId, String sessionId, int topK, double similarityThreshold, boolean excludeSessionTypes,
		boolean includeGlobal) {

	/** Agent 主动查询（全库，不限定工作区 —— 无工作区上下文的后备） */
	public static MemoryQuery forAgent(String query, int topK) {
		return new MemoryQuery(query, null, null, null, null, null, topK, 0.6, false, false);
	}

	/** Agent 主动查询（当前工作区上下文：GLOBAL + 当前 PROJECT 可见；workspaceId 为空则退化为全库） */
	public static MemoryQuery forAgent(String query, String workspaceId, int topK) {
		return new MemoryQuery(query, null, null, null, workspaceId, null, topK, 0.6, false, workspaceId != null);
	}

	/**
	 * 查重查询 —— 与保存请求同命名空间（scope + workspaceId + sessionId 一致的 ACTIVE 记忆才算可重复）。
	 * <p>
	 * 跨命名空间（不同工作区 / GLOBAL vs PROJECT / 不同会话）的相似记忆不算重复：向量相似但归属不同的 记忆互相覆盖会造成「内容替换 +
	 * 归属改写」的跨项目数据污染。查重<b>不</b>启用 GLOBAL 可见 （includeGlobal=false）：保存 PROJECT 记忆不得命中他工作区或
	 * GLOBAL 记忆。
	 * </p>
	 */
	public static MemoryQuery forDedup(String content, MemoryScope scope, String workspaceId, String sessionId,
			int topK) {
		return new MemoryQuery(content, null, List.of(scope), List.of(MemoryStatus.ACTIVE), workspaceId, sessionId,
				topK, 0.0, false, false);
	}

	/**
	 * 矛盾取代扫描查询 —— 与 forDedup 同命名空间（scope + workspaceId + sessionId 的 ACTIVE 记忆），
	 * 但面向巩固阶段：topK 取多条相似候选、threshold 由配置决定（默认 0.85），供 memory-supersede-judge
	 * 逐一判定取代/共存。命中列表包含查询记忆自身，由调用方按 id 过滤。
	 */
	public static MemoryQuery forSupersedeScan(String content, MemoryScope scope, String workspaceId, String sessionId,
			int topK, double similarityThreshold) {
		return new MemoryQuery(content, null, List.of(scope), List.of(MemoryStatus.ACTIVE), workspaceId, sessionId,
				topK, similarityThreshold, false, false);
	}

	/** 列表查询（无向量搜索，纯过滤，仅 ACTIVE 状态） */
	public static MemoryQuery forList(String workspaceId, List<MemoryStatus> statuses) {
		return new MemoryQuery(null, null, null, statuses, workspaceId, null, 0, 0.0, false, false);
	}

	/**
	 * 会话记忆级联清理查询 —— 删除 session 时定位其全部会话作用域记忆（SESSION_SUMMARY / SESSION_INSIGHT）。
	 * <p>
	 * 不限状态（含 SUPERSEDED/MERGED/DELETED 的会话记忆一并物理清理）：session 删除后这些记忆的 sessionId
	 * 过滤永远不命中，属孤儿数据，无保留价值。
	 * </p>
	 */
	public static MemoryQuery forSessionCleanup(String sessionId) {
		return new MemoryQuery(null, List.of(MemoryType.SESSION_SUMMARY, MemoryType.SESSION_INSIGHT),
				List.of(MemoryScope.SESSION), null, null, sessionId, 0, 0.0, false, false);
	}

	/** 全量列表查询（支持类型、作用域和状态过滤；workspaceId 非空时 GLOBAL 记忆同时可见） */
	public static MemoryQuery forListAll(String workspaceId, List<MemoryType> types, List<MemoryScope> scopes,
			List<MemoryStatus> statuses) {
		return new MemoryQuery(null, types, scopes, statuses, workspaceId, null, 0, 0.0, false, workspaceId != null);
	}

	/** 带关键词的搜索查询（语义搜索 + 过滤，默认阈值 0.6） */
	public static MemoryQuery forKeywordSearch(String keyword, String workspaceId, List<MemoryType> types,
			List<MemoryStatus> statuses, int topK) {
		return forKeywordSearch(keyword, workspaceId, types, statuses, topK, 0.6);
	}

	/** 带关键词的搜索查询（语义搜索 + 过滤，自定义相似度阈值；workspaceId 非空时 GLOBAL 记忆同时可见） */
	public static MemoryQuery forKeywordSearch(String keyword, String workspaceId, List<MemoryType> types,
			List<MemoryStatus> statuses, int topK, double similarityThreshold) {
		return new MemoryQuery(keyword, types, null, statuses, workspaceId, null, topK, similarityThreshold, false,
				workspaceId != null);
	}
}
