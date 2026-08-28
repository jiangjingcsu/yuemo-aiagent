package com.yuemo.ai.chat.domain.port.memory;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryId;
import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.domain.model.memory.ScoredMemory;

/**
 * 记忆仓储端口 — 持久化与查询接口。
 * <p>
 * 由 infrastructure 层的 SpringAiVectorMemoryRepository 实现， 底层使用 Spring AI SimpleVectorStore
 * 作为 SSOT。
 * </p>
 */
public interface MemoryRepository {

	/** 保存记忆（新增或更新） */
	Memory save(Memory memory);

	/**
	 * 原子读-改-写 —— 在写锁内读取最新状态，经 mutator 变更后写回。
	 * <p>
	 * 防止「findById → 内存变更 → save」三步之间被并发写（如访问计数批量刷新、并行工具执行） 用旧状态覆盖（典型症状：刚软删除的记忆被旧 ACTIVE
	 * 快照「复活」）。
	 * </p>
	 * @param mutator 基于锁内最新状态的变更函数；返回 null 表示跳过写回（如已删除/已归档不刷新）
	 * @return 最终状态；记忆不存在或 mutator 跳过时返回 empty
	 */
	Optional<Memory> mutate(MemoryId id, UnaryOperator<Memory> mutator);

	/** 根据 ID 查询 */
	Optional<Memory> findById(MemoryId id);

	/** 按查询条件搜索（语义搜索或过滤搜索） */
	List<Memory> search(MemoryQuery query);

	/**
	 * 语义搜索并返回评分结果（记忆 + 向量相似度 + 综合分）。
	 * <p>
	 * 与 {@link #search} 共用同一套向量宽召回 + 融合精排逻辑，仅返回值额外携带检索评分， 供前端展示「语义相似度」。
	 * </p>
	 */
	List<ScoredMemory> searchScored(MemoryQuery query);

	/**
	 * 查询内容与现有记忆的最大相似度（用于保存时查重）。
	 * <p>
	 * 查重范围由 {@code query} 的命名空间过滤（scope/workspaceId/sessionId，通常经
	 * {@link MemoryQuery#forDedup} 构造）限定：跨命名空间的相似记忆不算重复，防止跨项目/跨作用域互相覆盖。 embedding
	 * 不可用等任何异常降级返回 0（按新建处理）。
	 * </p>
	 * @param query 查重查询（query 文本为待查重内容，过滤器限定命名空间）
	 * @return 最大相似度 [0,1]，失败时 0
	 */
	float maxSimilarity(MemoryQuery query);

	/** 列出所有符合条件的记忆（无向量搜索，纯过滤） */
	List<Memory> listAll(MemoryQuery query);

	/** 删除记忆（物理删除） */
	void delete(MemoryId id);

	/** 统计指定状态的记忆数量 */
	long countByStatus(String status);

	/** 统计所有状态的记忆数量 */
	Map<String, Long> countByAllStatuses();

	/** 列出所有记忆（用于批量处理，无过滤） */
	List<Memory> listAll();

}
