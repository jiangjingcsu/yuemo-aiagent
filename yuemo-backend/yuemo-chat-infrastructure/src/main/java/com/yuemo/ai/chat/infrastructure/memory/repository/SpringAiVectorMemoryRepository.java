package com.yuemo.ai.chat.infrastructure.memory.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.Filter.Expression;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder.Op;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryId;
import com.yuemo.ai.chat.domain.model.memory.MemoryMetadata;
import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.domain.model.memory.ScoredMemory;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepository;
import com.yuemo.ai.chat.infrastructure.memory.store.AtomicVectorStoreWriter;
import com.yuemo.ai.chat.infrastructure.memory.store.MemoryStore;
import com.yuemo.ai.chat.infrastructure.memory.store.MemoryStoreRegistry;

import lombok.extern.slf4j.Slf4j;

/**
 * MemoryRepository 实现 — 基于 Spring AI SimpleVectorStore。
 * <p>
 * Memory ↔ Document 双向转换：
 * <ul>
 * <li>Document.id = MemoryId.value</li>
 * <li>Document.text = Memory.content（embedding 源文本）</li>
 * <li>Document.metadata = 所有其他字段（id/type/scope/status/importance/时间戳等）</li>
 * </ul>
 * </p>
 * <p>
 * 更新策略：SimpleVectorStore 无原地更新，采用 delete + add 实现。
 * </p>
 * <p>
 * <b>并发控制</b>：存在多个并发写者（并行工具执行线程、访问计数批量刷新、定时归档）， 而 SimpleVectorStore 的 delete+add
 * 非原子且无事务。所有写操作通过 {@link #writeLock} 串行化，「读-改-写」场景统一走 {@link #mutate}
 * 保证原子性，防止并发写用旧状态覆盖新状态 （典型症状：刚软删除的记忆被旧 ACTIVE 快照「复活」）。 （ponytail: 全局锁天花板 —— 记忆写频为对话级低频且锁内
 * embedding 调用约百毫秒，当前规模无压力； 若未来记忆量/写频大幅增长，可细化 per-id 锁或引入写合并）
 * </p>
 * <p>
 * <b>装配</b>：本类<b>不注册为 Spring Bean</b>（无 {@code @Component}），由
 * {@code MemoryRepositoryFactoryImpl} 按存储范式创建并持有；application 层的
 * {@code MemoryBindingService} 在解析配置后经工厂获取并显式绑定 —— 不使用 Spring 自动注册。
 * </p>
 */
@Slf4j
public class SpringAiVectorMemoryRepository implements MemoryRepository {

	private final MemoryStoreRegistry storeRegistry;

	private final AtomicVectorStoreWriter atomicWriter;

	/** 写锁：串行化所有写操作（save/delete/mutate），防止 delete+add 交错覆盖 */
	private final ReentrantLock writeLock = new ReentrantLock();

	public SpringAiVectorMemoryRepository(MemoryStoreRegistry storeRegistry, AtomicVectorStoreWriter atomicWriter) {
		this.storeRegistry = storeRegistry;
		this.atomicWriter = atomicWriter;
	}

	/** 当前生效的向量存储（每次读取，embedding 模型/存储引擎热切换后自动指向重建的新 store） */
	private MemoryStore store() {
		MemoryStore store = storeRegistry.currentStore();
		if (store == null) {
			throw new IllegalStateException("未配置 embedding 模型（defaultModel/providers 缺失），记忆向量功能不可用");
		}
		return store;
	}

	@Override
	public Memory save(Memory memory) {
		writeLock.lock();
		try {
			doSave(memory);
		}
		finally {
			writeLock.unlock();
		}
		return memory;
	}

	@Override
	public Optional<Memory> mutate(MemoryId id, UnaryOperator<Memory> mutator) {
		writeLock.lock();
		try {
			Optional<Memory> current = findById(id);
			if (current.isEmpty()) {
				return Optional.empty();
			}
			Memory result = mutator.apply(current.get());
			if (result == null) {
				return Optional.empty();
			}
			doSave(result);
			return Optional.of(result);
		}
		finally {
			writeLock.unlock();
		}
	}

