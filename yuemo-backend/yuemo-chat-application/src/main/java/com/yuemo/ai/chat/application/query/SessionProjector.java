package com.yuemo.ai.chat.application.query;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import com.yuemo.ai.chat.domain.constants.TurnPaginationConstants;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.model.session.TurnEndReason;
import com.yuemo.ai.chat.domain.model.session.event.CompactionEnded;
import com.yuemo.ai.chat.domain.model.session.event.CompactionFailed;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.Prompted;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningEnded;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningStarted;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.StepEnded;
import com.yuemo.ai.chat.domain.model.session.event.StepFailed;
import com.yuemo.ai.chat.domain.model.session.event.StepStarted;
import com.yuemo.ai.chat.domain.model.session.event.TextEnded;
import com.yuemo.ai.chat.domain.model.session.event.ToolFailed;
import com.yuemo.ai.chat.domain.model.session.event.ToolResult;
import com.yuemo.ai.chat.domain.model.session.event.ToolStarted;
import com.yuemo.ai.chat.domain.model.session.event.ToolSuccess;
import com.yuemo.ai.chat.domain.model.session.event.ToolTruncated;
import com.yuemo.ai.chat.domain.model.session.event.TurnEnded;
import com.yuemo.ai.chat.domain.model.session.event.TurnFailed;
import com.yuemo.ai.chat.domain.model.session.event.TurnStarted;
import com.yuemo.ai.chat.domain.model.session.identity.AssistantMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.ReasoningId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.message.AssistantContent;
import com.yuemo.ai.chat.domain.model.session.message.AssistantMessage;
import com.yuemo.ai.chat.domain.model.session.message.AssistantReasoning;
import com.yuemo.ai.chat.domain.model.session.message.AssistantText;
import com.yuemo.ai.chat.domain.model.session.message.AssistantTool;
import com.yuemo.ai.chat.domain.model.session.message.CompactionMessage;
import com.yuemo.ai.chat.domain.model.session.message.TurnPage;
import com.yuemo.ai.chat.domain.model.session.message.UserMessage;
import com.yuemo.ai.chat.domain.model.session.usage.FinishReason;
import com.yuemo.ai.chat.domain.model.session.message.SessionMessage;
import com.yuemo.ai.chat.domain.model.session.message.ToolStateCompleted;
import com.yuemo.ai.chat.domain.model.session.message.ToolStateError;
import com.yuemo.ai.chat.domain.model.session.message.ToolStateRunning;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.session.usage.Cost;
import com.yuemo.ai.chat.domain.model.session.usage.TokenUsage;

/**
 * 会话事件投影器 —— 从 durable 事件流投影成 SessionMessage 列表（前端视图）。
 * <p>
 * <b>角色定位</b>：SessionProjector 是<b>前端视图</b>（CQRS Q 侧读模型），保留完整历史不截断。所有
 * CompactionEnded 事件仅追加为 CompactionMessage，不删除历史消息。截断逻辑由 ChatContext.MessageStore（LLM
 * 视图）负责处理。事件流是 SSOT（唯一事实源），本视图与 LLM 视图通过 EventBus.SyncSubscriber 同步更新。
 * </p>
 * <p>
 * <b>分层定位</b>：本类位于 application 层的 query（读模型）子包，依赖 domain 事件类型与值对象，属于 CQRS 的 Q
 * 侧——不参与写聚合根不变量维护，仅做事件流 → 前端视图的投影。domain 层不感知本类。
 * </p>
 * <p>
 * 支持两种使用模式：
 * </p>
 * <ul>
 * <li><b>无状态全量模式</b>：{@link #project(List)} 重置状态后全量投影，返回消息列表副本</li>
 * <li><b>有状态增量模式</b>：{@link #projectIncremental(List)} 增量投影 + {@link #messages()} 获取结果，
 * 用于 per-session 缓存场景避免全量重放</li>
 * </ul>
 * <p>
 * 线程安全：所有公共方法用 {@link ReentrantLock} 保护，支持 buildContext（chatStream 虚拟线程）与
 * listTurns（HTTP 线程）并发访问同一 per-session 实例。
 * </p>
 * <p>
 * 选 {@link ReentrantLock} 而非 {@code synchronized}：本投影器作为 EventBus 同步订阅者，运行在
 * chat-stream 虚拟线程上；{@code synchronized} 在持锁阻塞时会 <b>pin</b> 虚拟线程到载体线程，
 * {@link ReentrantLock} 不触发 pinning。
 * </p>
 * <p>
 * turn=message 模型：一次用户输入 = 一个 turn = 一条 AssistantMessage。TurnStarted 创建 turn 级
 * builder，turn 内所有 step 的 content/cost/tokens 累积到同一 builder；StepEnded 累加 cost/tokens
 * 但不 finalize；TurnEnded/TurnFailed 才 finalize 为一条 AssistantMessage。step 事件携带 turnId 归属。
 * </p>
 * <p>
 * 投影规则：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     Prompted["Prompted"] --> UM["UserMessage"]
 *     TurnStarted["TurnStarted"] --> TB["TurnBuilder（创建）"]
 *     StepStarted["StepStarted"] --> Map1["assistantID→turnID 映射"]
 *     TextEnded["TextEnded"] --> TB
 *     ReasoningStarted["ReasoningStarted"] --> Map2["reasoningId→assistantId 映射"]
 *     ReasoningEnded["ReasoningEnded"] --> TB
 *     ToolStarted["ToolStarted"] --> TB
 *     ToolSuccess["ToolSuccess"] --> TB
 *     ToolFailed["ToolFailed"] --> TB
 *     StepEnded["StepEnded"] --> TB2["TurnBuilder（累加 cost/tokens，不 finalize）"]
 *     StepFailed["StepFailed"] --> TB
 *     TurnEnded["TurnEnded"] --> AM["AssistantMessage（finalize STOP）"]
 *     TurnFailed["TurnFailed"] --> AM2["AssistantMessage（finalize ERROR）"]
 *     CompactionEnded["CompactionEnded"] --> CM["CompactionMessage（不截断，仅追加）"]
 * ```
 * @formatter:on
 */
