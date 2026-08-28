package com.yuemo.ai.chat.domain.port.memory;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryRecallResult;
import com.yuemo.ai.chat.domain.model.memory.RetentionScore;
import com.yuemo.ai.chat.domain.model.memory.ScoredMemory;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 记忆应用端口 —— 供 infrastructure 层（ToolExecutor、Advisor）及 interface 层（Controller）调用的记忆用例。
 * <p>
 * 遵循 DDD 依赖倒置：domain 层定义端口，application 层实现（MemoryApplicationService）， infrastructure /
 * interface 层通过依赖注入使用，避免外层对内层的反向依赖。
 * </p>
 */
public interface MemoryOperations {

	/** 保存记忆（含查重合并） */
	SaveResult save(SaveRequest request);

	/**
	 * Agent 主动查询（包含会话历史类）。
	 * @param query 查询文本
	 * @param workspaceId 当前工作区上下文；非空时召回范围限定为 GLOBAL + 当前工作区记忆（防止跨项目泄漏），
	 * 为空则退化为全库检索（无工作区上下文的后备，如自检场景）
	 */
	MemoryRecallResult recallForAgent(String query, WorkspaceId workspaceId, int topK);

	/** 会话历史检索（L2 情景记忆 / RecallMemory 工具 scope=session）—— 从 jsonl 事件流重建消息文本并按关键词检索 */
	List<SessionHit> searchSessionHistory(String query, SessionId sessionId, int topK);

	/** 会话历史检索命中项（一条会话消息） */
	record SessionHit(SessionId sessionId, String role, String content) {
	}

	/** 按 ID 查询 */
	Optional<Memory> findById(String id);

	/** 列表查询（按工作区 ID + 状态过滤） */
	List<Memory> list(WorkspaceId workspaceId, List<MemoryStatus> statuses);

	/** 全量列表查询（无状态过滤，支持类型、作用域和状态过滤） */
	List<Memory> listAll(WorkspaceId workspaceId, List<MemoryType> types, List<MemoryScope> scopes,
			List<MemoryStatus> statuses);

	/** 记忆索引数据（聚合 GLOBAL + 当前 WORKSPACE 的 ACTIVE 记忆，用于常驻轻量索引注入） */
	List<Memory> listActiveIndex(WorkspaceId workspaceId);

	/**
	 * 合并多条记忆为一条（蒸馏用）。
	 * <p>
	 * 创建一条合并后的 ACTIVE 记忆（携带合并内容），源记忆标记为 MERGED（携带 mergedInto 指针指向合并产物， 退出召回但不物理删除，保留审计链）。
	 * </p>
	 * @param mergedContent 合并后的精炼记忆内容
	 * @param type 合并后记忆类型（与碎片同类型）
	 * @param scope 合并后记忆作用域
	 * @param importance 合并后记忆重要性（非正数时取源记忆中最大的重要性）
	 * @param sourceIds 待合并的源记忆 id 列表
	 * @param workspaceId 工作区 ID（PROJECT 作用域必填）
	 * @return 合并后的新记忆
	 */
	Memory mergeMemories(String mergedContent, MemoryType type, MemoryScope scope, float importance,
			List<String> sourceIds, WorkspaceId workspaceId);

	/**
	 * 标记记忆被取代（退出召回，携带指针保留审计链，不物理删除）。
	 * @param id 被取代的记忆 id
	 * @param supersededById 取代者记忆 id；null 表示「判定过时但无明确取代者」（如蒸馏判定的矛盾记忆）
	 */
	void markSuperseded(String id, String supersededById);

	/**
	 * 矛盾取代扫描检索：同命名空间（scope + workspaceId + sessionId）内按内容检索相似 ACTIVE 记忆。
	 * <p>
	 * 命中列表包含查询记忆自身（完全相同的内容必然最相似），调用方按 id 过滤后交由取代判定。
	 * </p>
	 */
	List<Memory> searchInNamespace(String content, MemoryScope scope, WorkspaceId workspaceId, SessionId sessionId,
			int topK, double similarityThreshold);

	/** 关键词搜索（语义搜索 + 过滤；similarityThreshold 为 null 时用默认阈值 0.6） */
	List<Memory> searchByKeyword(String keyword, WorkspaceId workspaceId, List<MemoryType> types,
			List<MemoryStatus> statuses, int topK, Double similarityThreshold);

