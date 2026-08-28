package com.yuemo.ai.chat.domain.model.chatcontext;

import java.time.Instant;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.ChangedSection;
import com.yuemo.ai.chat.domain.enums.CompactionReason;
import com.yuemo.ai.chat.domain.model.session.event.CompactionEnded;
import com.yuemo.ai.chat.domain.model.session.event.CompactionFailed;
import com.yuemo.ai.chat.domain.model.session.event.CompactionWarning;
import com.yuemo.ai.chat.domain.model.session.event.ContextUpdated;
import com.yuemo.ai.chat.domain.model.session.event.SystemPromptOversized;
import com.yuemo.ai.chat.domain.model.session.event.ToolBudgetSeen;
import com.yuemo.ai.chat.domain.model.session.event.ToolResultsBudgeted;
import com.yuemo.ai.chat.domain.model.session.event.ToolOutputsCleared;
import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.usage.TokenUsage;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.gateway.CompactionCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.ContextCompactor;
import com.yuemo.ai.chat.domain.port.gateway.TokenEstimatorPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryCompactionHook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 压缩引擎 —— ChatContext 5 个内部组件之一（核心组件）。
 * <p>
 * <b>职责</b>：统一压缩状态 + maybeCompact 同步阻塞 + 直接消费 {@link ChatContextMessage}。
 * </p>
 * <p>
 * <b>核心定位</b>：
 * </p>
 * <ul>
 * <li>承接原 ChatContext 的压缩逻辑（增量游标粗筛 + 调用 ContextCompactor + 重组 MessageStore）</li>
 * <li>持有所有压缩相关状态（cursor / lastCompactionMessageId / lastCompactionAt），ChatContext 不再持有</li>
 * <li>终态事件（CompactionEnded/ContextUpdated/CompactionWarning）经 {@link EventPublisher}
 * 内部直接发布（与 compactManually 一致）</li>
 * <li>CompactionStarted 通过 ContextCompactor 内部回调发（由 callbacks.onStarted 实现）；不推送 summary 增量（对齐 opencode 做法避免 buffer 溢出）</li>
 * </ul>
 * <p>
 * <b>触发时序</b>（同步阻塞，在 {@code CompactingToolCallingAdvisor.doBeforeStream} 内调用）：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Advisor as CompactingToolCallingAdvisor
 *     participant Engine as CompactionEngine
 *     participant Compactor as ContextCompactor
 *     participant Store as MessageStore
 *     participant Pub as EventPublisher
 *     participant EB as EventBus
 *     participant LLM as LLM
 *
 *     Note over Advisor,LLM: doBeforeStream（同步阻塞）
 *     Advisor->>Engine: maybeCompact(turnId, callbacks)
 *
 *     alt 未触发压缩
 *         Engine-->>Advisor: return false
 *     else 触发压缩
 *         Engine->>Engine: 增量累加 token
 *         Engine->>Engine: 粗筛阈值
 *         Engine->>Compactor: compactIfNeeded(messages, reason, model, systemTokens, onStarted)
 *         Note over Compactor: 内部通过 callbacks.onStarted 回调发<br/>CompactionStarted
 *         Compactor-->>Engine: CompactionResult
 *         Engine->>Store: replaceByCompaction(compactionId, summary, recent)
 *         Engine->>Pub: publish(CompactionEnded, ContextUpdated)
 *         Engine-->>Advisor: return true
 *         EB->>Store: 同步通知 applyEvents<br/>(跳过 CompactionEnded)
 *     end
 * ```
 * @formatter:on
 */
final class CompactionEngine {

	/** 日志记录器（domain 层零 Lombok 依赖，使用 SLF4J 门面） */
	private static final Logger log = LoggerFactory.getLogger(CompactionEngine.class);

	/** 压缩内核 port（domain service，由 Assembler 注入） */
	private final ContextCompactor contextCompactor;

	/** Token 估算器 port（统一 domain/infra 口径，由 Assembler 注入） */
	private final TokenEstimatorPort tokenEstimatorPort;

	/** 压缩进入态（只读，session 创建时传入） */
	private final CompactionState initialState;

	/** 关联的 MessageStore（用于同步重组） */
	private final MessageStore messageStore;

	/** 当前会话 ID（用于构造 CompactionEnded / ContextUpdated） */
	private final SessionId sessionId;

	/** 事件发布器（发布 CompactionEnded / ContextUpdated durable 事件） */
	private final EventPublisher eventPublisher;

	/** 记忆压缩钩子（压缩完成后保存摘要为 SESSION_SUMMARY 记忆，可为 null） */
	private final MemoryCompactionHook memoryCompactionHook;

	/** 增量 token 游标（per-session，避免每次 maybeCompact 全量重算） */
	private int lastCountedSize;

	/** 已估算的累计 token 数 */
	private long accumulatedTokens;

	/** 最近一次压缩产出的消息 ID，null 表示从未压缩 */
	private CompactionId lastCompactionMessageId;

	/** 最近一次压缩时间戳（epoch millis），null 表示从未压缩 */
	private Long lastCompactionAt;

	/**
	 * 最近一次真实 LLM input tokens 锚点（含 system/rules/tools/全部 messages，由 LLM 返回的 usage 计量）。
	 * <p>
	 * 0 表示尚无真实锚点（首轮或压缩后），此时回落字符估算兜底。 由 {@link #recordLlmInput(TokenUsage)} 在 step
	 * 完结（doAfterStream）时写入，供下一次 {@link #maybeCompact}（doBeforeStream）作压缩粗筛的基准。
	 * </p>
	 */
	private long lastRealInputTokens;

	/**
	 * 推理内容是否计入 token 估算（会话级口径）。
	 * <p>
	 * 由每次 {@link #maybeCompact} / {@link #compactManually} 按当前模型刷新（调
	 * {@link ContextCompactor#pushReasoningToLlm}），供 {@link #estimateTokens} /
	 * {@link #sumTokens} / {@link #resetCursorAndRebuild} 统一使用。补偿"包装为单内容字段"的净
	 * effect：仅当模型开启 推理回传时 reasoning 才真实占用上下文窗口，需与 {@code ChatContextMessageConverter}
	 * 回传口径一致 （否则思考型模型粗筛低估、上下文溢出也不触发压缩）。
	 * </p>
	 */
	private boolean pushReasoning;

	/** 锚点时刻 MessageStore 的消息条数（用于增量估算锚点之后新增的消息） */
	private int anchorCountedSize;

	/**
	 * 上次成功 LLM 请求的时间戳（epoch millis），null 表示尚未发起过请求。
	 * <p>
	 * 由 {@link #recordLlmInput(TokenUsage)} 在 doAfterStream 记录，供 Layer 1 微压缩的缓存冷热判断：
	 * 距本次请求超过缓存 TTL 视为缓存已冷，此时清理旧工具结果不产生额外缓存 miss。
	 * </p>
	 */
	private Long lastRequestAtMillis;

	/**
	 * 构造器（由 Assembler 调用）。
	 * @param contextCompactor 压缩内核 port
	 * @param tokenEstimatorPort Token 估算器 port（统一 token 估算口径）
	 * @param initialState 压缩进入态（只读）
	 * @param messageStore 关联的 MessageStore
	 * @param eventPublisher 事件发布器（发布 CompactionEnded / ContextUpdated durable 事件）
	 * @param sessionId 当前会话 ID
	 * @param memoryCompactionHook 记忆压缩钩子（可为 null，表示不触发钩子）
	 */
	public CompactionEngine(ContextCompactor contextCompactor, TokenEstimatorPort tokenEstimatorPort,
			CompactionState initialState, MessageStore messageStore, EventPublisher eventPublisher, SessionId sessionId,
			MemoryCompactionHook memoryCompactionHook) {
		if (contextCompactor == null) {
			throw new IllegalArgumentException("压缩内核不能为空");
		}
		if (tokenEstimatorPort == null) {
			throw new IllegalArgumentException("Token 估算器不能为空");
		}
		if (initialState == null) {
			throw new IllegalArgumentException("压缩进入态不能为空");
		}
		if (messageStore == null) {
			throw new IllegalArgumentException("MessageStore 不能为空");
		}
		if (eventPublisher == null) {
			throw new IllegalArgumentException("事件发布器不能为空");
		}
		if (sessionId == null) {
			throw new IllegalArgumentException("会话 ID 不能为空");
		}
		this.contextCompactor = contextCompactor;
		this.tokenEstimatorPort = tokenEstimatorPort;
		this.initialState = initialState;
		this.messageStore = messageStore;
		this.eventPublisher = eventPublisher;
		this.sessionId = sessionId;
		this.memoryCompactionHook = memoryCompactionHook;
		// 初始游标：全量建基线（首次 maybeCompact 增量累加从 0 开始扫描全量，与旧逻辑等价）
		this.lastCountedSize = 0;
		this.accumulatedTokens = 0L;
		// ponytail: 重启场景下 lastCompactionMessageId 不从 initialState 恢复
		// （CompactionState 只记录 baselineSeq+recent+lastCompactionAt，不含压缩消息 ID）。
		// MessageStore.initializeWithCompaction 已从最后一条 CompactionEnded 重建 LLM 视图，
		// 压缩边界识别由 ChatMessageRole.COMPACTION 角色判断，不依赖此字段。下次压缩时设置为新 ID。
		this.lastCompactionMessageId = null;
		this.lastCompactionAt = initialState.lastCompactionAt() != null ? initialState.lastCompactionAt().toEpochMilli()
				: null;
	}

	// ============ 只读 accessor ============

	/** 最近一次压缩产出的消息 ID */
	public CompactionId lastCompactionMessageId() {
		return lastCompactionMessageId;
	}

	/** 最近一次压缩时间戳（epoch millis） */
	public Long lastCompactionAt() {
		return lastCompactionAt;
	}

	/** 累计 token 数（增量累加值，仅用于压缩阈值判断，maybeCompact 未调用时为 0） */
	public long accumulatedTokens() {
		return accumulatedTokens;
	}

	/**
	 * 记录一次真实 LLM input tokens 锚点（doAfterStream 时调用）。
	 * <p>
	 * 真实 input tokens 由 LLM 返回的 usage 计量，已包含 system/rules/tools/全部 messages， 是「当前上下文真实
	 * 占用」的最精确锚点。记录后下一次 {@link #maybeCompact}（doBeforeStream）以该锚点为基准， 叠加锚点之后新增消息的
	 * 字符估算，逼近当前上下文的真实 token 数，替代纯字符估算。
	 * </p>
	 * <p>
	 * 锚点接管后，旧的字符估算增量账本（{@code accumulatedTokens}/{@code lastCountedSize}）作废并归零，
	 * 避免两套口径混用导致阈值判断漂移。
	 * </p>
	 * @param tokens 本次 LLM 调用的真实用量，null 或 input 非正数时忽略（不更新锚点）
	 */
	public void recordLlmInput(TokenUsage tokens) {
		if (tokens == null || tokens.input() <= 0) {
			return;
		}
		this.lastRealInputTokens = tokens.input();
		this.anchorCountedSize = messageStore.messages().size();
		// 锚点接管：废弃字符估算账本，避免混用
		this.accumulatedTokens = 0L;
		this.lastCountedSize = messageStore.messages().size();
		// 记录本次成功请求时间，供 Layer 1 微压缩的缓存冷热判断
		this.lastRequestAtMillis = System.currentTimeMillis();
	}

	/**
	 * 全量估算当前 messages 的 token 数（不依赖 accumulatedTokens 的累加状态）。
	 * <p>
	 * 供 {@link ChatContext#snapshot()} 使用，确保 REST 查询场景（maybeCompact
	 * 未被调用、accumulatedTokens=0） 也能返回准确的 token 数。口径由 {@link TokenEstimatorPort} 统一。
	 * </p>
	 * <p>
	 * 性能：O(n)，n 为 messages 条数。snapshot 非热路径（每轮 LLM 调用 + REST 查询各一次），可接受。
	 * </p>
	 * @return 当前 messages 全量 token 估算值
	 */
	public long estimateTotalTokens() {
		return sumTokens(messageStore.messages());
	}

	/**
	 * 压缩 token 阈值（按模型动态，供 snapshot 拼装）。
	 * <p>
	 * 模型配置了 {@code inputMaxTokens}（上下文窗口）时，由 {@code ContextCompactor} 按
	 * {@code (inputMaxTokens - max(maxTokens, reservedTokens)) × autoPct}
	 * 动态计算，使右侧栏展示与真实压缩触发阈值一致； model 为 null 时回退固定 yml 值。
	 * </p>
	 * @param model 当前模型选择器（可能为 null）
	 * @return 压缩 token 阈值
	 */
	public long tokenThreshold(ModelSelector model) {
		return contextCompactor.tokenThreshold(model);
	}

	/**
	 * 当前上下文窗口信息（窗口构成 + 三档阈值 + 切分预算，供快照拼装）。
	 * <p>
	 * 由 {@code ContextCompactor} 委托 {@code ContextWindowRules} 唯一规则源产出， 压密触发与前端快照共用同一份
	 * 窗口数据，保证右侧栏展示与真实压缩触发完全一致。
	 * </p>
	 * @param model 当前模型选择器（可能为 null）
	 * @return 不可变上下文窗口信息
	 */
	public ContextWindowInfo contextWindow(ModelSelector model) {
		return contextCompactor.contextWindow(model);
	}

	/**
	 * 估算任意文本的 token 数（委托 {@link TokenEstimatorPort}，供 {@link ChatContext#snapshot()}
	 * system 段同口径估算）。
	 * @param text 文本，null/空串返回 0
	 * @return 估算 token 数
	 */
	public long estimateText(String text) {
		return tokenEstimatorPort.estimate(text);
	}

	// ============ 压缩触发（doBeforeStream 调用） ============

	/**
	 * 判断并执行压缩（同步阻塞实现，自动压缩入口）。
	 * <p>
	 * 内部流程：
	 * </p>
	 * <ol>
	 * <li>Layer 1 Microcompact：规则裁剪，零 LLM 调用，标记旧 tool 输出为 cleared；命中则重置游标全量重算</li>
	 * <li>增量累加 token：从 {@code lastCountedSize} 扫描 MessageStore 新增消息累加，O(增量) 而非 O(n)</li>
	 * <li>警告阈值判断：累计 token 超 {@code warningThreshold} 但未超 {@code tokenThreshold} 时推送
	 * {@link CompactionWarning}（live-only，不阻塞流程）</li>
	 * <li>粗筛阈值：未超 {@code tokenThreshold} 直接返回 false</li>
	 * <li>超阈值则调 {@code ContextCompactor.compactIfNeeded} 精确判断+压缩（内部仅一次
	 * resolveBoundary）</li>
	 * <li>压缩成功：调 {@code MessageStore.replaceByCompaction} 同步重组 messages</li>
	 * <li>重置游标 + 记录压缩状态</li>
	 * <li>通过 {@code eventPublisher} 发 {@link CompactionEnded} durable 事件（同步通知
	 * SyncSubscriber）</li>
	 * <li>补发 {@link ContextUpdated}（live-only）：压缩完成消息结构变化，携带最新快照通知前端更新上下文视图</li>
	 * </ol>
	 * <p>
	 * <b>线程安全</b>：单线程写（advisor 主线程），无需 synchronized。
	 * </p>
	 * @param turnId 当前 turn 的 ID（用于构造 CompactionEnded.turnId）
	 * @param callbacks 压缩回调（推送 CompactionStarted/Delta/Ended），null 表示不推送
	 * @param model 当前模型选择，用于按 per-model inputMaxTokens 计算百分比阈值，可为 null（走固定回退）
	 * @param cwd 工作区主工作目录（Layer 0 预算裁剪落盘用，透传给 ContextCompactor.applyToolResultBudget）
	 * @param systemTokens system 段累计 token 数（由 ChatContext 按 SystemPromptStore
	 * 估算，纳入压缩阈值判断）
	 * @return true 表示触发了压缩（messages 已重组）；false 表示未触发
	 */
	public boolean maybeCompact(TurnId turnId, CompactionCallbacks callbacks, ModelSelector model, Path cwd,
			StepId stepId, long systemTokens) {
		// 刷新推理计量口径：按当前模型配置决定 reasoning 是否计入 token 估算（粗筛需与内核精确判断同口径）
		pushReasoning = contextCompactor.pushReasoningToLlm(model);
		// 前置裁剪（Layer 0 + Layer 1，零 LLM 调用）：与 compactManually 共用同一逻辑，保证自动/手动压缩行为一致
		List<ChatContextMessage> messages = applyBudgetAndMicrocompact(messageStore.messages(), turnId, cwd);

		// 2. 计算当前上下文估算值：
		// - 有真实锚点：currentEstimate = 上次真实 input（已含 system/rules/tools/messages）+
		// 锚点后新增消息增量估算
		// - 无锚点（首轮或压缩后）：回落字符估算增量累加（不含 system 段）
		long currentEstimate;
		if (lastRealInputTokens > 0) {
			long delta = 0;
			for (int i = anchorCountedSize; i < messages.size(); i++) {
				delta += estimateTokens(messages.get(i));
			}
			currentEstimate = lastRealInputTokens + delta;
		}
		else {
			for (int i = lastCountedSize; i < messages.size(); i++) {
				accumulatedTokens += estimateTokens(messages.get(i));
			}
			lastCountedSize = messages.size();
			currentEstimate = accumulatedTokens;
		}
		// 统一预算口径：真实锚点已含 system；无锚点需额外叠加 system 段
		long budgetTotal = lastRealInputTokens > 0 ? currentEstimate : currentEstimate + systemTokens;

		// 2.5 system 段过大保护：system token 达到/超过自动压缩阈值时跳过压缩仅告警。
		// 压缩无法裁掉 system 段（system 由 SystemPromptStore 独立管理，不参与对话历史压缩），
		// 若照常压缩会演变成每次 doBeforeStream 都重复压缩、却始终无法收敛的死循环。
		long autoCompactThreshold = contextCompactor.tokenThreshold(model);
		if (systemTokens >= autoCompactThreshold) {
			eventPublisher.publish(
					new SystemPromptOversized(sessionId, systemTokens, autoCompactThreshold, Instant.now()), sessionId);
			return false;
		}

		// 3. 警告阈值判断：预算超警告阈值但未超自动压缩阈值时，产出 CompactionWarning（live-only）
		// 不阻塞流程，继续往下走粗筛阈值判断
		long warningThreshold = contextCompactor.warningThreshold(model);
		if (budgetTotal > warningThreshold && budgetTotal <= contextCompactor.tokenThreshold(model)) {
			eventPublisher.publish(new CompactionWarning(sessionId, budgetTotal, warningThreshold, Instant.now()),
					sessionId);
		}

		// 4. 增量粗筛：未超阈值直接返回
		if (budgetTotal <= contextCompactor.tokenThreshold(model)) {
			return false;
		}

		// 5. 构造回调适配（ContextCompactor 签名接收 Runnable onStarted）
		CompactionCallbacks effectiveCallbacks = callbacks == null ? CompactionCallbacks.noop() : callbacks;
		// 生成压缩消息 ID（用于 CompactionStarted/Ended 和 recent 引用）
		CompactionId compactionId = CompactionId.create();
		// onStarted 在确认要压缩后由内核触发（推送 CompactionStarted）。用标志记录其是否已触发，
		// 供后续失败/摘要为空时判断是否需要补发 CompactionFailed 闭合事件流（对齐手动路径闭合语义）。
		AtomicBoolean startedFired = new AtomicBoolean(false);
		Runnable onStarted = () -> {
			startedFired.set(true);
			effectiveCallbacks.onStarted(compactionId);
		};

		// 6. 调压缩内核（内部一次 resolveBoundary 精确判断，超阈值才真正压缩；systemTokens 透传纳入判断）
		Optional<CompactionResult> opt;
		try {
			opt = contextCompactor.compactIfNeeded(messages, CompactionReason.AUTO, model, systemTokens, onStarted);
		}
		catch (Exception e) {
			// 压缩内核异常：仅当 CompactionStarted 已推送（onStarted 已触发）时补发 CompactionFailed 闭合事件流，
			// 避免前端压缩条一直转圈不消失；若 onStarted 尚未触发，前端未收到任何压缩信号，静默降级即可
			// （不发孤儿 Failed，仅记录日志，messages 未被重组不影响本轮继续）。
			if (startedFired.get()) {
				log.error("[COMPACTION] 自动压缩失败: turnId={}", turnId.value(), e);
				publishAutoFailed(turnId, compactionId, AppError.COMPACT_FAILED);
			}
			return false;
		}

		// 7. 未超阈值（精确判断）或无需压缩
		if (opt.isEmpty()) {
			return false;
		}
		CompactionResult result = opt.get();
		// summary 为空表示无可压缩内容（如消息太少），不修改 messages。
		// 但内核确认压缩后已触发 onStarted（CompactionStarted 已推送），补发 CompactionFailed 闭合事件流。
		if (result.summary().isBlank()) {
			log.info("[COMPACTION] 自动压缩跳过（summary 为空）: turnId={}", turnId.value());
			publishAutoFailed(turnId, compactionId, AppError.COMPACT_SKIPPED);
			return false;
		}

		// 8. 同步重组 MessageStore（替换式压缩：新 CompactionMessage + 近端 N 条消息）
		messageStore.replaceByCompaction(compactionId, result.summary(), result.recentMessages());

		// 9. 重置游标：全量重算压缩后的 messages（O(n)，但 n 是压缩后条数，且仅压缩时执行）
		// ponytail: 不用 recentTokens + compactionMsgTokens 拼接，避免遗漏 system 段 token 导致阈值判断偏小
		resetCursorAndRebuild();

		// 10. 记录压缩状态
		lastCompactionMessageId = compactionId;
		lastCompactionAt = System.currentTimeMillis();

		// 11. 发布 CompactionEnded durable 事件（与 compactManually 一致，内部直接 publish）
		// ponytail: 不调 callbacks.onEnded —— onEnded 会通过
		// eventSink→doOnNext→eventService.publish 再次发送，
		// 导致 CompactionEnded 被持久化两次、SessionProjector 收到两次截断通知。
		eventPublisher.publish(buildEndedEvent(turnId, compactionId, CompactionReason.AUTO.code(), result, stepId),
				sessionId);

		// 11.5 记忆压缩钩子：保存摘要为 SESSION_SUMMARY
		invokeCompactionHook(compactionId, turnId, result.summary());

		// 12. 补发 ContextUpdated（live-only）：压缩完成后消息结构变化，携带最新快照通知前端更新上下文视图。
		// 设计文档决策矩阵第 20 条：原 ContextChangedSignal 已删除，职责合并到 ContextUpdated。
		// ponytail: CompactionEngine 无法访问 SystemPromptStore，快照不含 system 段 token；
		// 自动压缩场景下 advisor 的 pushContextUpdated 随后会补发含 system 段的完整快照，
		// 此处快照仅作即时通知（前端据此刷新消息列表）。
		eventPublisher.publish(
				new ContextUpdated(sessionId, buildSnapshot(model), Set.of(ChangedSection.MESSAGES), Instant.now()),
				sessionId);

		log.info("[COMPACTION] 自动压缩完成: turnId={}, compactionId={}, summaryTokens={}, recentCount={}", turnId.value(),
				compactionId.value(), result.recentTokens(), result.recentMessages().size());
		return true;
	}

	/**
	 * 自动压缩失败时发布 CompactionFailed 闭合事件流（与手动路径
	 * {@code CompactionFailed(COMPACT_SKIPPED/FAILED)} 语义对齐）。
	 * <p>
	 * 仅当 CompactionStarted 已推送后调用（此时前端压缩条已在展示，须以 Failed 终结避免一直转圈）； 失败不清空/重组
	 * MessageStore，不影响本轮 turn 继续执行。
	 * </p>
	 * @param turnId 当前 turn 的 ID（自动压缩归属）
	 * @param compactionId 本次压缩消息 ID
	 * @param error COMPACT_SKIPPED（摘要为空/未实际产出）或 COMPACT_FAILED（内核异常）
	 */
	private void publishAutoFailed(TurnId turnId, CompactionId compactionId, AppError error) {
		eventPublisher.publish(new CompactionFailed(sessionId, turnId, compactionId, CompactionReason.AUTO.code(),
				ErrorInfo.from(error), Instant.now()), sessionId);
	}

	/**
	 * 强制执行压缩（手动压缩入口，绕过阈值判断）。
	 * <p>
	 * 与 {@link #maybeCompact} 的区别：
	 * </p>
	 * <ul>
	 * <li>reason={@link CompactionReason#MANUAL}（事件标记为手动触发）</li>
	 * <li>跳过增量 token 累加和粗筛阈值——直接调 {@link ContextCompactor#compact} 强制压缩</li>
	 * <li>主动触发 {@code callbacks.onStarted}（手动压缩场景下 ContextCompactor.compact 不接受 onStarted
	 * 参数）</li>
	 * <li>不调用 {@code callbacks.onEnded}——避免与 {@code eventPublisher.publish} 重复发
	 * CompactionEnded （手动压缩场景调用方自己控制事件序列，CompactionEnded 统一由 eventPublisher 发 durable
	 * 事件）</li>
	 * <li>compactionId 与 turnId 独立生成——手动压缩作为独立 turn，turnId 标识 turn 归属， compactionId
	 * 标识压缩消息本身（落盘为 CompactionMessage.id）</li>
	 * </ul>
	 * <p>
	 * 共享的核心逻辑：replaceByCompaction 同步重组 + 游标重置 + 状态记录 + eventPublisher 发 CompactionEnded。
	 * </p>
	 * @param compactionId 本次压缩产生的消息 ID（"cmsg_" 前缀）
	 * @param turnId 本次压缩归属的 turn ID（"turn_" 前缀，独立生成，调用方应预先发 TurnStarted 事件）
	 * @param callbacks 压缩回调（推送 CompactionStarted/Delta），null 表示不推送
	 * @param model 当前模型选择，用于按 per-model inputMaxTokens 计算百分比阈值，可为 null（走固定回退）
	 * @param cwd 工作区主工作目录（Layer 0 预算裁剪落盘用，透传给 ContextCompactor.applyToolResultBudget）
	 * @return true 表示压缩成功（messages 已被重组），false 表示无需压缩（messages 为空或 summary 为空）
	 */
	public boolean compactManually(CompactionId compactionId, TurnId turnId, CompactionCallbacks callbacks,
			ModelSelector model, Path cwd) {
		// 刷新推理计量口径：按当前模型配置决定 reasoning 是否计入 token 估算（与 maybeCompact 一致）
		pushReasoning = contextCompactor.pushReasoningToLlm(model);
		List<ChatContextMessage> messages = messageStore.messages();
		if (messages.isEmpty()) {
			return false;
		}

		// 前置裁剪（Layer 0 + Layer 1，零 LLM 调用）：与 maybeCompact 共用同一逻辑，保证自动/手动压缩行为一致。
		// 手动压缩作为独立 turn，裁剪产生的 ToolResultsBudgeted 事件以本 turnId 落盘，重启回放可恢复。
		messages = applyBudgetAndMicrocompact(messages, turnId, cwd);

		CompactionCallbacks effectiveCallbacks = callbacks == null ? CompactionCallbacks.noop() : callbacks;

		// 1. 主动触发 onStarted（让 SSE 推送 CompactionStarted，提示前端开始压缩）
		// ponytail: 手动压缩不走 compactIfNeeded，需外部主动调 onStarted
		effectiveCallbacks.onStarted(compactionId);

		// 2. 调压缩内核强制压缩（reason=MANUAL；无 delta 推送，对齐 opencode 做法避免 buffer 溢出）
		CompactionResult result = contextCompactor.compact(messages, CompactionReason.MANUAL, model);

		// 3. summary 为空表示无可压缩内容
		if (result.summary().isBlank()) {
			return false;
		}

		// 4. 同步重组 MessageStore
		messageStore.replaceByCompaction(compactionId, result.summary(), result.recentMessages());

		// 5. 重置游标（与 maybeCompact 一致，避免下次 maybeCompact 基于错误状态判断）
		resetCursorAndRebuild();

		// 6. 记录压缩状态
		lastCompactionMessageId = compactionId;
		lastCompactionAt = System.currentTimeMillis();

		// 7. 发布 CompactionEnded durable 事件（落盘 + 同步通知 SyncSubscriber 重建 LLM 视图）
		// 不调 callbacks.onEnded 避免与 eventPublisher 重复（手动压缩 SSE 推送由调用方控制 CompactionStarted）
		eventPublisher.publish(buildEndedEvent(turnId, compactionId, CompactionReason.MANUAL.code(), result, null),
				sessionId);

		// 7.5 记忆压缩钩子：保存摘要为 SESSION_SUMMARY
		invokeCompactionHook(compactionId, turnId, result.summary());

		// 8. 补发 ContextUpdated（live-only）：压缩完成后消息结构变化，携带最新快照通知前端更新上下文视图。
		// 设计文档决策矩阵第 20 条：原 ContextChangedSignal 已删除，职责合并到 ContextUpdated。
		eventPublisher.publish(
				new ContextUpdated(sessionId, buildSnapshot(model), Set.of(ChangedSection.MESSAGES), Instant.now()),
				sessionId);

		log.info("[COMPACTION] 手动压缩完成: turnId={}, compactionId={}, summaryTokens={}, recentCount={}", turnId.value(),
				compactionId.value(), result.recentTokens(), result.recentMessages().size());
		return true;
	}

	// ============ 私有辅助 ============

	/**
	 * 前置裁剪：Layer 0 ToolResultBudget + Layer 1 Microcompact（零 LLM 调用）。
	 * <p>
	 * 自动（{@link #maybeCompact}）与手动（{@link #compactManually}）压缩共用此方法，保证两条路径行为一致 （方案
	 * A+B）：压缩前先对超大 tool_result 落盘+preview 替换（Layer 0），再标记过期 tool 输出为 cleared （Layer 1），使
	 * recent 消息在进入 LLM 摘要前已先行裁剪。
	 * </p>
	 * <p>
	 * Layer 0 命中时把 callId→preview 映射落盘为 {@link ToolResultsBudgeted} durable 事件，保证重启回放能恢复
	 * preview 状态（对齐 Claude Code 的 ContentReplacementRecord 思路）；Layer 1 为幂等规则裁剪，不持久化，
	 * 重启后首次 doBeforeStream 自动重跑自愈。
	 * </p>
	 * <p>
	 * 任一裁剪改变 messages 后都重置游标全量重算（避免下次累加基于错误状态）。
	 * </p>
	 * @param messages 当前 LLM 视图消息列表
	 * @param turnId 裁剪发生所属的 turn 的 ID（自动=当前 turn；手动=独立生成的压缩 turn）
	 * @param cwd 工作区主工作目录（Layer 0 预算裁剪落盘用）
	 * @return 裁剪后的最新 messages（可能已刷新）
	 */
	private List<ChatContextMessage> applyBudgetAndMicrocompact(List<ChatContextMessage> messages, TurnId turnId,
			Path cwd) {
		// 0. Layer 0 ToolResultBudget：per-turn 聚合预算裁剪，零 LLM 调用，把当前 turn 内聚合超预算的
		// 超大 tool_result 落盘+preview 替换（预算裁剪优先于数量裁剪：先处理可恢复的大结果，再处理过期小结果）
		ContextCompactor.ToolResultBudgetResult budgetResult = contextCompactor.applyToolResultBudget(messages, cwd,
				sessionId);
		Map<String, String> budgeted = budgetResult.replaced();
		if (!budgeted.isEmpty()) {
			messageStore.markToolResultsBudgeted(budgeted, System.currentTimeMillis());
			// 落盘 callId→preview 映射为 durable 事件，保证重启回放能恢复 preview 状态。preview 文本自包含在事件中，
			// 回放无需重新落盘。
			eventPublisher.publish(new ToolResultsBudgeted(sessionId, turnId, budgeted, Instant.now()), sessionId);
			// 预算裁剪改变了 messages（responseData 替换为 preview），重置游标全量重算
			messages = messageStore.messages();
			resetCursorAndRebuild();
		}
		// 0.1 seenIds 定稿冻结：本次检查的所有 fresh 结果（含被裁剪的）都标记 budgetSeenAt，之后不再进入预算裁剪。
		// 落盘为 durable 事件（A2），重启回放恢复 budgetSeenAt，与 ToolResultsBudgeted/ToolOutputsCleared
		// 对应。
		Set<String> frozen = budgetResult.frozen();
		if (!frozen.isEmpty()) {
			messageStore.markBudgetSeen(frozen, System.currentTimeMillis());
			eventPublisher.publish(new ToolBudgetSeen(sessionId, turnId, frozen, Instant.now()), sessionId);
			// budgetSeenAt 是定稿元数据，不改变 LLM 视图内容，无需 reset 游标；仅刷新消息引用
			messages = messageStore.messages();
		}

		// 1. Layer 1 Microcompact：规则裁剪，零 LLM 调用，标记旧 tool 输出为 cleared。
		// 缓存 TTL 感知：缓存热（距上次请求未超 TTL 且压缩后尚未重新发请求）时跳过，避免破坏前缀缓存；
		// 缓存冷时清理已发送的旧结果零成本（对齐 Claude Code time-based microcompact）。
		if (isCacheCold(System.currentTimeMillis())) {
			Set<String> toClear = contextCompactor.microcompact(messages);
			if (!toClear.isEmpty()) {
				messageStore.markToolOutputsCleared(toClear, System.currentTimeMillis());
				// 落盘 callId 集合为 durable 事件，保证重启回放能恢复 clearedAt 状态（对齐 Layer 0
				// ToolResultsBudgeted 的持久化思路）。清理只改内存 clearedAt 字段，不涉及外部文件。
				eventPublisher.publish(new ToolOutputsCleared(sessionId, turnId, toClear, Instant.now()), sessionId);
				// Microcompact 改变了 messages（tool 输出被替换为占位符），重置游标全量重算
				messages = messageStore.messages();
				resetCursorAndRebuild();
			}
		}
		return messages;
	}

	/**
	 * 判断缓存是否已冷（Layer 1 微压缩的触发门槛）。
	 * <p>
	 * 缓存冷 = 尚未发起过请求（无前缀缓存可破坏） || 距上次请求超过缓存 TTL（服务端缓存已过期，裁剪零成本） || 上次请求早于最近一次压缩（压缩后 prompt
	 * 结构大变，缓存必然全 miss，是天然缓存冷点）。 缓存热时跳过 Layer 1，避免清理已发送的旧结果破坏前缀缓存（对齐 Claude Code
	 * time-based microcompact 的 60 分钟缓存 TTL 对齐）。
	 * </p>
	 * @param now 当前时间戳（epoch millis）
	 * @return true 表示缓存已冷，可安全执行 Layer 1 老化清理
	 */
	private boolean isCacheCold(long now) {
		long ttlMillis = contextCompactor.cacheTtlMinutes() * 60_000L;
		boolean noRequestYet = lastRequestAtMillis == null;
		boolean ttlExpired = !noRequestYet && now - lastRequestAtMillis > ttlMillis;
		boolean afterCompact = !noRequestYet && lastCompactionAt != null && lastRequestAtMillis < lastCompactionAt;
		return noRequestYet || ttlExpired || afterCompact;
	}

	/**
	 * 估算单条消息 token 数。
	 * <p>
	 * 使用 {@link ChatContextMessage#tokenSourceText(boolean)} 获取完整内容文本（含 text /
	 * reasoning（可选） / toolCalls 参数 / toolResponses 响应数据），避免漏算工具与推理内容导致估算偏低。统一委托
	 * {@link TokenEstimatorPort} 估算。reasoning 计量口径由会话级 {@link #pushReasoning} 统一控制。
	 * </p>
	 */
	private long estimateTokens(ChatContextMessage m) {
		return tokenEstimatorPort.estimate(m.tokenSourceText(pushReasoning));
	}

	/**
	 * 对给定消息列表求和 token 数。
	 * @param messages 消息列表（不能为 null）
	 * @return 累计 token 数
	 */
	private long sumTokens(List<ChatContextMessage> messages) {
		long total = 0;
		for (ChatContextMessage m : messages) {
			total += estimateTokens(m);
		}
		return total;
	}

	/**
	 * 重置游标并基于当前 MessageStore 全量重算 accumulatedTokens。
	 * <p>
	 * 供压缩后（maybeCompact/compactManually）与 Microcompact 改变 messages 后统一调用， 避免三处重复的「重置游标 +
	 * 全量累加」逻辑。
	 * </p>
	 */
	private void resetCursorAndRebuild() {
		List<ChatContextMessage> current = messageStore.messages();
		lastCountedSize = current.size();
		accumulatedTokens = sumTokens(current);
		// 压缩/裁剪改变 messages 结构后真实锚点作废：回落字符估算基线，
		// 待下次 step 完结（doAfterStream）由 recordLlmInput 重新记录锚点
		lastRealInputTokens = 0L;
		anchorCountedSize = 0;
	}

	/**
	 * 构建 {@link CompactionEnded} 事件（自动/手动压缩共用，仅 reason code 不同）。
	 * <p>
	 * {@code tailStartSeq} 取 recent 消息中第一个非 null 的 {@code sourceEventSeq}， 用于重启回放时从该 seq
	 * 起重建近端消息。若取第一条消息的 seq 且其为 null（如压缩后紧跟的某条消息无事件映射）， 会导致 tailStartSeq=null、
	 * 近端消息在重启后丢失，故遍历跳过 null 值。
	 * </p>
	 * @param turnId 压缩归属的 turn ID
	 * @param compactionId 本次压缩消息 ID
	 * @param reasonCode 压缩原因
	 * code（{@link CompactionReason#AUTO}/{@link CompactionReason#MANUAL}）
	 * @param result 压缩结果
	 * @param stepId 触发压缩的 step（自动压缩=当前 step；手动压缩=null）
	 * @return CompactionEnded 事件
	 */
	private CompactionEnded buildEndedEvent(TurnId turnId, CompactionId compactionId, String reasonCode,
			CompactionResult result, StepId stepId) {
		Long tailStartSeq = null;
		for (ChatContextMessage msg : result.recentMessages()) {
			if (msg.sourceEventSeq() != null) {
				tailStartSeq = msg.sourceEventSeq();
				break;
			}
		}
		return new CompactionEnded(sessionId, turnId, stepId, compactionId, reasonCode, result.summary(), tailStartSeq,
				Instant.now());
	}

	/**
	 * 构建当前 ChatContext 快照（供 ContextUpdated 事件携带）。
	 * <p>
	 * ponytail: CompactionEngine 无法访问 SystemPromptStore，快照的 estimatedTokens 与
	 * messageCount 不含 system 段（与 {@link ChatContext#snapshot()} 口径略有差异）。 自动压缩场景下 advisor
	 * 的 pushContextUpdated 随后会补发含 system 段的完整快照； 手动压缩场景下此处快照为即时通知， 前端可据此刷新消息列表。
	 * </p>
	 * @param model 当前模型选择（用于按 per-model inputMaxTokens 计算动态阈值，可为 null）
	 * @return 当前 messages 的统计快照
	 */
	private ChatContextSnapshot buildSnapshot(ModelSelector model) {
		ContextWindowInfo window = contextCompactor.contextWindow(model);
		return new ChatContextSnapshot(accumulatedTokens, window.autoCompactThreshold(), window.maxContextTokens(),
				window.reservedOutputTokens(), messageStore.messages().size(), lastCompactionMessageId,
				lastCompactionAt);
	}

	/**
	 * 调用记忆压缩钩子（自动/手动压缩共用，null 安全）。
	 * <p>
	 * 压缩完成后调用，将摘要保存为 SESSION_SUMMARY 类型记忆。钩子异常仅 warn 日志，不阻断主流程。
	 * </p>
	 * @param compactionId 压缩消息 ID
	 * @param turnId 归属的 turn ID
	 * @param summary 压缩摘要文本
	 */
	private void invokeCompactionHook(CompactionId compactionId, TurnId turnId, String summary) {
		if (memoryCompactionHook == null || summary == null || summary.isBlank()) {
			return;
		}
		try {
			memoryCompactionHook.onCompacted(sessionId.value(), summary, compactionId.value(), turnId.value());
			log.debug("[MEMORY] 压缩钩子已触发: compactionId={}", compactionId.value());
		}
		catch (Exception e) {
			log.warn("[MEMORY] 压缩钩子失败，降级: compactionId={}, error={}", compactionId.value(), e.getMessage());
		}
	}

}