public final class SessionProjector {

	/**
	 * 投影器互斥锁。
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：详见类注释。
	 * </p>
	 */
	private final ReentrantLock lock = new ReentrantLock();

	/**
	 * per-session 投影器内部状态：未 finalize 的 turn builder（TurnStarted 创建，TurnEnded/TurnFailed
	 * finalize），按 turnId 索引
	 */
	private final Map<TurnId, AssistantMessageBuilder> turnBuilders = new LinkedHashMap<>();

	/**
	 * stepId -> turnId 映射（StepStarted 建立，step 内事件据此路由到对应 turn builder）
	 */
	private final Map<StepId, TurnId> stepToTurn = new HashMap<>();

	/**
	 * reasoningId -> stepId 映射（ReasoningStarted 建立，ReasoningEnded 通过 stepToTurn 二级路由）
	 */
	private final Map<ReasoningId, StepId> reasoningToStep = new HashMap<>();

	/** reasoningId -> startedAt 映射（ReasoningStarted 建立，ReasoningEnded 消费），用于持久化推理耗时 */
	private final Map<ReasoningId, Instant> reasoningStartedAt = new HashMap<>();

	/** 已完成的 SessionMessage 列表（TurnEnded/TurnFailed 后 finalize 追加） */
	private final List<SessionMessage> messages = new ArrayList<>();

	/**
	 * 与 {@link #messages} 并行的 seq 列表：每条 message 对应其 finalize 事件的 durable seq。
	 * <p>
	 * 用于 {@link #paginateTurns} 计算 turn 内最后一条消息的 seq（lastSeq），供前端 SSE 增量衔接。 非 durable 事件
	 * seq 记 0（此类事件不产出 message，理论上不存在于 messages 列表中）。
	 * </p>
	 * <p>
	 * ponytail: 当前未承担截断职责（SessionProjector 是前端视图不截断），仅用于 paginateTurns 的 lastSeq 计算。截断职责由
	 * ChatContext.MessageStore（LLM 视图）负责。
	 * </p>
	 */
	private final List<Long> messageSeqs = new ArrayList<>();

