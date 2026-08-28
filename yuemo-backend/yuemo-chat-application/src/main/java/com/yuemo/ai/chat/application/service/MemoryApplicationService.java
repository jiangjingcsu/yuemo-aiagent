package com.yuemo.ai.chat.application.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import com.yuemo.ai.chat.domain.port.store.EventStore;
import org.springframework.stereotype.Service;

import com.yuemo.ai.chat.application.dto.SaveMemoryCommand;
import com.yuemo.ai.chat.application.query.SessionProjector;
import com.yuemo.ai.chat.domain.constants.CompactionConstants;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryId;
import com.yuemo.ai.chat.domain.model.memory.MemoryMetadata;
import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.domain.model.memory.MemoryRecallResult;
import com.yuemo.ai.chat.domain.model.memory.RetentionScore;
import com.yuemo.ai.chat.domain.model.memory.ScoredMemory;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.message.AssistantMessage;
import com.yuemo.ai.chat.domain.model.session.message.AssistantText;
import com.yuemo.ai.chat.domain.model.session.message.CompactionMessage;
import com.yuemo.ai.chat.domain.model.session.message.SessionMessage;
import com.yuemo.ai.chat.domain.model.session.message.UserMessage;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SessionHit;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveRequest;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveResult;
import com.yuemo.ai.chat.domain.port.memory.MemoryRecaller;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepository;

import lombok.extern.slf4j.Slf4j;

/**
 * 记忆应用服务 —— 统一的记忆管理入口。
 * <p>
 * 核心职责：
 * <ul>
 * <li>保存记忆（含查重合并逻辑）</li>
 * <li>召回记忆（自动召回 + Agent 主动查询）</li>
 * <li>CRUD 操作</li>
 * <li>生命周期管理（保留评分、归档、清理）</li>
 * </ul>
 * </p>
 * <p>
 * 查重策略（ADD-only，对齐 Mem0 Dream「标记取代而非删除」）：
 * <ul>
 * <li>similarity &gt; 0.92 → 新建记忆并取代已有记忆（旧记忆标记 SUPERSEDED 携带指针，演进历史保留）</li>
 * <li>0.85 &lt;= similarity &lt;= 0.92 → 灰色区新建（Agent 可能在描述不同上下文）</li>
 * <li>similarity &lt; 0.85 → 直接新建</li>
 * </ul>
 * </p>
 */
@Slf4j
@Service
public class MemoryApplicationService implements MemoryOperations {

	/**
	 * 重复判定阈值：> 此值更新已有记忆
	 */
	private static final float DEDUP_HIGH = 0.92f;

	/**
	 * 灰色区下限：>= 此值且 < DEDUP_HIGH 时新建但标记
	 */
	private static final float DEDUP_LOW = 0.85f;

	private final MemoryBindingService binder;

	private final EventStore eventStore;

	private final BusinessConfigPort configPort;

	public MemoryApplicationService(MemoryBindingService binder, EventStore eventStore, BusinessConfigPort configPort) {
		this.binder = binder;
		this.eventStore = eventStore;
		this.configPort = configPort;
	}

	/** 当前绑定的记忆仓储（经绑定服务读取；配置变更 rebind 后自动跟随新绑定，不缓存旧引用） */
	private MemoryRepository repository() {
		return binder.repository();
	}

	/** 当前绑定的召回器（经绑定服务读取） */
	private MemoryRecaller recaller() {
		return binder.recaller();
	}