	/**
	 * 语义搜索并返回评分结果（记忆 + 向量相似度 + 综合分）。
	 * <p>
	 * 检索逻辑与 {@link #searchByKeyword} 一致，仅返回值额外携带检索评分， 供接口层透传给前端展示「语义相似度」。
	 * </p>
	 */
	List<ScoredMemory> searchByKeywordScored(String keyword, WorkspaceId workspaceId, List<MemoryType> types,
			List<MemoryStatus> statuses, int topK, Double similarityThreshold);

	/** 更新记忆内容与重要性 */
	Optional<Memory> update(String id, String newContent, Float newImportance);

	/** 软删除 */
	void softDelete(String id);

	/** 归档（ACTIVE -> ARCHIVED，退出召回与注入，可恢复，不物理删除） */
	void archive(String id);

	/** 恢复（ARCHIVED/DELETED -> ACTIVE） */
	void restore(String id);

	/** 彻底删除（物理删除，不可恢复） */
	void purge(String id);

	/** 按状态统计数量 */
	long countByStatus(String status);

	/**
	 * 存量压缩摘要记忆修复 —— 扫描全库 ACTIVE 的 SESSION_SUMMARY 记忆，内容超过
	 * {@code memory.compaction-summary-max-chars}（当前生效配置）的按共享截断语义就地截断 （保留 compactionId
	 * 指针），对齐新入库时的长度治理。
	 * <p>
	 * 一次性存量修复（前端手动触发），不影响后续新摘要入库路径（MemoryCompactionHookImpl 保存前已截断）； 配置缺失时返回 0 不执行。
	 * </p>
	 * @return 实际修复的记忆条数
	 */
	int repairCompactionSummaries();

	/** 重新计算所有记忆的保留评分并自动归档 */
	int recalculateAndArchive(float archiveScoreBelow, int archiveAfterDays, float minImportance);

	/** 清理已物理删除超过指定天数的记忆 */
	int purgeExpiredDeleted(int daysSinceDeleted);

	/**
	 * 会话记忆级联清理（物理删除）—— 删除 session 时调用，清理该会话全部 SESSION 作用域记忆 （SESSION_SUMMARY /
	 * SESSION_INSIGHT，不限状态）。
	 * <p>
	 * 对齐「会话私有数据随会话级联删除」语义（opencode cascade 模式）；蒸馏产出的跨会话记忆 （GLOBAL/PROJECT
	 * 作用域）不受影响（ChatGPT 解耦模式）。session 删除后这些记忆的 sessionId 过滤永远不命中，属孤儿数据，故物理删而非软删（软删还会被
	 * purgeExpiredDeleted 延迟清理）。
	 * </p>
	 * @param sessionId 已删除的会话 ID
	 * @return 清理条数
	 */
	int purgeSessionMemories(SessionId sessionId);

	/** 统计所有状态的记忆数量 */
	Map<String, Long> countByAllStatuses();

	/** 保存请求 */
	record SaveRequest(String content, MemoryType type, MemoryScope scope, WorkspaceId workspaceId, SessionId sessionId,
			List<String> tags, String source, Float importance) {

		/** 便捷构造：importance 走类型默认值 */
		public SaveRequest(String content, MemoryType type, MemoryScope scope, WorkspaceId workspaceId,
				SessionId sessionId, List<String> tags, String source) {
			this(content, type, scope, workspaceId, sessionId, tags, source, null);
		}
	}

	/** 保存结果 */
	record SaveResult(String memoryId, Action action, float similarity) {
		public enum Action {

			/** 新建 */
			CREATE,

			/** 高相似命中并更新既有记忆（合并标签/来源） */
			UPDATE,

			/** 新建并取代既有记忆（旧记忆标记 SUPERSEDED 指向本记忆，演进历史保留） */
			SUPERSEDED,

			/** 高相似命中灰色区合并（预留语义） */
			MERGE

		}

		public static SaveResult created(String memoryId) {
			return new SaveResult(memoryId, Action.CREATE, 0.0f);
		}

		public static SaveResult updated(String memoryId, float similarity) {
			return new SaveResult(memoryId, Action.UPDATE, similarity);
		}

		public static SaveResult superseded(String newMemoryId, float similarity) {
			return new SaveResult(newMemoryId, Action.SUPERSEDED, similarity);
		}

		public static SaveResult merged(String memoryId, float similarity) {
			return new SaveResult(memoryId, Action.MERGE, similarity);
		}
	}

	/** 保留评分计算结果 */
	record RetentionResult(String memoryId, RetentionScore score, boolean archived) {
	}

}