	/**
	 * 全量投影（无状态模式，向后兼容）。
	 * <p>
	 * 内部调用 {@link #reset()} + {@link #projectIncremental(List)}，返回消息列表副本。 适合一次性投影场景；
	 * per-session 缓存场景应直接使用 {@link #projectIncremental(List)} + {@link #messages()}。
	 * </p>
	 * @param envelopes durable 事件信封流（按时间顺序，携带 seq）
	 * @return 按事件顺序排列的 SessionMessage 列表（不可变副本）
	 */
	public List<SessionMessage> project(List<EventEnvelope> envelopes) {
		lock.lock();
		try {
			reset();
			projectIncremental(envelopes);
			return List.copyOf(messages);
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 增量投影（有状态模式）。
	 * <p>
	 * 处理增量事件，更新内部状态。不返回结果——调用方需另调 {@link #messages()} 获取当前消息列表。
	 * 线程安全（{@link ReentrantLock}）， 与 {@link #messages()}、{@link #reset()} 互斥。
	 * </p>
	 * @param envelopes 增量 durable 事件信封流（按时间顺序，携带 seq，接续上次投影之后的事件）
	 */
	public void projectIncremental(List<EventEnvelope> envelopes) {
		lock.lock();
		try {
			for (EventEnvelope envelope : envelopes) {
				SessionEvent event = envelope.data();
				long seq = envelope.seq() != null ? envelope.seq() : 0L;
				switch (event) {
					case Prompted p -> addMessage(toUserMessage(p), seq);
					case TurnStarted t -> {
						// turn=message 模型：TurnStarted 创建 turn 级 builder，累积 turn 内所有 step
						// 内容
						// 幂等防御：已存在 builder 则跳过（防御增量续传时事件重复回放）
						if (turnBuilders.containsKey(t.turnId())) {
							break;
						}
						turnBuilders.put(t.turnId(), new AssistantMessageBuilder(t.turnId(), t.assistantMessageId(),
								t.timestamp(), t.agent(), t.model()));
					}
					case StepStarted s -> {
						// 建立 step->turn 映射，使本 step 内的事件路由到对应 turn builder。
						// 兜底：若 TurnStarted 未到达（异常场景），用 step 的 agent/model 创建 turn builder
						stepToTurn.put(s.stepId(), s.turnId());
						if (!turnBuilders.containsKey(s.turnId())) {
							turnBuilders.put(s.turnId(),
									new AssistantMessageBuilder(s.turnId(), null, s.timestamp(), s.agent(), s.model()));
						}
					}
					case TextEnded t ->
						updateTurnBuilder(t.stepId(), b -> b.addContent(new AssistantText(t.textId(), t.text())));
					case ReasoningStarted r -> {
						reasoningToStep.put(r.reasoningId(), r.stepId());
						reasoningStartedAt.put(r.reasoningId(), r.timestamp());
					}
					case ReasoningEnded r -> {
						StepId stepId = reasoningToStep.remove(r.reasoningId());
						Instant startedAt = reasoningStartedAt.remove(r.reasoningId());
						if (stepId != null) {
							updateTurnBuilder(stepId, b -> b.addContent(
									new AssistantReasoning(r.reasoningId(), r.text(), startedAt, r.timestamp())));
						}
					}
					// 音频事件（AudioEnded/AudioFailed）不再投影到 AssistantMessage：音频播放由独立音频事件流
					// 驱动（见设计文档 七），与 turn/step/session 生命周期解耦，避免 turn 结束后事件被丢弃。
					case ToolStarted ts -> updateTurnBuilder(ts.stepId(), b -> b.addTool(ts));
					case ToolSuccess ts -> updateTurnBuilder(ts.stepId(), b -> b.completeTool(ts));
					case ToolFailed tf -> updateTurnBuilder(tf.stepId(), b -> b.failTool(tf));
					case ToolTruncated tt -> updateTurnBuilder(tt.stepId(), b -> b.addTruncatedTool(tt));
					case StepEnded se -> updateTurnBuilder(se.stepId(), b -> b.accumulateStep(se));
					case StepFailed sf -> {
						// turn=message 模型：StepFailed 仅记录 step 失败，turn 是否终结由 TurnFailed
						// 决定。
						// 当前不存储 step 错误信息（避免与 TurnFailed 携带的 error 冲突），具体错误通过 step
						// 事件流已被前端读取。ponytail: 如未来需在 turn 终结前展示 step 错误，可在此扩展
						// builder.markError()。
					}
					case TurnEnded t -> {
						AssistantMessageBuilder b = turnBuilders.remove(t.turnId());
						if (b == null) {
							// 兜底：TurnStarted 未到达（异常场景），创建空 builder
							b = new AssistantMessageBuilder(t.turnId(), null, t.timestamp(), null, null);
						}
						// 治本-1：turn 终结前强制降级所有 running 工具为 error，避免持久化 running 状态
						// 触发场景：subagent 中途崩溃、turn 异常终结导致 ToolSuccess/ToolFailed 未到达
						b.truncateRunningTools();
						addMessage(b.buildTurn(t), seq);
					}
					case TurnFailed t -> {
						AssistantMessageBuilder b = turnBuilders.remove(t.turnId());
						if (b == null) {
							// 兜底：TurnStarted 未到达（启动失败场景），创建空 builder 表达错误态
							b = new AssistantMessageBuilder(t.turnId(), null, t.timestamp(), null, null);
						}
						// 治本-1：turn 终结前强制降级所有 running 工具为 error
						b.truncateRunningTools();
						// 治本-2：与前端 SSE 路径行为对齐——空 builder 不持久化空 AssistantMessage。
						// turn 失败错误仅通过 banner 展示，避免历史对话中段插入"空内容 + 错误条"消息。
						if (b.hasContent()) {
							addMessage(b.buildError(t), seq);
						}
					}
					case CompactionEnded c -> addMessage(toCompactionMessage(c), seq);
					case CompactionFailed c -> {
						// 压缩失败：不投影为消息（与前端 SSE 路径行为一致）。
						// ponytail: CompactionFailed 仅用于闭合事件流语义（与 CompactionStarted 配对），
						// 前端通过 errorCode 做差异化提示，不在历史对话中插入"压缩失败"消息气泡。
					}
					default -> { /* 其他事件不影响 message 投影 */
					}
				}
			}
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 通过 stepId 反查 turnId，对 turnBuilder 执行操作（不存在则忽略）。
	 * <p>
	 * step
	 * 内事件（TextEnded/ReasoningEnded/ToolStarted/ToolSuccess/ToolFailed/StepEnded）的路由统一入口。
	 * 反查失败（StepStarted 未到达）静默忽略，保证投影器健壮性。
	 * </p>
	 */
	private void updateTurnBuilder(StepId stepId, Consumer<AssistantMessageBuilder> action) {
		TurnId turnId = stepToTurn.get(stepId);
		if (turnId == null) {
			return;
		}
		AssistantMessageBuilder b = turnBuilders.get(turnId);
		if (b != null) {
			action.accept(b);
		}
	}

	/**
	 * 追加一条已 finalize 的 message，同步记录其 seq。
	 */
	private void addMessage(SessionMessage message, long seq) {
		messages.add(message);
		messageSeqs.add(seq);
	}

	/**
	 * 将 CompactionEnded 事件转换为 CompactionMessage（仅追加，不截断）。
	 * <p>
	 * SessionProjector 是<b>前端视图</b>，保留完整历史。所有 CompactionEnded 事件仅追加为
	 * CompactionMessage，历史消息不删除。截断/重组逻辑由 ChatContext.MessageStore（LLM 视图）负责。
	 * </p>
	 * <p>
	 * ponytail: 简化方案——前端视图按事件流顺序完整保留所有消息（含多次压缩产生的 CompactionMessage）， 前端 UI
	 * 可根据消息类型自行渲染。天花板：长期运行会话消息列表持续增长，本地 AI Agent 场景 单会话消息量有限，可接受；若未来需要前端分页加载，由
	 * paginateTurns 游标分页解决。
	 * </p>
	 */
	private static CompactionMessage toCompactionMessage(CompactionEnded c) {
		return new CompactionMessage(c.compactionId(), c.turnId(), c.timestamp(), c.reason(), c.text(),
				c.tailStartSeq());
	}

	/**
	 * 返回当前已投影的消息列表副本。
	 * <p>
	 * 返回不可变副本，避免调用方修改内部状态。 每次调用创建新列表，开销 O(n)，适合查询场景。
	 * </p>
	 * @return 按事件顺序排列的 SessionMessage 列表（不可变副本）
	 */
	public List<SessionMessage> messages() {
		lock.lock();
		try {
			return List.copyOf(messages);
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 兜底终结未收到 TurnEnded/TurnFailed 事件的孤立 turn。
	 * <p>
	 * 触发场景：进程 kill/OOM 导致 chatStream 虚拟线程中断，completion 回调未执行， TurnFailed
	 * 事件未产出，AssistantMessage 停留在 {@link #turnBuilders} 无法进入 {@link #messages}。 listTurns
	 * 调用前由 {@code SessionRuntime.paginateTurns} 触发兜底，确保前端能看到这些 turn 的部分内容。
	 * </p>
	 * <p>
	 * 条件：session 非 busy（chatStream 已死）。busy 时跳过（chatStream 可能还在进行中，未终结是正常的）。
	 * </p>
	 * <p>
	 * 与 {@link TurnFailed} 事件处理逻辑一致：{@code truncateRunningTools} 降级 running 工具 +
	 * {@code hasContent} 过滤空 builder + {@code buildError} 构造错误态 AssistantMessage。
	 * </p>
	 * <p>
	 * 幂等：兜底后 {@link #turnBuilders} 清空，重复调用无副作用。
	 * </p>
	 * <p>
	 * ponytail: 内存兜底，不持久化到 jsonl——重建 projector 后需重新兜底。天花板：若需要 jsonl 也有完整记录，
	 * 需补充进程级 @PreDestroy 推送 TurnFailed。
	 * </p>
	 * @param sessionId 会话 ID（构造兜底 TurnFailed 事件用，TurnFailed 校验 sessionId 非空）
	 * @param sessionBusy session 当前是否处于 busy 状态（chatStream 进行中）
	 */
	public void finalizeOrphanTurns(SessionId sessionId, boolean sessionBusy) {
		if (sessionBusy || turnBuilders.isEmpty()) {
			return;
		}
		lock.lock();
		try {
			if (turnBuilders.isEmpty()) {
				return;
			}
			Instant now = Instant.now();
			ErrorInfo error = ErrorInfo.from(AppError.TURN_TRUNCATED_BY_INCOMPLETE);
			for (Map.Entry<TurnId, AssistantMessageBuilder> entry : turnBuilders.entrySet()) {
				AssistantMessageBuilder b = entry.getValue();
				// 与 TurnFailed 处理一致：空内容不持久化空 AssistantMessage
				if (!b.hasContent()) {
					continue;
				}
				b.truncateRunningTools();
				// 构造兜底 TurnFailed 事件用于 buildError（parentInfo 不参与 buildError，传 null）
				TurnFailed orphan = new TurnFailed(sessionId, entry.getKey(), error, now, null);
				addMessage(b.buildError(orphan), 0L);
			}
			turnBuilders.clear();
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 按 turn 分页查询已投影的消息列表（向上翻页游标语义）。
	 * <p>
	 * turn=message 模型下按 turn 聚合：同 turnId 的所有 SessionMessage 归为一个 {@link TurnPage.Turn}。
	 * 聚合规则：
	 * </p>
	 * <ul>
	 * <li>所有 SessionMessage 子类通过 {@link SessionMessage#turnId()} 返回归属的 turnId</li>
	 * <li>{@link UserMessage#turnId()}：来自 {@link Prompted#turnId()}（由
	 * Session.appendUserMessage 从 currentTurnId 填充）</li>
	 * <li>{@link AssistantMessage#turnId()}：来自 {@link TurnStarted#turnId()}（独立生成）</li>
	 * <li>{@link CompactionMessage#turnId()}：自动压缩=当前 turnId，手动压缩=独立生成的 turnId</li>
	 * </ul>
	 * <p>
	 * 一个 turn 通常含 1 条 UserMessage + 1 条 AssistantMessage + 0~N 条 CompactionMessage。
	 * 手动压缩作为独立 turn 时只有 1 条 CompactionMessage。
	 * </p>
	 *
	 * <p>
	 * 分页规则（与 {@link #paginate} 对齐，保持游标语义一致）：
	 * </p>
	 * <ul>
	 * <li><b>游标定位</b>：before 非空时，找到 before 在 turn 列表中的下标 idx，取 subList(0, idx) （before
	 * 之前的更早 turn）；before 未命中或为空时取全部</li>
	 * <li><b>limit 收敛</b>：limit &lt;= 0 回退
	 * {@link TurnPaginationConstants#DEFAULT_TURN_LIMIT}； 超出
	 * {@link TurnPaginationConstants#MAX_TURN_LIMIT} 收敛至上限</li>
	 * <li><b>取末尾 N 条</b>：filtered 长度 &gt; effectiveLimit 时取末尾 effectiveLimit 条，否则取全部</li>
	 * <li><b>nextCursor</b>：当前页首条 turn 的 turnId（用于下次查询的 before 游标）；page 为空返回 null</li>
	 * <li><b>lastSeq</b>：turn 内最后一条消息的 durable seq（按 messages 遍历顺序取最大值， 用于前端 SSE
	 * 增量衔接）</li>
	 * </ul>
	 * @param before 游标 turnId（不含），null 表示从头取
	 * @param limit 分页大小，&lt;= 0 用默认值
	 * @return 按 turn 聚合的分页结果（turns 按 lastSeq 升序，不可变副本）
	 */
	public TurnPage paginateTurns(TurnId before, int limit) {
		// 走重载版本，传 {@link TurnPaginationConstants} 的代码内兜底默认值——domain 层 POJO 无配置端口注入，
		// 当调用方未提供运行时配置（如 domain 层自检、application 层 configPort 为 null）时回退到此值
		return paginateTurns(before, limit, TurnPaginationConstants.DEFAULT_TURN_LIMIT,
				TurnPaginationConstants.MAX_TURN_LIMIT);
	}

	/**
	 * 按 turn 分页查询（重载版本，允许调用方传入运行时 defaultLimit/maxLimit）。
	 * <p>
	 * 调用方（application 层）注入 {@code BusinessConfigPort} 后可读取 {@code chat.turn} 段传入； 为 null
	 * 时由原方法 {@link #paginateTurns(TurnId, int)} 兜底回退到 {@link TurnPaginationConstants} 常量。
	 * </p>
	 * @param before 游标 turnId（不含），null 表示从头取
	 * @param limit 分页大小，&lt;= 0 用 defaultLimit
	 * @param defaultLimit 默认分页大小（limit &lt;= 0 时回退到此值）
	 * @param maxLimit 允许的最大分页大小上限，防止客户端请求过大页（limit 超出时收敛到此值）
	 * @return 按 turn 聚合的分页结果（turns 按 lastSeq 升序，不可变副本）
	 */
	public TurnPage paginateTurns(TurnId before, int limit, int defaultLimit, int maxLimit) {
		lock.lock();
		try {
			// 按 turnId 聚合（LinkedHashMap 保持 turn 创建顺序，与 lastSeq 升序一致）
			Map<TurnId, TurnAggregator> turnMap = new LinkedHashMap<>();
			for (int i = 0; i < messages.size(); i++) {
				SessionMessage msg = messages.get(i);
				long seq = messageSeqs.get(i);
				TurnId turnId = turnIdOf(msg);
				if (turnId == null) {
					continue; // 不属于任何 turn 的消息（理论上不存在，SessionMessage 只有 3 种变体均有 turnId）
				}
				TurnAggregator agg = turnMap.computeIfAbsent(turnId, TurnAggregator::new);
				if (msg instanceof UserMessage um) {
					agg.user = um;
				}
				else if (msg instanceof AssistantMessage am) {
					agg.assistant = am;
				}
				else if (msg instanceof CompactionMessage cm) {
					agg.compaction.add(cm);
				}
				// messages 按事件顺序遍历，seq 严格递增（turn 内消息均为 durable），直接赋值即为最大 seq
				agg.lastSeq = seq;
			}

			List<TurnAggregator> turns = new ArrayList<>(turnMap.values());
			// 会话内 turn 总数（在游标过滤前计算，不受分页影响，供前端导航栏填充骨架）
			long totalTurnCount = turns.size();

			// 游标定位：before 之前的更早 turn（before 自身及其之后不返回）
			if (before != null) {
				int idx = -1;
				for (int i = 0; i < turns.size(); i++) {
					if (before.equals(turns.get(i).turnId)) {
						idx = i;
						break;
					}
				}
				if (idx >= 0) {
					turns = turns.subList(0, idx);
				}
			}

			// limit 收敛：<=0 回退 defaultLimit，超出收敛至 maxLimit（参数由调用方传入，支持运行时从配置读取）
			int effectiveLimit = (limit <= 0) ? defaultLimit : Math.min(limit, maxLimit);

			// 取末尾 N 条：turns 是 ArrayList（subList 视图或原列表），只读不修改，安全
			List<TurnAggregator> page = turns.size() > effectiveLimit
					? turns.subList(turns.size() - effectiveLimit, turns.size()) : turns;

			TurnId nextCursor = page.isEmpty() ? null : page.get(0).turnId;
			List<TurnPage.Turn> result = page.stream().map(TurnAggregator::toTurn).toList();
			return new TurnPage(result, nextCursor, totalTurnCount);
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 反查消息所属的 turnId。
	 * <p>
	 * 所有 SessionMessage 子类都实现了 {@code turnId()} 方法（接口契约），直接返回。 不需要按类型分流。
	 * </p>
	 */
	private static TurnId turnIdOf(SessionMessage msg) {
		return msg.turnId();
	}

	/**
	 * 重置内部状态（清空所有 builder 和已投影消息）。
	 * <p>
	 * 用于全量重投影场景（如 {@link #project(List)} 内部），或 per-session 缓存失效时强制刷新。
	 * </p>
	 */
	public void reset() {
		lock.lock();
		try {
			turnBuilders.clear();
			stepToTurn.clear();
			reasoningToStep.clear();
			reasoningStartedAt.clear();
			messages.clear();
			messageSeqs.clear();
		}
		finally {
			lock.unlock();
		}
	}

	private static UserMessage toUserMessage(Prompted p) {
		return new UserMessage(p.promptMessageId(), p.turnId(), p.timestamp(), p.prompt(), null, null, p.media());
	}

	// ============ 内部 Builder ============

	/**
	 * Turn 聚合器（{@link #paginateTurns} 内部用）。
	 * <p>
	 * 按 turnId 聚合 turn 内的所有消息：user（UserMessage）、assistant（AssistantMessage）、 compaction
	 * （CompactionMessage 列表）。lastSeq 取 turn 内最后一条消息的 durable seq。 可变对象，聚合完成后通过
	 * {@link #toTurn()} 转为不可变 {@link TurnPage.Turn}。
	 * </p>
	 */
	private static final class TurnAggregator {

		final TurnId turnId;

		UserMessage user;

		AssistantMessage assistant;

		final List<CompactionMessage> compaction = new ArrayList<>();

		long lastSeq;

		TurnAggregator(TurnId turnId) {
			this.turnId = turnId;
		}

		TurnPage.Turn toTurn() {
			return new TurnPage.Turn(turnId, user, assistant, compaction, lastSeq);
		}

	}

	/**
	 * AssistantMessage 构建器（turn 级）。
	 * <p>
	 * turn=message 模型：一个 turn = 一条 AssistantMessage。TurnStarted 时创建 builder，累积 turn 内所有
	 * step 的 content/cost/tokens；StepEnded 累加 cost/tokens（不
	 * finalize）；TurnEnded/TurnFailed 才 finalize。cumulative cost/tokens 用
	 * {@link Cost#add(Cost)} / {@link TokenUsage#add(TokenUsage)} 求和。
	 * </p>
	 * <p>
	 * turnId 与 assistantMessageId 解耦：turnId 是 turn 的标识（builder 在 turnBuilders Map 中的 key，
	 * TurnEnded/TurnFailed 据此查找 builder）；assistantMessageId 是产出的 AssistantMessage 的消息 ID
	 * （由 TurnStarted 事件携带，finalize 时填入 AssistantMessage.id）。兜底场景（TurnStarted 未到达）
	 * assistantMessageId 为 null，finalize 时 AssistantMessage.id 也为 null（不再用 turnId 伪充， 因
	 * TurnId/AssistantMessageId 前缀不同无法互转）。
	 * </p>
	 */
	private static final class AssistantMessageBuilder {

		/** turnId（builder 在 turnBuilders Map 中的 key） */
		private final TurnId turnId;

		/** 产出的 AssistantMessage 的消息 ID（来自 TurnStarted.assistantMessageId，兜底为 null） */
		private final AssistantMessageId assistantMessageId;

		private final Instant createdAt;

		private final String agent;

		private final ModelSelector model;

		private final List<AssistantContent> content = new ArrayList<>();

		/** 累积的 cost（多 step 求和），null 表示尚无 StepEnded */
		private Cost accumulatedCost;

		/** 累积的 tokens（多 step 求和），null 表示尚无 StepEnded */
		private TokenUsage accumulatedTokens;

		/** 最后一次 StepEnded 的 finish（取最后一个 step 的结束原因） */
		private FinishReason lastFinish;

		AssistantMessageBuilder(TurnId turnId, AssistantMessageId assistantMessageId, Instant createdAt, String agent,
				ModelSelector model) {
			this.turnId = turnId;
			this.assistantMessageId = assistantMessageId;
			this.createdAt = createdAt;
			this.agent = agent;
			this.model = model;
		}

		void addContent(AssistantContent part) {
			content.add(part);
		}

		void addTool(ToolStarted ts) {
			content.add(new AssistantTool(ts.callId().value(), ts.tool(), ts.provider(), ts.input(),
					new ToolStateRunning(null, List.of()), ts.timestamp(), ts.timestamp(), null, null));
		}

		void completeTool(ToolSuccess ts) {
			int idx = findToolIndex(ts.callId().value());
			if (idx >= 0) {
				AssistantTool old = (AssistantTool) content.get(idx);
				ToolResult result = ts.result();
				content.set(idx,
						new AssistantTool(old.id(), old.name(), old.provider(), old.input(),
								new ToolStateCompleted(result.content(), result.outputPaths(), result.structured()),
								old.createdAt(), old.ranAt(), ts.timestamp(), old.prunedAt()));
			}
		}

		void failTool(ToolFailed tf) {
			int idx = findToolIndex(tf.callId().value());
			if (idx >= 0) {
				AssistantTool old = (AssistantTool) content.get(idx);
				content.set(idx,
						new AssistantTool(old.id(), old.name(), old.provider(), old.input(),
								new ToolStateError(List.of(), null, tf.error()), old.createdAt(), old.ranAt(),
								tf.timestamp(), old.prunedAt()));
			}
		}

		/**
		 * 添加被 LLM 输出截断的 tool call（直接以 error 状态创建）。
		 * <p>
		 * 与 {@link #failTool} 的区别：failTool 是把已存在的 running 态工具更新为 error； 本方法是工具从未执行（无
		 * ToolStarted 事件，content 中无对应工具），直接以 error 态创建 {@link AssistantTool}。错误码为
		 * {@link ToolResultCode#LLM_OUTPUT_TRUNCATED}， message 用事件携带的
		 * {@code reasonDesc}（面向用户的中文描述），前端直接展示。
		 * </p>
		 * <p>
		 * input 用空 Map——ToolTruncated.arguments 是可能不完整的 JSON 片段，无法可靠解析为 Map。
		 * </p>
		 */
		void addTruncatedTool(ToolTruncated tt) {
			content.add(new AssistantTool(tt.callId().value(), tt.toolName(), null, Map.of(),
					new ToolStateError(List.of(), null,
							new ErrorInfo(tt.reasonDesc(), ToolResultCode.LLM_OUTPUT_TRUNCATED.code(), null,
									ToolResultCode.LLM_OUTPUT_TRUNCATED.retryable())),
					tt.timestamp(), null, tt.timestamp(), null));
		}

		/**
		 * 累积 step 的 cost/tokens/finish（不 finalize）。
		 * <p>
		 * cost/tokens 跨 step 求和（{@link Cost#add} / {@link TokenUsage#add}）；finish 取最后一次
		 * StepEnded 的值。
		 * </p>
		 */
		void accumulateStep(StepEnded se) {
			if (se.cost() != null) {
				accumulatedCost = accumulatedCost == null ? se.cost() : accumulatedCost.add(se.cost());
			}
			if (se.tokens() != null) {
				accumulatedTokens = accumulatedTokens == null ? se.tokens() : accumulatedTokens.add(se.tokens());
			}
			lastFinish = se.finish();
		}

		/**
		 * 治本-1：turn 终结前强制降级所有 running 工具为 error 态。
		 * <p>
		 * 触发场景：subagent 中途崩溃、turn 异常终结导致 ToolSuccess/ToolFailed 事件未到达。 持久化 running
		 * 状态的工具会让前端渲染出永久转圈的气泡，且 ToolBlock.vue stateMeta switch 无 default 分支会引发崩溃。
		 * </p>
		 * <p>
		 * ponytail: 简化方案——统一用错误码 {@link ToolResultCode#TRUNCATED_BY_TURN_END} 标识被截断的工具，
		 * 不区分具体原因 （subagent 崩溃/turn 异常/网络中断）。天花板：若未来需要按场景差异化提示， 可扩展为接收错误码参数。
		 * </p>
		 */
		void truncateRunningTools() {
			for (int i = 0; i < content.size(); i++) {
				if (content.get(i) instanceof AssistantTool at && at.state() instanceof ToolStateRunning) {
					content.set(i,
							new AssistantTool(at.id(), at.name(), at.provider(), at.input(),
									new ToolStateError(List.of(), null,
											ErrorInfo.from(ToolResultCode.TRUNCATED_BY_TURN_END)),
									at.createdAt(), at.ranAt(), at.completedAt(), at.prunedAt()));
				}
			}
		}

		/**
		 * 治本-2：检查 builder 是否有实质内容（content 非空）。
		 * <p>
		 * TurnFailed 时调用，空 builder 不持久化空 AssistantMessage。 turn 失败错误仅通过 banner
		 * 展示，避免历史对话中段插入"空内容 + 错误条"消息。
		 * </p>
		 */
		boolean hasContent() {
			return !content.isEmpty();
		}

		/** finalize：TurnEnded 时构建成功态 AssistantMessage（finish 取最后 step 的，无 step 时 STOP） */
		AssistantMessage buildTurn(TurnEnded t) {
			// assistantMessageId 为 null 时（TurnStarted 未到达的异常场景）直接传 null，
			// 不再用 turnId 伪充（TurnId/AssistantMessageId 前缀不同无法互转）
			// endReason 由 TurnEnded.endReason 投影：始终携带 code（正常结束为 "normal"），
			// 供前端历史重放判断"继续"按钮（step_limit_reached/output_truncated）
			String endReason = t.endReason() != null ? t.endReason().code() : TurnEndReason.NORMAL.code();
			return new AssistantMessage(assistantMessageId, turnId, createdAt, t.timestamp(), agent, model,
					List.copyOf(content), lastFinish != null ? lastFinish : FinishReason.STOP, accumulatedCost,
					accumulatedTokens, null, endReason);
		}

		/** finalize：TurnFailed 时构建错误态 AssistantMessage（finish=ERROR，携带 turn 错误） */
		AssistantMessage buildError(TurnFailed t) {
			// TurnFailed 是异常终结，不标记可控终结原因（step 上限/输出截断/用户取消属于 TurnEnded 的语义）
			return new AssistantMessage(assistantMessageId, turnId, createdAt, t.timestamp(), agent, model,
					List.copyOf(content), FinishReason.ERROR, accumulatedCost, accumulatedTokens, t.error(), null);
		}

		private int findToolIndex(String callId) {
			for (int i = 0; i < content.size(); i++) {
				if (content.get(i) instanceof AssistantTool at && at.id().equals(callId)) {
					return i;
				}
			}
			return -1;
		}

	}

}