	/** 实际写入（调用方须持有 writeLock）—— SimpleVectorStore 无原地更新，先删后加 */
	private void doSave(Memory memory) {
		Document doc = toDocument(memory);
		store().delete(List.of(memory.id().value()));
		store().add(List.of(doc));
		atomicWriter.requestFlush();
	}

	/**
	 * 按 ID 主键直取 —— O(1) map 查找，不走 similaritySearch。
	 * <p>
	 * 历史教训：此前用 similaritySearch(query="*") + filter(id) 实现，必须调 embedding 且受
	 * similarityThreshold 约束 —— 阈值 0.0 会误滤负相似度（embed("*") 与内容不相关时）， 阈值 -1.0 又违反 builder 的
	 * [0,1] 校验直接抛异常，两者都会让 findById 静默返回 empty，进而使软删除等读-改-写操作变成 no-op（2026-08-22
	 * 删除失效事故根因之一）。
	 * </p>
	 * <p>
	 * 不做 degradeRead 降级：主键查找不依赖 embedding，失败即真实故障，应上抛暴露而非 静默吞掉（静默 empty 正是此前难以定位的帮凶）。
	 * </p>
	 */
	@Override
	public Optional<Memory> findById(MemoryId id) {
		return store().getDocument(id.value()).map(this::toMemory);
	}

	/**
	 * 关键词提取正则 —— 技术标识符/专名 token（含大写字母、点号/短横分隔、数字版本号等）。
	 * <p>
	 * 示例命中：{@code Jackson}、{@code spring-ai}、{@code 3.x}、{@code SpringAiVectorMemoryRepository}。
	 * </p>
	 */
	private static final Pattern IDENTIFIER_TOKEN = Pattern.compile("[A-Za-z_][A-Za-z0-9_.\\-]*");

	/** 引号包裹的完整短语（优先作为整体关键词，避免被 token 切割） */
	private static final Pattern QUOTED_PHRASE = Pattern.compile("\"([^\"]+)\"");

	/**
	 * 向量宽召回阈值 —— 硬过滤放宽为 0，相关性把关交给融合精排的软截断 （对齐工业级 RAG「宽召回 + 精排」两阶段，避免中文短词/低维 embedding
	 * 下召回为空）。
	 */
	private static final double RECALL_SIMILARITY_THRESHOLD = 0.0;

	/** 候选集放大倍数（向量召回 topK = 业务 topK × 该倍数，保证关键词精排候选充足） */
	private static final int RECALL_TOPK_MULTIPLIER = 3;

	/** 候选集最小条数 */
	private static final int RECALL_MIN_TOPK = 10;

	/** 每个关键词命中加成分（叠加到向量分上构成综合分，钳制上限 1.0） */
	private static final double KEYWORD_BOOST = 0.1;

	@Override
	public List<Memory> search(MemoryQuery query) {
		return degradeRead("search", () -> rankScored(query).stream().map(ScoredMemory::memory).toList(), List.of());
	}

	@Override
	public List<ScoredMemory> searchScored(MemoryQuery query) {
		return degradeRead("searchScored", () -> rankScored(query), List.of());
	}

	/**
	 * 向量宽召回 + 融合精排评分 —— 返回带评分的检索结果。
	 * <p>
	 * 宽召回阶段放宽硬阈值只保证候选充足，相关性把关交给这里的融合精排 （向量相似度 + 关键词命中加分），以
	 * {@link MemoryQuery#similarityThreshold()} 作为软截断线。 评分随结果一并返回，供接口层透传给前端展示「语义相似度」。
	 * </p>
	 */
	private List<ScoredMemory> rankScored(MemoryQuery query) {
		SearchRequest request = buildSearchRequest(query);
		log.info("[MEMORY] 向量宽召回: queryText={}, 候选topK={}, filter={}", request.getQuery(), request.getTopK(),
				request.getFilterExpression());
		List<Document> docs = store().similaritySearch(request);
		log.info("[MEMORY] 向量宽召回 {} 条候选", docs.size());
		return rankAndFilter(docs, query);
	}

