package com.yuemo.ai.chat.domain.enums;

/**
 * 记忆状态枚举 — 5 种生命周期状态。
 * <p>
 * 状态机（对齐 Mem0 Dream「标记取代而非删除」语义）： <pre>
 * ACTIVE ──新事实取代──&gt; SUPERSEDED（携带 supersededBy 指针，永不物理清理）
 * ACTIVE ──蒸馏合并──&gt; MERGED（携带 mergedInto 指针，永不物理清理）
 * ACTIVE ──保留评分──&gt; ARCHIVED ──restore──&gt; ACTIVE
 * ACTIVE ──用户软删──&gt; DELETED ──restore──&gt; ACTIVE；超 14 天物理清理
 * </pre> 仅 ACTIVE 参与召回（{@code Memory.isRecallable()}）。
 * </p>
 */
public enum MemoryStatus {

	/** 活跃：参与召回，UI 可见可编辑（唯一参与召回的状态） */
	ACTIVE,

	/** 已归档：不参与召回，UI 可见可恢复，保留 90 天 */
	ARCHIVED,

	/** 已删除：软删除，不参与召回，UI 不可见，超 14 天物理清理 */
	DELETED,

	/**
	 * 已被取代：被更新的事实取代（如「住东京」被「搬去大阪」取代），不参与召回，携带 supersededBy 指针指向取代者，UI
	 * 可见可追溯（演进历史保留），<b>永不物理清理</b>（审计链）
	 */
	SUPERSEDED,

	/**
	 * 已被合并：被蒸馏合并产物吸收，不参与召回，携带 mergedInto 指针指向合并产物， 默认从列表隐藏（可按状态查看），<b>永不物理清理</b>（审计链）
	 */
	MERGED

}
