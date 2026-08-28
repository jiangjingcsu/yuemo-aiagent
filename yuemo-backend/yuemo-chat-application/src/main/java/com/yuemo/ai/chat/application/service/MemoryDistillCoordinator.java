package com.yuemo.ai.chat.application.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.yuemo.ai.chat.application.util.LlmJsonExtractor;
import com.yuemo.ai.chat.domain.enums.BuiltinAgentId;
import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.executor.HiddenAgentExecutor;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ExtraLogPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.memory.MemoryStateStore;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 记忆蒸馏协调器 —— 定期触发记忆巩固（矛盾取代扫描 + 碎片蒸馏合并）。
 * <p>
 * 蒸馏触发条件（满足任一）：
 * <ul>
 * <li>ACTIVE 状态记忆总数 &gt; 条数维持线（yml {@code memory.max-active-memories}，默认 50）</li>
 * <li>从未蒸馏且新增记忆 &ge; 20 条（首次蒸馏）</li>
 * <li>距上次蒸馏 &gt; 7 天 且 新增记忆 &gt; 20 条</li>
 * </ul>
 * <p>
 * 巩固两阶段（对齐 Mem0 Dream「标记取代而非删除」语义，所有动作不物理删除，保留审计链）：
 * <ul>
 * <li><b>Phase 1 矛盾取代扫描</b>：对上次蒸馏后新增的 ACTIVE 记忆（首批全量）逐条做同命名空间相似对检索， 相似对交由
 * memory-supersede-judge hidden agent 判定 —— SUPERSEDE 则旧记忆标记被取代（携带指针指向新记忆）， COEXIST 留给
 * Phase 2 碎片合并。补上写入时相似度不够高的矛盾记忆（如「住东京」vs「搬去大阪」）永久共存的缺口。</li>
 * <li><b>Phase 2 碎片蒸馏合并</b>：按 <b>类型 + 作用域 + 工作区</b> 三元组分组（跨作用域/跨工作区混合蒸馏会产生
 * 归属随机的污染记忆），同组数量达到 {@link #MERGE_MIN} 的碎片批量调用 memory-distiller hidden agent 蒸馏为一条
 * 精炼记忆；源碎片标记 MERGED（指向合并产物），蒸馏判定过时的碎片标记 SUPERSEDED（有合并产物时指向产物， 无则空指针）。</li>
 * </ul>
 * <p>
 * 蒸馏时间基线（lastDistillAt / lastDistillCount）持久化在 {@link MemoryStateStore}，桌面端重启不丢
 * （内存态会在重启时清零，导致「距上次蒸馏 &gt; 7 天」永远凑不齐）；<b>仅真正完成蒸馏才推进基线</b>， 蒸馏失败次日重试，不虚耗 7 天间隔。Phase 1 复用
 * lastDistillAt 作为扫描起点（失败不推进基线、幂等重扫无害 —— 已标记 SUPERSEDED 的记忆会因仅扫 ACTIVE 而自然退出候选）。
 * </p>
 * <p>
 * ponytail: 蒸馏仅处理 GLOBAL/PROJECT 作用域（SESSION 级属工作记忆，不入蒸馏）。LLM 输出无法解析时跳过该批次
 * 且不做任何破坏性动作。触发判定仍优先于实际执行，成本受批次上限 {@link #BATCH} 与扫描上限 {@link #SUPERSEDE_SCAN_MAX} 约束。
 * </p>
 */
@Slf4j
@Service
public class MemoryDistillCoordinator {

	/** 蒸馏阈值兜底：ACTIVE 数量默认维持线（yml memory.max-active-memories 配置优先，缺失时回退本值） */
	private static final int DEFAULT_MAX_ACTIVE_MEMORIES = 50;

	/** 最小蒸馏间隔（天） */
	private static final int MIN_DISTILL_INTERVAL_DAYS = 7;

	/** 新增触发条数：超过此数量触发蒸馏 */
	private static final int NEW_MEMORY_TRIGGER = 20;

	/** 同类型碎片达到此数量才触发合并 */
	private static final int MERGE_MIN = 3;

	/** 单批次送入蒸馏 LLM 的碎片上限 */
	private static final int BATCH = 8;

	/** 单轮矛盾取代扫描的记忆上限（控制 LLM 判定调用次数，次日继续扫余量） */
	private static final int SUPERSEDE_SCAN_MAX = 16;

	/** 相似对检索候选数（+1 是因为命中包含查询记忆自身，需过滤） */
	private static final int SUPERSEDE_SCAN_TOPK = 3 + 1;

	/** ACTIVE 记忆条数维持线：当前生效阈值（yml {@code memory.max-active-memories} 合并值，缺失回退默认） */
	private int activeCap() {
		ChatSettings.MemorySection memory = configPort.current().memory();
		Integer cap = memory != null ? memory.maxActiveMemories() : null;
		return cap != null && cap > 0 ? cap : DEFAULT_MAX_ACTIVE_MEMORIES;
	}

	private final MemoryOperations memoryOperations;

	private final HiddenAgentExecutor hiddenAgentExecutor;

	private final ObjectMapper objectMapper;

	/** 蒸馏状态持久化存储（时间基线跨重启连续） */
	private final MemoryStateStore stateStore;

	/** 额外日志端口：与主日志隔离的异步审计日志（记录 distillGroup 等报错现场） */
	private final ExtraLogPort extraLogPort;

	/** 业务配置端口：读取 memory.lifecycle 段的取代扫描开关与阈值（PATCH 后即时生效） */
	private final BusinessConfigPort configPort;

	public MemoryDistillCoordinator(MemoryOperations memoryOperations, HiddenAgentExecutor hiddenAgentExecutor,
			ObjectMapper objectMapper, MemoryStateStore stateStore, ExtraLogPort extraLogPort,
			BusinessConfigPort configPort) {
		this.memoryOperations = memoryOperations;
		this.hiddenAgentExecutor = hiddenAgentExecutor;
		this.objectMapper = objectMapper;
		this.stateStore = stateStore;
		this.extraLogPort = extraLogPort;
		this.configPort = configPort;
	}

	/** 当前生效的 lifecycle 配置（merge 后必非 null，字段值由 yml 完整默认保证） */
	private ChatSettings.MemorySection.Lifecycle lifecycle() {
		return configPort.current().memory().lifecycle();
	}

	/** 当前是否文档型存储范式（storageMode=document；缺省视为向量化） */
	private boolean isDocumentMode() {
		ChatSettings.MemorySection memory = configPort.current() != null ? configPort.current().memory() : null;
		MemoryStorageMode mode = memory != null ? memory.storageMode() : null;
		return mode == MemoryStorageMode.DOCUMENT;
	}

	/** 检查并触发蒸馏（由生命周期调度器每日触发） */
	public void checkAndDistill() {
		try {
			Map<String, Long> stats = memoryOperations.countByAllStatuses();
			long activeCount = stats.getOrDefault("ACTIVE", 0L);
			long totalCount = stats.values().stream().mapToLong(Long::longValue).sum();

			MemoryStateStore.State state = stateStore.load();
			int newMemories = (int) (totalCount - state.lastDistillCount());
			Instant now = Instant.now();

			int cap = activeCap();
			boolean shouldDistill = false;
			String reason = "";

			if (activeCount > cap) {
				shouldDistill = true;
				reason = "ACTIVE 记忆数量 " + activeCount + " 超过阈值 " + cap;
			}
			else if (state.lastDistillAt() == null) {
				// 从未蒸馏（含状态文件新建/损坏）：攒够新增量即做首次蒸馏
				if (newMemories >= NEW_MEMORY_TRIGGER) {
					shouldDistill = true;
					reason = "从未蒸馏且已有 " + newMemories + " 条记忆";
				}
			}
			else if (ChronoUnit.DAYS.between(state.lastDistillAt(), now) >= MIN_DISTILL_INTERVAL_DAYS
					&& newMemories >= NEW_MEMORY_TRIGGER) {
				shouldDistill = true;
				reason = "距上次蒸馏 " + ChronoUnit.DAYS.between(state.lastDistillAt(), now) + " 天且新增 " + newMemories
						+ " 条记忆";
			}

			if (shouldDistill) {
				log.info("[MEMORY-DISTILL] 开始蒸馏，触发原因: {}", reason);
				if (executeDistillation(state)) {
					// 仅真正完成蒸馏才推进时间基线与增量基数（失败次日重试）
					stateStore.save(state.withDistillCompleted(Instant.now(), (int) totalCount));
				}
			}
			else {
				log.debug("[MEMORY-DISTILL] 跳过蒸馏: active={}, total={}, daysSinceLast={}, newMem={}", activeCount,
						totalCount,
						state.lastDistillAt() == null ? -1 : ChronoUnit.DAYS.between(state.lastDistillAt(), now),
						newMemories);
			}
		}
		catch (Exception e) {
			log.error("[MEMORY-DISTILL] 蒸馏检查失败", e);
		}
	}

	/**
	 * 执行蒸馏：Phase 1 矛盾取代扫描 + Phase 2 碎片合并。
	 * <p>
	 * 任一批次 LLM 调用失败或被跳过都不做破坏性动作，不影响其他批次与已有记忆。
	 * </p>
	 * @param state 蒸馏前状态（Phase 1 用 lastDistillAt 作为扫描起点）
	 * @return 是否真正完成本次蒸馏（false = 执行异常失败，调用方不应推进蒸馏时间基线）
	 */
	private boolean executeDistillation(MemoryStateStore.State state) {
		try {
			List<Memory> active = memoryOperations.listAll(null, null, null, List.of(MemoryStatus.ACTIVE));
			if (active == null || active.isEmpty()) {
				return true;
			}

			// Phase 1：矛盾取代扫描（近端新增记忆 × 同命名空间相似对 → judge 判定）
			// 文档型存储无向量相似度预筛，全量 O(n²) 对比会爆 LLM 调用，故跳过（碎片蒸馏合并基于 listAll 不受影响）
			int superseded = 0;
			if (lifecycle().supersedeScanEnabled() && !isDocumentMode()) {
				superseded = supersedeScan(active, state, lifecycle().supersedeSimilarityThreshold());
			}

			// Phase 2：碎片蒸馏合并（重读 ACTIVE，Phase 1 标记取代的记忆已退出列表）
			int merged = mergeFragments();

			// Phase 3：条数软维持线 —— 蒸馏收敛后 ACTIVE 仍超阈值，按「低 importance + 久未访问」归档压回
			// （软删可恢复，画像豁免）；保证记忆量有上限闭环，不靠蒸馏听天由命
			int capped = enforceActiveCap();

			if (merged > 0 || superseded > 0 || capped > 0) {
				log.info("[MEMORY-DISTILL] 蒸馏完成: 合并 {} 组, 取代标记 {} 条, 归档压回 {} 条", merged, superseded, capped);
			}
			return true;
		}
		catch (Exception e) {
			log.error("[MEMORY-DISTILL] 蒸馏执行失败", e);
			return false;
		}
	}

	/**
	 * 条数软维持线：ACTIVE 超过 {@link #activeCap()}（yml memory.max-active-memories）时， 按
	 * 「importance 升序 + 最近访问时间最旧」归档压回阈值内。
	 * <p>
	 * 高价值画像（importance &gt;= lifecycle.minImportance）豁免；归档为软删（ARCHIVED，退出召回与常驻注入），
	 * 完整内容保留、可恢复，不物理删除（对齐「标记而非删除」哲学）。返回归档条数。
	 * </p>
	 */
	private int enforceActiveCap() {
		int cap = activeCap();
		List<Memory> active = memoryOperations.listAll(null, null, null, List.of(MemoryStatus.ACTIVE));
		if (active.size() <= cap) {
			return 0;
		}
		float minImportance = lifecycle().minImportance();
		int excess = active.size() - cap;
		List<Memory> cull = active.stream()
			.filter(m -> m.importance() < minImportance)
			.sorted(Comparator.comparing(Memory::importance)
				.thenComparing(m -> m.lastAccessedAt() != null ? m.lastAccessedAt() : Instant.MIN))
			.limit(excess)
			.toList();
		for (Memory m : cull) {
			memoryOperations.archive(m.id().value());
		}
		if (!cull.isEmpty()) {
			log.info("[MEMORY-DISTILL] 条数维持线: ACTIVE {} 条超阈值 {}，归档 {} 条（importance 低 + 久未访问）压回", active.size(), cap,
					cull.size());
		}
		return cull.size();
	}

	/**
	 * Phase 1 矛盾取代扫描。
	 * <p>
	 * 候选 = 上次蒸馏后新增的 GLOBAL/PROJECT ACTIVE 记忆（lastDistillAt 为 null 时全量），按创建时间降序取
	 * {@link #SUPERSEDE_SCAN_MAX} 条。对每条候选做同命名空间相似对检索，相似对交由 judge 判定： SUPERSEDE →
	 * 旧记忆标记被取代（指针指向候选，即新记忆）；COEXIST → 不动，留给 Phase 2。
	 * </p>
	 * @return 标记取代的记忆条数
	 */
	private int supersedeScan(List<Memory> active, MemoryStateStore.State state, Float thresholdConfig) {
		double threshold = thresholdConfig != null ? thresholdConfig : 0.85;
		Instant since = state.lastDistillAt();
		List<Memory> candidates = active.stream()
			.filter(m -> m.scope() != MemoryScope.SESSION)
			.filter(m -> since == null || !m.createdAt().isBefore(since))
			.sorted(Comparator.comparing(Memory::createdAt).reversed())
			.limit(SUPERSEDE_SCAN_MAX)
			.toList();
		if (candidates.isEmpty()) {
			return 0;
		}

		int count = 0;
		for (Memory candidate : candidates) {
			List<Memory> hits = memoryOperations.searchInNamespace(candidate.content(), candidate.scope(),
					workspaceIdOf(candidate), sessionIdOf(candidate), SUPERSEDE_SCAN_TOPK, threshold);
			// 过滤自身，只对创建时间早于候选的相似旧记忆判定（新取代旧，方向不可反）
			for (Memory old : hits) {
				if (old.id().equals(candidate.id()) || !old.createdAt().isBefore(candidate.createdAt())) {
					continue;
				}
				if (judgeSupersede(candidate, old)) {
					memoryOperations.markSuperseded(old.id().value(), candidate.id().value());
					count++;
					log.info("[MEMORY-DISTILL] 矛盾取代: {} 被 {} 取代", old.id(), candidate.id());
				}
			}
		}
		return count;
	}

	/** 单对取代判定：调用 memory-supersede-judge hidden agent；LLM 失败或解析失败返回 false（保守不动） */
	private boolean judgeSupersede(Memory fresh, Memory old) {
		String prompt = "新记忆 " + fresh.id().value() + ": " + fresh.content() + "\n旧记忆 " + old.id().value() + ": "
				+ old.content();
		try {
			String raw = hiddenAgentExecutor.execute(BuiltinAgentId.MEMORY_SUPERSEDE_JUDGE.code(), prompt, null);
			JsonNode root = objectMapper.readTree(LlmJsonExtractor.extract(raw));
			return "SUPERSEDE".equalsIgnoreCase(root.path("relation").asText(""));
		}
		catch (Exception e) {
			log.warn("[MEMORY-DISTILL] 取代判定失败（跳过该对，不做破坏动作）: {}", e.getMessage());
			return false;
		}
	}

	/**
	 * Phase 2 碎片蒸馏合并：按「类型 + 作用域 + 工作区」三元组聚合 ACTIVE 记忆，批量合并碎片并标记过时。
	 * <p>
	 * 顺序保证审计链完整：先合并拿到产物 id，再标记过时碎片（有产物时指针指向产物）。
	 * </p>
	 * @return 合并的组数
	 */
	private int mergeFragments() {
		List<Memory> active = memoryOperations.listAll(null, null, null, List.of(MemoryStatus.ACTIVE));

		// 仅蒸馏 GLOBAL/PROJECT 作用域（SESSION 属工作记忆）；分组键含 scope/workspaceId，
		// 防止跨作用域（GLOBAL 用户偏好 vs PROJECT 项目约定）与跨工作区记忆混合蒸馏产生归属随机的污染记忆
		Map<GroupKey, List<Memory>> grouped = active.stream()
			.filter(m -> m.scope() != MemoryScope.SESSION)
			.collect(Collectors.groupingBy(m -> new GroupKey(m.type(), m.scope(), m.metadata().workspaceId())));

		int merged = 0;
		int outdated = 0;
		for (var entry : grouped.entrySet()) {
			GroupKey key = entry.getKey();
			List<Memory> group = entry.getValue();
			if (group.size() < MERGE_MIN) {
				continue;
			}
			// 按创建时间取最旧的一批，控制单次 LLM 输入量
			List<Memory> batch = group.stream().sorted(Comparator.comparing(Memory::createdAt)).limit(BATCH).toList();

			DistillResult result = distillGroup(key, batch);
			if (result == null) {
				continue;
			}

			Set<String> batchIds = batch.stream().map(m -> m.id().value()).collect(Collectors.toSet());
			List<String> removedIds = result.removedIds().stream().filter(batchIds::contains).toList();

			// 合并：保留未移除的碎片为源；作用域/工作区取自分组键（组内一致，归属确定）
			List<String> keepIds = batch.stream()
				.map(m -> m.id().value())
				.filter(id -> !removedIds.contains(id))
				.toList();
			Memory mergedMemory = null;
			if (result.mergedContent() != null && !result.mergedContent().isBlank() && keepIds.size() >= 2) {
				mergedMemory = memoryOperations.mergeMemories(result.mergedContent().trim(), key.type(), key.scope(),
						result.importance(), keepIds, workspaceIdOf(key));
				merged++;
				log.info("[MEMORY-DISTILL] 合并 {} 条 {} 碎片为 1 条（scope={}, workspace={}）", keepIds.size(), key.type(),
						key.scope(), key.workspaceId());
			}

			// 过时碎片标记被取代：有合并产物时指针指向产物（完整审计链），无产物时空指针（无明确取代者）
			for (String id : removedIds) {
				memoryOperations.markSuperseded(id, mergedMemory != null ? mergedMemory.id().value() : null);
				outdated++;
			}
		}

		if (outdated > 0) {
			log.info("[MEMORY-DISTILL] 标记过时碎片 {} 条", outdated);
		}
		return merged;
	}

	/** 分组键还原为工作区 ID 值对象（GLOBAL 组无工作区为 null） */
	private WorkspaceId workspaceIdOf(GroupKey key) {
		return key.workspaceId() != null ? WorkspaceId.of(key.workspaceId()) : null;
	}

	/** 记忆元数据还原为工作区 ID 值对象（GLOBAL 记忆无归属为 null） */
	private WorkspaceId workspaceIdOf(Memory memory) {
		String ws = memory.metadata().workspaceId();
		return ws != null ? WorkspaceId.of(ws) : null;
	}

	/** 记忆元数据还原为会话 ID 值对象（GLOBAL/PROJECT 记忆无会话为 null） */
	private SessionId sessionIdOf(Memory memory) {
		String sid = memory.metadata().sessionId();
		return sid != null ? SessionId.of(sid) : null;
	}

	/** 调用 memory-distiller hidden agent 蒸馏一批碎片；LLM 失败或输出无法解析返回 null */
	private DistillResult distillGroup(GroupKey key, List<Memory> batch) {
		StringBuilder sb = new StringBuilder("记忆类型: ").append(key.type().name())
			.append("\n作用域: ")
			.append(key.scope().name())
			.append("\n");
		for (Memory m : batch) {
			sb.append(m.id().value()).append(": ").append(m.content()).append('\n');
		}
		try {
			String raw = hiddenAgentExecutor.execute(BuiltinAgentId.MEMORY_DISTILL.code(), sb.toString(), null);
			JsonNode root = objectMapper.readTree(LlmJsonExtractor.extract(raw));
			String mergedContent = root.path("mergedContent").asText(null);
			Float importance = root.path("importance").isNumber() ? (float) root.path("importance").asDouble() : null;
			Set<String> removedIds = new HashSet<>();
			JsonNode removedNode = root.path("removedIds");
			if (removedNode.isArray()) {
				removedNode.forEach(n -> removedIds.add(n.asText()));
			}
			return new DistillResult(mergedContent, importance != null ? importance : 0.0f, removedIds);
		}
		catch (Exception e) {
			log.warn("[MEMORY-DISTILL] 蒸馏 LLM 调用/解析失败（跳过批次，不做破坏动作）: {}", e.getMessage());
			return null;
		}
	}

	/** 获取蒸馏状态（供 UI 展示） */
	public DistillStatus getStatus() {
		Map<String, Long> stats = memoryOperations.countByAllStatuses();
		long activeCount = stats.getOrDefault("ACTIVE", 0L);
		long totalCount = stats.values().stream().mapToLong(Long::longValue).sum();
		MemoryStateStore.State state = stateStore.load();
		Instant lastAt = state.lastDistillAt();
		long daysSinceLast = lastAt != null ? ChronoUnit.DAYS.between(lastAt, Instant.now()) : -1;
		int newMemories = (int) (totalCount - state.lastDistillCount());
		boolean intervalReached = lastAt != null
				? daysSinceLast >= MIN_DISTILL_INTERVAL_DAYS && newMemories >= NEW_MEMORY_TRIGGER
				: newMemories >= NEW_MEMORY_TRIGGER;
		return new DistillStatus(activeCount, totalCount, lastAt, daysSinceLast, activeCount > activeCap(),
				intervalReached);
	}

	/** 蒸馏状态值对象 */
	public record DistillStatus(long activeCount, long totalCount, Instant lastDistillAt, long daysSinceLastDistill,
			boolean thresholdReached, boolean intervalReached) {
	}

	/**
	 * 蒸馏分组键 —— 类型 + 作用域 + 工作区三元组。
	 * <p>
	 * 同组记忆才允许互相合并：GLOBAL（跨项目通用）与 PROJECT（项目绑定）语义不同， 不同工作区的 PROJECT
	 * 记忆归属不同，混合蒸馏会让合并产物的归属随批次排序漂移。
	 * </p>
	 */
	private record GroupKey(MemoryType type, MemoryScope scope, String workspaceId) {
	}

	/** 单批次蒸馏结果 */
	private record DistillResult(String mergedContent, float importance, Set<String> removedIds) {
	}

}