	/**
	 * 保存记忆（含查重合并）
	 */
	@Override
	public SaveResult save(SaveRequest request) {
		// GLOBAL 记忆全局共享：剥离去调用方可能携带的 workspaceId/sessionId，避免用户偏好等全局记忆
		// 被隔离到单个工作区（查重查询与写入元数据均不携带，保证跨工作区可去重、可召回）
		WorkspaceId ws = request.scope() == MemoryScope.GLOBAL ? null : request.workspaceId();
		SessionId sid = request.scope() == MemoryScope.GLOBAL ? null : request.sessionId();
		// 值对象 → 内部 String 载体（SaveMemoryCommand/MemoryMetadata 面向 VectorStore 边界，保持
		// String）
		SaveMemoryCommand cmd = new SaveMemoryCommand(request.content(), request.type(), request.scope(),
				workspaceKey(ws), sessionKey(sid), request.tags(), request.source(), request.importance());
		cmd.validate();
		// 全局单条长度硬限（memory.max-content-length，领域层统一兜底）：提取/摘要等更严路径级上限优先，
		// 此处拦截手动创建/反思/巩固合并等无路径级限制的写入；SESSION 摘要类豁免走 compactionSummaryMaxChars
		validateContentLength(cmd.content(), cmd.scope());

		// 查重限定同命名空间（scope + workspaceId + sessionId）：跨工作区/跨作用域的相似记忆不算重复，
		// 防止 UPDATE 把别的项目的记忆内容改写、归属挪走（跨域污染）
		MemoryQuery dedupQuery = MemoryQuery.forDedup(cmd.content(), cmd.scope(), cmd.workspaceId(), cmd.sessionId(),
				1);
		float similarity = repository().maxSimilarity(dedupQuery);

		if (similarity > DEDUP_HIGH) {
			var existing = repository().search(dedupQuery);
			// 兜底：仅处理 ACTIVE 记忆，避免复活已删除/已归档记忆
			if (!existing.isEmpty() && existing.get(0).isRecallable()) {
				Memory target = existing.get(0);
				// ADD-only 取代（对齐 Mem0 Dream 语义）：新建承载新事实，旧记忆标记 SUPERSEDED 并携带指针，
				// 不覆盖旧内容 —— 演进历史（如「住东京」→「搬去大阪」）完整保留可追溯，误取代无信息损失
				MemoryMetadata freshMeta = MemoryMetadata.create(cmd.tagMap(), cmd.source(), cmd.workspaceId(),
						cmd.sessionId(), Map.of());
				float freshImportance = cmd.importance() != null ? clampImportance(cmd.importance())
						: cmd.type().defaultImportance();
				Memory fresh = Memory.create(cmd.content(), cmd.type(), cmd.scope(), freshMeta, freshImportance);
				repository().save(fresh);
				// 原子读-改-写标记旧记忆被取代：锁内双重校验 ACTIVE，防止并发删除/归档后复活
				repository().mutate(target.id(), latest -> {
					if (!latest.isRecallable()) {
						return null;
					}
					latest.markSuperseded(fresh.id().value());
					return latest;
				});
				log.debug("[MEMORY] 新事实取代记忆: {} <- {} (相似度 {})", target.id(), fresh.id(), similarity);
				return SaveResult.superseded(fresh.id().value(), similarity);
			}
		}
		else if (similarity >= DEDUP_LOW) {
			log.debug("[MEMORY] 灰色区新建记忆，相似度 {}: {}", similarity, cmd.content());
		}

		MemoryMetadata metadata = MemoryMetadata.create(cmd.tagMap(), cmd.source(), cmd.workspaceId(), cmd.sessionId(),
				Map.of());
		float importance = cmd.importance() != null ? clampImportance(cmd.importance())
				: cmd.type().defaultImportance();
		Memory memory = Memory.create(cmd.content(), cmd.type(), cmd.scope(), metadata, importance);
		repository().save(memory);
		log.info("[MEMORY] 新记忆已创建: type={}, scope={}, id={}", cmd.type(), cmd.scope(), memory.id());
		return SaveResult.created(memory.id().value());
	}

	/**
	 * 钳制重要性到 [0,1] 区间
	 */
	private float clampImportance(float importance) {
		return Math.min(1.0f, Math.max(0.0f, importance));
	}

	/**
	 * 单条记忆长度硬限校验（memory.max-content-length，配置缺失/非正数视为不启用）。
	 * <p>
	 * 拦截「大于更严路径级上限」的无限制写入（手动创建/反思/巩固合并）；LLM 生成路径（提取/摘要）上游已有 500/800 的更严上限，触发到此处即抛错，调用方
	 * fire-and-forget + catch 静默跳过，不产生破坏。
	 * </p>
	 */
	private void validateContentLength(String content, MemoryScope scope) {
		// 仅约束注入上下文的 GLOBAL/PROJECT 记忆；SESSION 摘要类进常驻注入，长度由 compactionSummaryMaxChars 治理
		if (scope == MemoryScope.SESSION) {
			return;
		}
		BusinessConfigSnapshot current = configPort.current();
		Integer maxChars = current != null && current.memory() != null ? current.memory().maxContentLength() : null;
		if (maxChars == null || maxChars <= 0 || content == null || content.isBlank()) {
			return;
		}
		if (content.length() > maxChars) {
			throw new BusinessException(AppError.MEMORY_CONTENT_TOO_LONG, maxChars);
		}
	}