	/**
	 * 查重相似度 —— 仅对查询命名空间（scope/workspaceId/sessionId 过滤，经 {@link MemoryQuery#forDedup}
	 * 构造）内的 ACTIVE 记忆检索 top-1：避免命中已删除/归档记忆（复活风险），也避免跨命名空间的相似记忆 互相判定为重复（跨项目污染）。
	 * <p>
	 * SimpleVectorStore 按相似度降序返回，首条即最大值，候选 topK 放大不影响 top-1 结果。 embedding 不可用等异常经
	 * {@link #degradeRead} 降级返回 0（按新建处理，不阻断保存流程）。
	 * </p>
	 */
	@Override
	public float maxSimilarity(MemoryQuery query) {
		return degradeRead("maxSimilarity", () -> {
			List<Document> docs = store().similaritySearch(buildSearchRequest(query));
			if (docs.isEmpty()) {
				return 0.0f;
			}
			Double score = docs.get(0).getScore();
			return score != null ? score.floatValue() : 0.0f;
		}, 0.0f);
	}

	/**
	 * 融合精排 —— 向量分 + 关键词加分构成综合分，降序稳定排序后按阈值软截断。
	 * <p>
	 * 对齐工业级 RAG「宽召回 + 精排」两阶段：向量召回阶段放宽硬阈值（{@link #RECALL_SIMILARITY_THRESHOLD}），
	 * 只负责候选充足；这里用「向量相似度 + 关键词命中加分」综合评分决定最终返回，并以 {@link MemoryQuery#similarityThreshold()}
	 * 作为软截断线，避免放宽召回后混入低相关记忆。
	 * </p>
	 */
	private List<ScoredMemory> rankAndFilter(List<Document> docs, MemoryQuery query) {
		List<String> keywords = extractKeywords(query.query());
		List<ScoredMemory> scored = new ArrayList<>();
		for (var doc : docs) {
			double vectorScore = doc.getScore() != null ? doc.getScore() : 0.0;
			int hits = keywords.isEmpty() ? 0 : countKeywordHits(doc.getText(), keywords);
			double combined = Math.min(1.0, vectorScore + hits * KEYWORD_BOOST);
			scored.add(new ScoredMemory(toMemory(doc), vectorScore, hits, combined));
		}
		// 综合分降序（稳定排序：同分保持向量召回顺序）
		scored.sort(Comparator.comparingDouble(ScoredMemory::combinedScore).reversed());
		double threshold = query.similarityThreshold();
		List<ScoredMemory> kept = scored.stream().filter(sm -> sm.combinedScore() >= threshold).toList();
		// 日志：每条召回结果对应的值（向量分 / 关键词命中数 / 综合分）
		log.info("[MEMORY] 融合精排: 软阈值={}, 候选={}, 通过={}, 明细={}", threshold, scored.size(), kept.size(),
				scored.stream()
					.map(sm -> sm.memory().id().value() + "[向量=" + fmtScore(sm.vectorSimilarity()) + ", 命中="
							+ sm.keywordHits() + ", 综合=" + fmtScore(sm.combinedScore()) + "]")
					.toList());
		return kept.stream().limit(Math.max(query.topK(), 1)).toList();
	}

	/** 评分格式化（日志用，保留 4 位小数） */
	private String fmtScore(double score) {
		return String.format("%.4f", score);
	}

	/** 从查询文本提取关键词：引号短语 + 技术标识符 token（含大写/点号/短横/数字者）+ 整句兜底，去重去空 */
	private List<String> extractKeywords(String rawQuery) {
		if (rawQuery == null || rawQuery.isBlank()) {
			return List.of();
		}
		List<String> keywords = new ArrayList<>();
		Matcher quoted = QUOTED_PHRASE.matcher(rawQuery);
		while (quoted.find()) {
			String phrase = quoted.group(1).trim();
			if (!phrase.isBlank()) {
				keywords.add(phrase);
			}
		}
		Matcher token = IDENTIFIER_TOKEN.matcher(rawQuery);
		while (token.find()) {
			String t = token.group();
			if (looksLikeIdentifier(t)) {
				keywords.add(t);
			}
		}
		// 整句兜底：中文短词/通用词（如「名字」）不满足标识符规则，但可能精确出现在记忆内容中，
		// 直接以整句为关键词做子串匹配，保证这类查询也能拿到关键词加分（ponytail: 短查询场景的廉价近似）。
		keywords.add(rawQuery.trim());
		return keywords.stream().map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
	}

