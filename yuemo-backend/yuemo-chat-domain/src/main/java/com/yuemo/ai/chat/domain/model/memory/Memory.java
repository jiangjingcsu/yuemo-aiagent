package com.yuemo.ai.chat.domain.model.memory;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;

/**
 * 记忆聚合根 — Agent 长期记忆的核心领域对象。
 * <p>
 * 一个 Memory = 一条可被语义召回的知识片段，对应 VectorStore 中的一个 Document。
 * </p>
 */
public final class Memory {

	private final MemoryId id;

	private String content;

	private final MemoryType type;

	private final MemoryScope scope;

	private MemoryMetadata metadata;

	private final Instant createdAt;

	private Instant updatedAt;

	private Instant lastAccessedAt;

	private int accessCount;

	private MemoryStatus status;

	private float importance;

	/**
	 * 取代/合并指针：SUPERSEDED 时指向取代本记忆的新记忆 id，MERGED 时指向吸收本记忆的合并产物 id； 其余状态为 null（旧数据无此字段重建时亦为
	 * null）。保留演进历史审计链，永不物理清理。
	 */
	private String supersededBy;

	private Memory(MemoryId id, String content, MemoryType type, MemoryScope scope, MemoryMetadata metadata,
			Instant createdAt, Instant updatedAt, Instant lastAccessedAt, int accessCount, MemoryStatus status,
			float importance, String supersededBy) {
		this.id = id;
		this.content = content;
		this.type = type;
		this.scope = scope;
		this.metadata = metadata;
		this.createdAt = createdAt;
		this.updatedAt = updatedAt;
		this.lastAccessedAt = lastAccessedAt;
		this.accessCount = accessCount;
		this.status = status;
		this.importance = importance;
		this.supersededBy = supersededBy;
	}

	/** 创建新记忆（importance 取类型默认值） */
	public static Memory create(String content, MemoryType type, MemoryScope scope, MemoryMetadata metadata) {
		return create(content, type, scope, metadata, type.defaultImportance());
	}

	/** 创建新记忆（可显式指定 importance） */
	public static Memory create(String content, MemoryType type, MemoryScope scope, MemoryMetadata metadata,
			float importance) {
		Instant now = Instant.now();
		return new Memory(MemoryId.generate(), content, type, scope, metadata, now, now, now, 0, MemoryStatus.ACTIVE,
				importance, null);
	}

	/** 从持久化存储重建（supersededBy 旧数据缺失时传 null，天然向后兼容） */
	public static Memory rebuild(MemoryId id, String content, MemoryType type, MemoryScope scope,
			MemoryMetadata metadata, Instant createdAt, Instant updatedAt, Instant lastAccessedAt, int accessCount,
			MemoryStatus status, float importance, String supersededBy) {
		return new Memory(id, content, type, scope, metadata, createdAt, updatedAt, lastAccessedAt, accessCount, status,
				importance, supersededBy);
	}

	/** 记录一次访问（召回时调用） */
	public void recordAccess() {
		this.lastAccessedAt = Instant.now();
		this.accessCount++;
	}

	/** 更新内容（查重命中重复时合并更新） */
	public void updateContent(String newContent) {
		this.content = newContent;
		this.updatedAt = Instant.now();
	}

	/** 标记为已归档（不参与召回） */
	public void archive() {
		this.status = MemoryStatus.ARCHIVED;
		this.updatedAt = Instant.now();
	}

	/** 软删除 */
	public void softDelete() {
		this.status = MemoryStatus.DELETED;
		this.updatedAt = Instant.now();
	}

	/**
	 * 标记被取代：被新事实取代（如居住地变更），退出召回，指针指向取代者保留审计链。
	 * @param replacementId 取代者记忆 id；可空（蒸馏判定「过时但无明确取代者」场景）
	 */
	public void markSuperseded(String replacementId) {
		this.status = MemoryStatus.SUPERSEDED;
		this.supersededBy = replacementId;
		this.updatedAt = Instant.now();
	}

	/** 标记被合并产物吸收：退出召回，指针指向合并产物 */
	public void markMerged(String mergedIntoId) {
		this.status = MemoryStatus.MERGED;
		this.supersededBy = mergedIntoId;
		this.updatedAt = Instant.now();
	}

	/** 恢复（从 ARCHIVED/DELETED/SUPERSEDED/MERGED 恢复为 ACTIVE，同时清空取代/合并指针） */
	public void restore() {
		this.status = MemoryStatus.ACTIVE;
		this.supersededBy = null;
		this.updatedAt = Instant.now();
	}

	/** 计算当前保留评分 */
	public RetentionScore computeRetentionScore() {
		return RetentionScore.compute(importance, lastAccessedAt, accessCount, Instant.now());
	}

	/** 调整重要性（手动提升/降低） */
	public void adjustImportance(float delta) {
		this.importance = Math.min(1.0f, Math.max(0.0f, this.importance + delta));
		this.updatedAt = Instant.now();
	}

	// ============ 只读属性 ============

	public MemoryId id() {
		return id;
	}

	public String content() {
		return content;
	}

	public MemoryType type() {
		return type;
	}

	public MemoryScope scope() {
		return scope;
	}

	public MemoryMetadata metadata() {
		return metadata;
	}

	public Instant createdAt() {
		return createdAt;
	}

	public Instant updatedAt() {
		return updatedAt;
	}

	public Instant lastAccessedAt() {
		return lastAccessedAt;
	}

	public int accessCount() {
		return accessCount;
	}

	public MemoryStatus status() {
		return status;
	}

	/** 取代/合并指针（SUPERSEDED→取代者 id，MERGED→合并产物 id，其余为 null） */
	public String supersededBy() {
		return supersededBy;
	}

	public float importance() {
		return importance;
	}

	/**
	 * 召回优先级评分（importance × 时新衰减）—— 一级索引瘦身的排序依据。
	 * <p>
	 * 衰减公式 {@code importance / (1 + 距更新天数)}：新记忆近满分，30 天前的记忆权重减半。 用于记忆量增长后从「作用域全量索引」收窄为
	 * 「价值 top-N」，控制每 turn 常驻 token 成本（对齐 ChatGPT 总量控制 / hermes 检索过滤规避的同一问题）。
	 * </p>
	 * <p>
	 * ponytail: 简单启发式，天花板是「重要性极高但长期未更新的记忆会沉底」（如用户核心偏好一年未变）； 后续如需精确控制可升级为可配置衰减系数或分类型配额。
	 * </p>
	 */
	public double recallPriority() {
		long days = updatedAt() != null ? ChronoUnit.DAYS.between(updatedAt, Instant.now()) : 0;
		return importance() / (1.0 + days);
	}

	/** 是否为会话历史类 */
	public boolean isSessionType() {
		return type.isSessionType();
	}

	/** 是否参与召回 */
	public boolean isRecallable() {
		return status == MemoryStatus.ACTIVE;
	}

}