	/**
	 * 值对象 → VectorStore 过滤键的字符串形式（UUID 字符串）；null 原样返回。
	 * <p>
	 * 端口签名收敛为值对象后，这里成为<b>唯一解包点</b>：下游 MemoryQuery / MemoryMetadata / Spring AI
	 * VectorStore 过滤表达式（{@code b.eq("workspaceId", ...)}）均保持 String，不向领域端口泄漏。
	 * </p>
	 */
	private static String workspaceKey(WorkspaceId workspaceId) {
		return workspaceId == null ? null : workspaceId.value().toString();
	}

	/** 值对象 → 字符串形式；null 原样返回（见 {@link #workspaceKey} 的解包约定） */
	private static String sessionKey(SessionId sessionId) {
		return sessionId == null ? null : sessionId.value();
	}

	/**
	 * Agent 主动查询（包含对话历史类）。
	 * <p>
	 * workspaceId 非空时限定召回范围为 GLOBAL + 当前工作区记忆（防跨项目泄漏）， 为空则退化全库（无工作区上下文的后备）。
	 * </p>
	 */
	@Override
	public MemoryRecallResult recallForAgent(String query, WorkspaceId workspaceId, int topK) {
		if (query == null || query.isBlank()) {
			return new MemoryRecallResult(List.of(), null);
		}
		MemoryQuery memoryQuery = MemoryQuery.forAgent(query, workspaceKey(workspaceId), topK);
		return recaller().recall(memoryQuery);
	}

	/**
	 * 会话历史检索（L2 情景记忆 / RecallMemory 工具 scope=session）—— 从 jsonl 事件流重建消息文本并按关键词检索
	 */
	@Override
	public List<SessionHit> searchSessionHistory(String query, SessionId sessionId, int topK) {
		if (query == null || query.isBlank() || sessionId == null) {
			return List.of();
		}
		try {
			List<EventEnvelope> envelopes = eventStore.loadAfter(sessionId, 0L);
			if (envelopes == null || envelopes.isEmpty()) {
				return List.of();
			}
			List<SessionMessage> messages = new SessionProjector().project(envelopes);
			List<String> keywords = historyKeywords(query);
			// 命中列表：关键词匹配对话中任一条消息（大小写不敏感、子串级过滤）
			List<SessionHit> hits = new ArrayList<>();
			for (SessionMessage message : messages) {
				SessionHit hit = toCorpusHit(sessionId, message);
				if (hit != null && matchesAny(hit.content(), keywords)) {
					hits.add(hit);
				}
			}
			// 按命中关键词数降序（更相关的对话排前），再截取 topK
			hits.sort(Comparator.comparingInt((SessionHit h) -> countMatches(h.content(), keywords)).reversed());
			return hits.size() > topK ? hits.subList(0, Math.max(topK, 0)) : hits;
		}
		catch (Exception e) {
			log.warn("[MEMORY] 会话历史检索降级为空: sessionId={}, error={}", sessionId, e.getMessage());
			return List.of();
		}
	}

	/**
	 * 将一条会话消息转为可检索的语料命中项（用户输入 / AI 正文 / 压缩摘要），无法承载文本的返回 null
	 */
	private SessionHit toCorpusHit(SessionId sessionId, SessionMessage message) {
		if (message instanceof UserMessage um && um.text() != null && !um.text().isBlank()) {
			return new SessionHit(sessionId, "用户", um.text());
		}
		if (message instanceof AssistantMessage am) {
			StringBuilder text = new StringBuilder();
			for (var content : am.content()) {
				if (content instanceof AssistantText at && at.text() != null) {
					text.append(at.text()).append('\n');
				}
			}
			if (text.length() > 0) {
				return new SessionHit(sessionId, "助手", text.toString().trim());
			}
		}
		if (message instanceof CompactionMessage cm && cm.summary() != null && !cm.summary().isBlank()) {
			return new SessionHit(sessionId, "摘要", cm.summary());
		}
		return null;
	}