	/**
	 * 判定 token 是否像「专名/标识符」从而参与加权：含大写字母（类名/人名）、 含点号或短横（路径/多段标识）、含数字（版本号）；纯小写英文/中文不做关键词，
	 * 避免停用词与通用词造成噪音。
	 */
	private boolean looksLikeIdentifier(String token) {
		if (token.length() < 2) {
			return false;
		}
		if (containsUpper(token)) {
			return true;
		}
		if (token.contains(".") || token.contains("-")) {
			return true;
		}
		return token.chars().anyMatch(Character::isDigit);
	}

	private boolean containsUpper(String s) {
		for (int i = 0; i < s.length(); i++) {
			if (Character.isUpperCase(s.charAt(i))) {
				return true;
			}
		}
		return false;
	}

	/** 统计命中关键词数（大小写不敏感的子串匹配，与 embedding 无关） */
	private int countKeywordHits(String content, List<String> keywords) {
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

	@Override
	public List<Memory> listAll(MemoryQuery query) {
		return degradeRead("listAll", () -> {
			SearchRequest request = buildListRequest(query);
			List<Document> docs = store().similaritySearch(request);
			List<Memory> result = new ArrayList<>();
			for (var doc : docs) {
				result.add(toMemory(doc));
			}
			return result;
		}, List.of());
	}

	@Override
	public List<Memory> listAll() {
		return degradeRead("listAll", () -> {
			// 无状态过滤，返回所有记忆
			var request = SearchRequest.builder().query("*").topK(10000).similarityThreshold(0.0).build();
			List<Document> docs = store().similaritySearch(request);
			List<Memory> result = new ArrayList<>();
			for (var doc : docs) {
				result.add(toMemory(doc));
			}
			return result;
		}, List.of());
	}

	@Override
	public void delete(MemoryId id) {
		writeLock.lock();
		try {
			store().delete(List.of(id.value()));
			atomicWriter.requestFlush();
		}
		finally {
			writeLock.unlock();
		}
	}

	@Override
	public long countByStatus(String status) {
		return degradeRead("countByStatus", () -> {
			var b = new FilterExpressionBuilder();
			Expression expression = b.eq("status", status).build();
			var docs = store().similaritySearch(SearchRequest.builder()
				.query("*")
				.filterExpression(expression)
				.topK(10000)
				.similarityThreshold(0.0)
				.build());
			return (long) docs.size();
		}, 0L);
	}

	@Override
	public Map<String, Long> countByAllStatuses() {
		return degradeRead("countByAllStatuses", () -> {
			List<Document> all = store()
				.similaritySearch(SearchRequest.builder().query("*").topK(10000).similarityThreshold(0.0).build());
			Map<String, Long> result = new HashMap<>();
			for (var doc : all) {
				String status = (String) doc.getMetadata().getOrDefault("status", "UNKNOWN");
				result.merge(status, 1L, Long::sum);
			}
			return result;
		}, Map.of());
	}

	/**
	 * 读取降级保护 —— embedding 模型不可用（如 Ollama 未安装 nomic-embed-text）时，
	 * 向量库查询抛异常，这里降级为「无记忆模式」返回空结果，避免拖垮对外入口（对齐设计文档 §10）。
	 */
	private <T> T degradeRead(String op, Supplier<T> supplier, T fallback) {
		try {
			return supplier.get();
		}
		catch (Exception e) {
			log.warn("[MEMORY] 记忆读取降级为无记忆模式: op={}, error={}", op, e.getMessage());
			return fallback;
		}
	}

	private SearchRequest buildSearchRequest(MemoryQuery query) {
		var builder = SearchRequest.builder();

		if (query.query() != null && !query.query().isBlank()) {
			builder.query(query.query());
		}
		else {
			builder.query("*");
		}

		// 宽召回：候选 topK 放大 + 相似度硬阈值放宽，相关性把关交给 rankAndFilter 的融合精排软截断
		builder.topK(Math.max(Math.max(query.topK(), 1) * RECALL_TOPK_MULTIPLIER, RECALL_MIN_TOPK));
		builder.similarityThreshold(RECALL_SIMILARITY_THRESHOLD);

		var b = new FilterExpressionBuilder();
		List<Op> conditions = new ArrayList<>();

		if (query.statuses() != null && !query.statuses().isEmpty()) {
			List<String> statusNames = query.statuses().stream().map(Enum::name).toList();
			if (statusNames.size() == 1) {
				conditions.add(b.eq("status", statusNames.get(0)));
			}
			else {
				Op statusExpr = b.eq("status", statusNames.get(0));
				for (int i = 1; i < statusNames.size(); i++) {
					statusExpr = b.or(statusExpr, b.eq("status", statusNames.get(i)));
				}
				conditions.add(statusExpr);
			}
		}
		else {
			conditions.add(b.eq("status", "ACTIVE"));
		}

		if (query.types() != null && !query.types().isEmpty()) {
			List<String> typeNames = query.types().stream().map(Enum::name).toList();
			if (typeNames.size() == 1) {
				conditions.add(b.eq("type", typeNames.get(0)));
			}
			else {
				Op typeExpr = b.eq("type", typeNames.get(0));
				for (int i = 1; i < typeNames.size(); i++) {
					typeExpr = b.or(typeExpr, b.eq("type", typeNames.get(i)));
				}
				conditions.add(typeExpr);
			}
		}

		if (query.scopes() != null && !query.scopes().isEmpty()) {
			List<String> scopeNames = query.scopes().stream().map(Enum::name).toList();
			if (scopeNames.size() == 1) {
				conditions.add(b.eq("scope", scopeNames.get(0)));
			}
			else {
				Op scopeExpr = b.eq("scope", scopeNames.get(0));
				for (int i = 1; i < scopeNames.size(); i++) {
					scopeExpr = b.or(scopeExpr, b.eq("scope", scopeNames.get(i)));
				}
				conditions.add(scopeExpr);
			}
		}

		if (query.workspaceId() != null) {
			if (query.includeGlobal()) {
				// 当前工作区上下文：GLOBAL 记忆（无 workspaceId）与当前工作区记忆均可见，
				// 防止用户偏好/跨项目通用记忆被工作区等值过滤屏蔽
				conditions.add(b.or(b.isNull("workspaceId"), b.eq("workspaceId", query.workspaceId())));
			}
			else {
				conditions.add(b.eq("workspaceId", query.workspaceId()));
			}
		}

		if (query.sessionId() != null) {
			conditions.add(b.eq("sessionId", query.sessionId()));
		}

		if (query.excludeSessionTypes()) {
			conditions.add(b.ne("type", MemoryType.SESSION_SUMMARY.name()));
			conditions.add(b.ne("type", MemoryType.SESSION_INSIGHT.name()));
		}

		if (!conditions.isEmpty()) {
			Op combined = conditions.get(0);
			for (int i = 1; i < conditions.size(); i++) {
				combined = b.and(combined, conditions.get(i));
			}
			builder.filterExpression(combined.build());
		}

		return builder.build();
	}

	/** 构建列表查询请求（不过滤 ACTIVE 状态，支持 scope 过滤） */
	private SearchRequest buildListRequest(MemoryQuery query) {
		var builder = SearchRequest.builder();
		builder.query("*");
		builder.topK(Math.max(query.topK(), 10000));
		builder.similarityThreshold(query.similarityThreshold());

		var b = new FilterExpressionBuilder();
		List<Op> conditions = new ArrayList<>();

		if (query.statuses() != null && !query.statuses().isEmpty()) {
			List<String> statusNames = query.statuses().stream().map(Enum::name).toList();
			if (statusNames.size() == 1) {
				conditions.add(b.eq("status", statusNames.get(0)));
			}
			else {
				Op statusExpr = b.eq("status", statusNames.get(0));
				for (int i = 1; i < statusNames.size(); i++) {
					statusExpr = b.or(statusExpr, b.eq("status", statusNames.get(i)));
				}
				conditions.add(statusExpr);
			}
		}

		if (query.types() != null && !query.types().isEmpty()) {
			List<String> typeNames = query.types().stream().map(Enum::name).toList();
			if (typeNames.size() == 1) {
				conditions.add(b.eq("type", typeNames.get(0)));
			}
			else {
				Op typeExpr = b.eq("type", typeNames.get(0));
				for (int i = 1; i < typeNames.size(); i++) {
					typeExpr = b.or(typeExpr, b.eq("type", typeNames.get(i)));
				}
				conditions.add(typeExpr);
			}
		}

		if (query.scopes() != null && !query.scopes().isEmpty()) {
			List<String> scopeNames = query.scopes().stream().map(Enum::name).toList();
			if (scopeNames.size() == 1) {
				conditions.add(b.eq("scope", scopeNames.get(0)));
			}
			else {
				Op scopeExpr = b.eq("scope", scopeNames.get(0));
				for (int i = 1; i < scopeNames.size(); i++) {
					scopeExpr = b.or(scopeExpr, b.eq("scope", scopeNames.get(i)));
				}
				conditions.add(scopeExpr);
			}
		}

		if (query.workspaceId() != null) {
			if (query.includeGlobal()) {
				// 当前工作区上下文列表：GLOBAL 记忆（无 workspaceId）与当前工作区记忆均可见
				conditions.add(b.or(b.isNull("workspaceId"), b.eq("workspaceId", query.workspaceId())));
			}
			else {
				conditions.add(b.eq("workspaceId", query.workspaceId()));
			}
		}

		if (query.sessionId() != null) {
			conditions.add(b.eq("sessionId", query.sessionId()));
		}

		if (!conditions.isEmpty()) {
			Op combined = conditions.get(0);
			for (int i = 1; i < conditions.size(); i++) {
				combined = b.and(combined, conditions.get(i));
			}
			builder.filterExpression(combined.build());
		}

		return builder.build();
	}

	private Document toDocument(Memory memory) {
		Map<String, Object> metadata = new HashMap<>();
		metadata.put("id", memory.id().value());
		metadata.put("type", memory.type().name());
		metadata.put("scope", memory.scope().name());
		metadata.put("status", memory.status().name());
		metadata.put("importance", memory.importance());
		metadata.put("createdAt", memory.createdAt().toString());
		metadata.put("updatedAt", memory.updatedAt().toString());
		metadata.put("lastAccessedAt", memory.lastAccessedAt().toString());
		metadata.put("accessCount", memory.accessCount());
		// 取代/合并指针（仅非空时写入；旧文档无此键重建为 null，天然向后兼容）
		if (memory.supersededBy() != null) {
			metadata.put("supersededBy", memory.supersededBy());
		}

		Map<String, Object> metaMeta = memory.metadata().toDocumentMetadata();
		metadata.putAll(metaMeta);

		return Document.builder().id(memory.id().value()).text(memory.content()).metadata(metadata).build();
	}

	private Memory toMemory(Document doc) {
		var meta = doc.getMetadata();
		MemoryType type = MemoryType.valueOf((String) meta.get("type"));
		MemoryScope scope = MemoryScope.valueOf((String) meta.get("scope"));
		MemoryStatus status = MemoryStatus.valueOf((String) meta.get("status"));
		float importance = ((Number) meta.getOrDefault("importance", 0.5)).floatValue();
		Instant createdAt = Instant.parse((String) meta.get("createdAt"));
		Instant updatedAt = Instant.parse((String) meta.get("updatedAt"));
		Instant lastAccessedAt = Instant.parse((String) meta.get("lastAccessedAt"));
		int accessCount = ((Number) meta.getOrDefault("accessCount", 0)).intValue();
		String supersededBy = (String) meta.get("supersededBy");

		MemoryMetadata memoryMeta = MemoryMetadata.fromDocumentMetadata(meta);

		return Memory.rebuild(MemoryId.of(doc.getId()), doc.getText(), type, scope, memoryMeta, createdAt, updatedAt,
				lastAccessedAt, accessCount, status, importance, supersededBy);
	}

}