	/**
	 * 提取历史检索关键词：query 中的标识符/专名词元（长度不小于 3 的字母数字 token）
	 */
	private List<String> historyKeywords(String query) {
		List<String> tokens = new ArrayList<>();
		var matcher = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.\\-]{2,}").matcher(query);
		while (matcher.find()) {
			tokens.add(matcher.group());
		}
		return tokens;
	}

	/**
	 * 判断内容是否包含任一关键词（子串级、大小写不敏感）
	 */
	private boolean matchesAny(String content, List<String> keywords) {
		if (content == null) {
			return false;
		}
		String lower = content.toLowerCase();
		for (String keyword : keywords) {
			if (lower.contains(keyword.toLowerCase())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 统计内容命中的关键词数量（去重）
	 */
	private int countMatches(String content, List<String> keywords) {
		if (content == null) {
			return 0;
		}
		String lower = content.toLowerCase();
		int count = 0;
		for (String keyword : keywords) {
			if (lower.contains(keyword.toLowerCase())) {
				count++;
			}
		}
		return count;
	}

	/**
	 * 按 ID 查询
	 */
	@Override
	public Optional<Memory> findById(String id) {
		return repository().findById(MemoryId.of(id));
	}

	/**
	 * 列表查询（按工作区 ID + 状态）
	 */
	@Override
	public List<Memory> list(WorkspaceId workspaceId, List<MemoryStatus> statuses) {
		MemoryQuery query = MemoryQuery.forList(workspaceKey(workspaceId), statuses);
		return repository().listAll(query);
	}

	/**
	 * 全量列表查询（支持类型、作用域和状态过滤）
	 */
	@Override
	public List<Memory> listAll(WorkspaceId workspaceId, List<MemoryType> types, List<MemoryScope> scopes,
			List<MemoryStatus> statuses) {
		MemoryQuery query = MemoryQuery.forListAll(workspaceKey(workspaceId), types, scopes, statuses);
		return repository().listAll(query);
	}

	/**
	 * 记忆索引数据（聚合 GLOBAL + 当前 WORKSPACE 的 ACTIVE 记忆，用于常驻轻量索引注入）。
	 * <p>
	 * forListAll 在 workspaceId 非空时已启用 GLOBAL 可见（includeGlobal）， 单次查询即可得到「GLOBAL + 当前工作区
	 * PROJECT」，无需手动两次查询拼装（避免重复）。
	 * </p>
	 */
	@Override
	public List<Memory> listActiveIndex(WorkspaceId workspaceId) {
		// GLOBAL + 当前工作区 PROJECT（scope 限定排除 SESSION 记忆）；无工作区上下文时仅注入 GLOBAL
		List<Memory> memories = repository().listAll(MemoryQuery.forListAll(workspaceKey(workspaceId), null,
				List.of(MemoryScope.GLOBAL, MemoryScope.PROJECT), List.of(MemoryStatus.ACTIVE)));
		return deterministicOrder(memories);
	}

	/**
	 * 记忆索引确定性排序（KV 缓存友好）：按 createdAt 升序（最旧的在前）+ id 兜底。
	 * <p>
	 * 记忆索引以全量形式注入 USER 通道稳定前缀（{@code MemoryIndexSectionProvider}），排序确定性保证 「记忆内容未变 →
	 * 索引字节不变」，使 user 前缀 KV/prompt 缓存可命中； 避免依赖 repository 返回顺序（插入序） 或随时间漂移的优先级导致同内容产出不同字节。
	 * </p>
	 * @param memories 待排序记忆列表
	 * @return 确定性排序后的不可变列表
	 */
	private static List<Memory> deterministicOrder(List<Memory> memories) {
		return memories.stream()
			.sorted(Comparator.comparing(Memory::createdAt, Comparator.nullsLast(Comparator.naturalOrder()))
				.thenComparing(m -> m.id().value()))
			.toList();
	}

	/**
	 * 关键词搜索（语义搜索 + 过滤）
	 */
	@Override
	public List<Memory> searchByKeyword(String keyword, WorkspaceId workspaceId, List<MemoryType> types,
			List<MemoryStatus> statuses, int topK, Double similarityThreshold) {
		if (keyword == null || keyword.isBlank()) {
			return List.of();
		}
		double threshold = similarityThreshold != null ? similarityThreshold : 0.6;
		MemoryQuery query = MemoryQuery.forKeywordSearch(keyword, workspaceKey(workspaceId), types, statuses,
				Math.min(topK, 20), threshold);
		log.info(
				"[MEMORY] searchByKeyword 构造查询: queryText={}, workspaceId={}, types={}, statuses={}, topK={}, threshold={}",
				keyword, workspaceId, types, statuses, query.topK(), query.similarityThreshold());
		List<Memory> results = repository().search(query);
		log.info("[MEMORY] searchByKeyword 返回: 命中条数={}", results.size());
		return results;
	}

	/**
	 * 语义搜索并返回评分结果（记忆 + 向量相似度 + 综合分），供接口层透传给前端展示「语义相似度」。
	 */
	@Override
	public List<ScoredMemory> searchByKeywordScored(String keyword, WorkspaceId workspaceId, List<MemoryType> types,
			List<MemoryStatus> statuses, int topK, Double similarityThreshold) {
		if (keyword == null || keyword.isBlank()) {
			return List.of();
		}
		double threshold = similarityThreshold != null ? similarityThreshold : 0.6;
		MemoryQuery query = MemoryQuery.forKeywordSearch(keyword, workspaceKey(workspaceId), types, statuses,
				Math.min(topK, 20), threshold);
		List<ScoredMemory> results = repository().searchScored(query);
		log.info("[MEMORY] searchByKeywordScored 返回: 命中条数={}", results.size());
		return results;
	}

	/**
	 * 更新记忆内容与重要性
	 */
	@Override
	public Optional<Memory> update(String id, String newContent, Float newImportance) {
		// 原子读-改-写：防止与并发删除/刷新交错导致旧状态覆盖；更新长度硬限在 mutate 内按记忆实际作用域判定
		return repository().mutate(MemoryId.of(id), latest -> {
			if (newContent != null && !newContent.isBlank()) {
				validateContentLength(newContent, latest.scope());
				latest.updateContent(newContent);
			}
			if (newImportance != null) {
				float delta = newImportance - latest.importance();
				latest.adjustImportance(delta);
			}
			return latest;
		}).map(memory -> {
			log.info("[MEMORY] 更新记忆: {}", id);
			return memory;
		});
	}

	/**
	 * 软删除
	 */
	@Override
	public void softDelete(String id) {
		repository().mutate(MemoryId.of(id), latest -> {
			latest.softDelete();
			return latest;
		}).ifPresent(memory -> log.info("[MEMORY] 软删除记忆: {}", id));
	}

	/**
	 * 归档（条数维持线收敛用）：ACTIVE -> ARCHIVED，退出召回与常驻注入，保留完整内容可恢复，不物理删除。
	 */
	@Override
	public void archive(String id) {
		repository().mutate(MemoryId.of(id), latest -> {
			latest.archive();
			return latest;
		}).ifPresent(memory -> log.info("[MEMORY] 归档记忆: {}", id));
	}

	/**
	 * 恢复
	 */
	@Override
	public void restore(String id) {
		repository().mutate(MemoryId.of(id), latest -> {
			latest.restore();
			return latest;
		}).ifPresent(memory -> log.info("[MEMORY] 恢复记忆: {}", id));
	}

	/**
	 * 彻底删除（物理删除）
	 */
	@Override
	public void purge(String id) {
		repository().delete(MemoryId.of(id));
		log.info("[MEMORY] 彻底删除记忆: {}", id);
	}

	/**
	 * 合并多条记忆为一条（蒸馏用）。源记忆标记 MERGED 并携带 mergedInto 指针，不物理删除（保留审计链）。
	 */
	@Override
	public Memory mergeMemories(String mergedContent, MemoryType type, MemoryScope scope, float importance,
			List<String> sourceIds, WorkspaceId workspaceId) {
		if (mergedContent == null || mergedContent.isBlank() || sourceIds == null || sourceIds.isEmpty()) {
			throw new IllegalArgumentException("合并内容与源记忆不能为空");
		}
		// 蒸馏合并产物同样受全局单条长度硬限约束（超限抛错，蒸馏协调器 catch 后跳过该批次）
		validateContentLength(mergedContent, scope);

		List<MemoryId> ids = sourceIds.stream().map(MemoryId::of).toList();
		// 源记忆中取最大的重要性作为兜底，避免传入 importance 不明显劣化合并结果
		float effectiveImportance = importance > 0 ? clampImportance(importance) : maxSourceImportance(ids);

		MemoryMetadata metadata = MemoryMetadata.create(Map.of("distilled", "true"), "DISTILL",
				workspaceKey(workspaceId), null, Map.of());
		Memory merged = Memory.create(mergedContent, type, scope, metadata, effectiveImportance);
		repository().save(merged);

		for (MemoryId id : ids) {
			// 原子读-改-写标记被合并产物吸收：双重校验 ACTIVE，防止并发修改后复活
			repository().mutate(id, latest -> {
				if (!latest.isRecallable()) {
					return null;
				}
				latest.markMerged(merged.id().value());
				return latest;
			});
		}
		log.info("[MEMORY] 蒸馏合并 {} 条为 1 条: type={}, mergedId={}", ids.size(), type, merged.id());
		return merged;
	}

	/**
	 * 标记记忆被取代（退出召回，携带指针保留审计链）
	 */
	@Override
	public void markSuperseded(String id, String supersededById) {
		repository().mutate(MemoryId.of(id), latest -> {
			if (!latest.isRecallable()) {
				return null;
			}
			latest.markSuperseded(supersededById);
			return latest;
		}).ifPresent(memory -> log.info("[MEMORY] 标记取代记忆: {} -> {}", id, supersededById));
	}

	/**
	 * 矛盾取代扫描检索（同命名空间相似 ACTIVE 记忆，含查询记忆自身，调用方按 id 过滤）
	 */
	@Override
	public List<Memory> searchInNamespace(String content, MemoryScope scope, WorkspaceId workspaceId,
			SessionId sessionId, int topK, double similarityThreshold) {
		MemoryQuery query = MemoryQuery.forSupersedeScan(content, scope, workspaceKey(workspaceId),
				sessionKey(sessionId), topK, similarityThreshold);
		return repository().search(query);
	}

	/**
	 * 取命中的源记忆中最大的重要性
	 */
	private float maxSourceImportance(List<MemoryId> ids) {
		float max = 0.0f;
		for (MemoryId id : ids) {
			Optional<Memory> src = repository().findById(id);
			if (src.isPresent()) {
				max = Math.max(max, src.get().importance());
			}
		}
		return max;
	}

	/**
	 * 按状态统计数量
	 */
	@Override
	public long countByStatus(String status) {
		return repository().countByStatus(status);
	}

	/**
	 * 存量压缩摘要记忆修复：扫描全库 ACTIVE 的 SESSION_SUMMARY 记忆，超过当前生效
	 * {@code memory.compaction-summary-max-chars} 的内容按共享截断语义就地截断（保留 compactionId 指针）。
	 * <p>
	 * 一次性维护入口（REST 手动触发）；配置缺失（maxChars 为 null/非正数）时跳过并返回 0。 通过 mutate
	 * 原子读改写，仓储内部负责随内容变更重新向量化。
	 * </p>
	 */
	@Override
	public int repairCompactionSummaries() {
		Integer maxChars = configPort.current().memory().compactionSummaryMaxChars();
		if (maxChars == null || maxChars <= 0) {
			log.info("[MEMORY] 未配置压缩摘要长度上限（compaction-summary-max-chars），跳过存量修复");
			return 0;
		}
		List<Memory> candidates = repository().listAll(
				MemoryQuery.forListAll(null, List.of(MemoryType.SESSION_SUMMARY), null, List.of(MemoryStatus.ACTIVE)));
		int repaired = 0;
		for (Memory memory : candidates) {
			String fixed = truncateStoredSummary(memory.content(), maxChars);
			if (fixed == null || fixed.equals(memory.content())) {
				continue;
			}
			repository().mutate(MemoryId.of(memory.id().value()), latest -> {
				latest.updateContent(fixed);
				return latest;
			});
			repaired++;
		}
		if (repaired > 0) {
			log.info("[MEMORY] 存量压缩摘要截断修复完成: 修复 {} 条（上限 {} 字符）", repaired, maxChars);
		}
		return repaired;
	}

	/**
	 * 存量压缩摘要记忆内容截断：对齐入库语义（MemoryCompactionHookImpl）—— 剥离「[压缩摘要] 」前缀后对摘要正文截断 （前缀不计入上限），尾部
	 * compactionId 指针行不受影响；无需修复返回 null。
	 */
	private static String truncateStoredSummary(String content, int maxChars) {
		if (content == null || content.isBlank() || content.length() <= maxChars) {
			return null;
		}
		int pointerAt = content.indexOf(CompactionConstants.COMPACTION_ID_POINTER_OPEN);
		String body = pointerAt >= 0 ? content.substring(0, pointerAt) : content;
		String pointer = pointerAt >= 0 ? content.substring(pointerAt) : "";
		String prefix = body.startsWith(CompactionConstants.COMPACTION_SUMMARY_PREFIX)
				? CompactionConstants.COMPACTION_SUMMARY_PREFIX : "";
		String summary = body.substring(prefix.length());
		if (summary.length() <= maxChars) {
			// 超长部分来自前缀/指针行本身（不占正文额度），正文未超限：无需截断
			return null;
		}
		return prefix + summary.substring(0, maxChars) + CompactionConstants.SUMMARY_TRUNCATE_SUFFIX + pointer;
	}

	/**
	 * 重新计算所有记忆的保留评分并自动归档
	 */
	@Override
	public int recalculateAndArchive(float archiveScoreBelow, int archiveAfterDays, float minImportance) {
		List<Memory> allMemories = repository().listAll();
		int archived = 0;
		Instant now = Instant.now();

		for (Memory memory : allMemories) {
			if (memory.status() != MemoryStatus.ACTIVE) {
				continue;
			}
			// 用户画像（importance >= minImportance）豁免，不自动归档
			if (memory.importance() >= minImportance) {
				continue;
			}
			// 必须超过指定天数未被访问
			long daysSinceLastAccess = ChronoUnit.DAYS.between(memory.lastAccessedAt(), now);
			if (daysSinceLastAccess < archiveAfterDays) {
				continue;
			}
			RetentionScore score = memory.computeRetentionScore();
			if (score.isBelowThreshold(archiveScoreBelow)) {
				memory.archive();
				repository().save(memory);
				archived++;
				log.debug("[MEMORY] 自动归档: id={}, score={}, importance={}", memory.id(), score.score(),
						memory.importance());
			}
		}

		if (archived > 0) {
			log.info("[MEMORY] 保留评分计算完成，归档 {} 条记忆", archived);
		}
		return archived;
	}

	/**
	 * 清理已物理删除超过指定天数的记忆
	 */
	@Override
	public int purgeExpiredDeleted(int daysSinceDeleted) {
		List<Memory> allMemories = repository().listAll();
		int purged = 0;
		Instant now = Instant.now();

		for (Memory memory : allMemories) {
			if (memory.status() != MemoryStatus.DELETED) {
				continue;
			}
			long daysSinceUpdate = ChronoUnit.DAYS.between(memory.updatedAt(), now);
			if (daysSinceUpdate >= daysSinceDeleted) {
				repository().delete(memory.id());
				purged++;
				log.debug("[MEMORY] 物理清理已删除记忆: id={}, 已删除 {} 天", memory.id(), daysSinceUpdate);
			}
		}

		if (purged > 0) {
			log.info("[MEMORY] 物理清理完成，清理 {} 条过期删除记忆", purged);
		}
		return purged;
	}

	/**
	 * 会话记忆级联清理（物理删除）—— 删除 session 时清理其全部 SESSION 作用域记忆，不限状态。
	 * <p>
	 * 孤儿会话记忆的 sessionId 过滤永远不命中，物理删而非软删（软删仍占向量库空间且延迟清理）。 GLOBAL/PROJECT 作用域的蒸馏产物不受影响。
	 * </p>
	 */
	@Override
	public int purgeSessionMemories(SessionId sessionId) {
		List<Memory> orphans = repository().listAll(MemoryQuery.forSessionCleanup(sessionKey(sessionId)));
		for (Memory memory : orphans) {
			repository().delete(memory.id());
		}
		if (!orphans.isEmpty()) {
			log.info("[MEMORY] 会话记忆级联清理: sessionId={}, 清理 {} 条", sessionId.value(), orphans.size());
		}
		return orphans.size();
	}

	/**
	 * 统计所有状态的记忆数量
	 */
	@Override
	public Map<String, Long> countByAllStatuses() {
		return repository().countByAllStatuses();
	}

}
