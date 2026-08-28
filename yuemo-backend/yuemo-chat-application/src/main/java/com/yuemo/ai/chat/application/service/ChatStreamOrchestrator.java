package com.yuemo.ai.chat.application.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;

import com.yuemo.ai.chat.application.command.AdmitPromptCommand;
import com.yuemo.ai.chat.application.content.ContentReloadCoordinator;
import com.yuemo.ai.chat.application.event.EventBus;
import com.yuemo.ai.chat.application.media.MediaAttachmentNormalizer;
import com.yuemo.ai.chat.application.query.SessionProjector;
import com.yuemo.ai.chat.application.stream.OrchestratorStreamCallbacks;
import com.yuemo.ai.chat.application.stream.TtsTextProcessor;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.ChangedSection;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextSnapshot;
import com.yuemo.ai.chat.domain.model.chatcontext.RequestRuntime;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.chatcontext.TurnToolWhitelistHolder;
import com.yuemo.ai.chat.domain.model.session.AgentSnapshot;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.ToolPermissions;
import com.yuemo.ai.chat.domain.model.session.event.ContextUpdated;
import com.yuemo.ai.chat.domain.model.session.event.Prompted;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.TurnStarted;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.usage.SessionUsage;
import com.yuemo.ai.chat.domain.model.session.usage.UsageSnapshot;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.executor.AgentExecutor;
import com.yuemo.ai.chat.domain.port.gateway.AgentResolver;
import com.yuemo.ai.chat.domain.port.gateway.AgentStreamGateway;
import com.yuemo.ai.chat.domain.port.gateway.ChatContextAssembler;
import com.yuemo.ai.chat.domain.port.gateway.ChatContextInitializer;
import com.yuemo.ai.chat.domain.port.gateway.ChatStreamHandle;
import com.yuemo.ai.chat.domain.port.gateway.PermissionConfigProvider;
import com.yuemo.ai.chat.domain.port.gateway.ToolReachabilityPort;
import com.yuemo.ai.chat.domain.port.gateway.TtsRequester;
import com.yuemo.ai.chat.domain.port.gateway.TtsRequesterFactory;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicy;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicyFactory;
import com.yuemo.ai.chat.domain.port.permission.PermissionAskPort;
import com.yuemo.ai.chat.domain.port.question.UserQuestionAskPort;
import com.yuemo.ai.chat.domain.port.registry.ModelRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;
import com.yuemo.ai.chat.domain.port.repository.TodoRepository;
import com.yuemo.ai.chat.domain.port.snapshot.FileSnapshotPort;
import com.yuemo.ai.chat.domain.port.store.EventStore;
import com.yuemo.ai.chat.domain.service.PermissionService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import tools.jackson.databind.ObjectMapper;

/**
 * chatStream 编排器 —— 把原散落在 SessionApplicationService 中的 chatStream 启动链路收敛为单一职责对象。
 * <p>
 * 负责：promote（产出 Prompted） -> 异步触发 LLM 调用 -> 订阅事件流 -> 通过 EventBus 发布事件 -> turn 结束释放
 * busy。 不负责：并发控制（CAS busy 由调用方 {@link SessionApplicationService#admitPrompt} 完成）、ChatContext 初始化
 * （由 {@link ChatContextInitializer} 完成，本类仅触发首次 turn 时的初始化）。
 * </p>
 * <p>
 * 核心机制：
 * </p>
 * <ul>
 * <li><b>异步启动</b>：subscribeOn 虚拟线程调度器，admitPrompt 立即返回</li>
 * <li><b>promote 阶段</b>：doStart 开头调用 appendUserMessage 产出 Prompted 事件，对齐 opencode 真两段式</li>
 * <li><b>turn 级 ChatContext</b>：每个 turn 由 {@link #assembleTurnCache} 调 contextAssembler.initialize 重建 + 注册同步订阅者 + 回放历史事件；turn 结束时 endTurnCache 清理并注销订阅者。MessageStore 已通过同步订阅收到 Prompted，messages() 已包含当前用户输入</li>
 * <li><b>turn 级 SessionUsage</b>：每个 turn 由 initializer.initializeSessionUsage 重建 + 注册为 EventBus 同步订阅者；SessionUsage 已通过同步订阅收到 StepEnded 实时累加 token 与费用</li>
 * <li><b>AgentSnapshot 驱动</b>：turn 启动时从 AgentDefinition 构造 AgentSnapshot 注入 Session.startTurn，驱动 step 数上限检查（Turn.startStep）与 TTS 编排配置（OrchestratorStreamCallbacks 据此创建 TtsTriggerPolicy/TtsRequester）</li>
 * <li><b>统一回调契约</b>：构造 per-turn {@link OrchestratorStreamCallbacks}（实现 {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks}），传给 gateway。gateway 内部所有"会改聚合状态"的事件源（step / tool 边界）经 callbacks 回调 Session 聚合根产出事件后批量推送；chunk 级流式事件（TextDelta/ReasoningDelta 等）与压缩事件由 infra 层 advisor 直接调 eventBus.publish 推送（迁移期，阶段 5 改为经 callbacks.onTextDelta 推送）。EventBus 内部完成落盘 + SSE + 通知 SyncSubscriber（MessageStore/SessionProjector/SessionUsage），三者天然一致。</li>
 * <li><b>turn 边界事件</b>：turn 状态机（TurnStarted/Ended/Failed 派生 + turnFailed 标记）下沉到 Session.startTurn/failStep/endTurn/failTurn，编排器仅负责拉取事件批量推送（turn=message 模型，一次回复 = 一个 turn = 一条 AssistantMessage）</li>
 * <li><b>step 上限终结</b>：达到上限时 Turn.startStep 仍创建收尾 Step 并置 endReason=STEP_LIMIT_REACHED，
 * 由 advisor 设置 tool_choice=none 让 LLM 输出最终文本，turn 以 TurnEnded(STEP_LIMIT_REACHED) 可控终结
 * （不再抛异常）</li>
 * <li><b>流结束</b>：ChatStreamHandle.completion().whenComplete 拉取 Session 产出的 turn 终结事件批量推送 + 持久化 usage 快照到 meta.json + 释放 busy</li>
 * </ul>
 * <p>
 * 启动流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant APP as SessionApplicationService
 *     participant ORC as ChatStreamOrchestrator
 *     participant SESS as Session
 *     participant GW as AgentStreamGateway
 *     participant CB as OrchestratorStreamCallbacks
 *     participant ES as EventBus
 *     participant RT as SessionRuntimeEntry
 *     participant SU as SessionUsage
 *
 *     APP->>ORC: start(sessionId, session, command, messageId, workspace, runtime, ...)
 *     Note over ORC: 异步 doStart（在 chat-stream-N 虚拟线程上）
 *     ORC->>ORC: assembleTurnCache(...) 每 turn 重建 turn 级容器
 *     Note over ORC: contextAssembler.initialize 创建 ChatContext<br/>chatContextInitializer 注册同步订阅+回放历史<br/>initializeSessionUsage 重建 SessionUsage
 *     ORC->>RT: beginTurnCache(turnCache)
 *     ORC->>ORC: 构造 AgentSnapshot（从 AgentDefinition）
 *     ORC->>SESS: startTurn(messageId, agentSnapshot, modelSelector, null)
 *     Note over ORC: 缓存 turnId = session.currentTurnId()
 *     ORC->>SESS: appendUserMessage(messageId, prompt)
 *     ORC->>ES: publishBatch(TurnStarted + Prompted 事件)
 *     ORC->>ORC: 构造 TtsTriggerPolicy/TtsRequester + OrchestratorStreamCallbacks
 *     ORC->>GW: chatStream(callbacks)
 *     GW-->>ORC: ChatStreamHandle(completion, cancel)
 *     ORC->>RT: setHandle(handle)
 *
 *     Note over GW,ES: LLM 流式响应（chunk 实时推 + step/tool 边界经 callbacks 回调聚合根）
 *     loop 事件流
 *         GW->>CB: onStepStart/End/Fail | onToolStart/Success/Fail/Truncate
 *         CB->>SESS: startStep/endStep/... 直接返回事件
 *         CB->>ES: publish(event, sessionId) 单事件直推（无共享队列，无 pullEvents）
 *         Note over ES: 落盘 + SSE + 通知 SyncSubscriber<br/>StepEnded → SessionUsage 累加<br/>StepFailed → SESS.failStep 标记 turnFailed
 *         GW->>ES: publish(TextDelta/ReasoningDelta) chunk 级流式（不改聚合状态，迁移期）
 *     end
 *
 *     alt completion 正常完成
 *         GW->>ORC: handle.completion().complete(null)
 *         ORC->>SESS: endTurn() → TurnEnded 或 TurnFailed
 *         ORC->>ES: publish(TurnEnded 或 TurnFailed)
 *         ORC->>SU: snapshot() 产出不可变快照
 *         ORC->>Repo: withMetaLock(loadMeta + saveMeta(session, snapshot, workspace))
 *         ORC->>RT: removeHandle()
 *         ORC->>RT: releaseBusy()
 *     else completion 异常（其他错误）
 *         GW->>ORC: handle.completion().completeExceptionally(err)
 *         ORC->>SESS: failTurn(turnId, errorCode, errorMsg) → TurnFailed
 *         ORC->>ES: publish(TurnFailed 兜底)
 *         ORC->>SU: snapshot() + saveMeta
 *         ORC->>RT: removeHandle() + releaseBusy()
 *     end
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public final class ChatStreamOrchestrator {

	/**
	 * chatStream 专用虚拟线程调度器。
	 * <p>
	 * 独立命名（线程名前缀 {@code chat-stream-}），便于线程 dump 定位；不复用全局
	 * {@link Schedulers#boundedElastic()}，避免与其它阻塞任务相互干扰。 虚拟线程轻量，每个事件流任务独占一个线程。
	 * </p>
	 */
	private static final Scheduler CHAT_STREAM_SCHEDULER = Schedulers.fromExecutorService(
			Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("chat-stream-", 0).factory()),
			"chat-stream-scheduler");

	private final AgentStreamGateway agentStreamGateway;

	private final EventBus eventBus;

	private final ToolRegistry toolRegistry;

	private final SessionRepository sessionRepository;

	private final ChatContextAssembler contextAssembler;

	private final ChatContextInitializer chatContextInitializer;

	/** 会话事件流端口 —— 读模型（SessionProjector 前端视图）从事件源直接回放全量历史 */
	private final EventStore eventStore;

	private final AgentResolver agentResolver;

	/**
	 * TTS 触发策略工厂 —— turn 启动时根据全局 {@code TtsProviderRegistry} 创建策略实例， 注入到 per-turn
	 * {@link OrchestratorStreamCallbacks}。 TTS 禁用时工厂返回 NoOp 实现。
	 */
	private final TtsTriggerPolicyFactory ttsTriggerPolicyFactory;

	/**
	 * TTS 合成请求器工厂 —— turn 启动时根据全局 {@code TtsProviderRegistry} 创建 requester 实例， 注入到
	 * per-turn {@link OrchestratorStreamCallbacks}。 TTS 禁用时工厂返回 NoOp 实现。
	 */
	private final TtsRequesterFactory ttsRequesterFactory;

	/**
	 * 可播报文本处理器 —— 注入到 per-turn {@link OrchestratorStreamCallbacks}，合成前净化 TTS 分段文本。
	 */
	private final TtsTextProcessor ttsTextProcessor;

	private final TodoRepository todoRepository;

	/**
	 * 权限询问端口 —— 注入到 per-turn {@link OrchestratorStreamCallbacks}，承接原 infra 层
	 * {@code ParallelToolCallingManager.callPermissionAsk} 的领域委托回调，让 infra 层不接触领域 ID。
	 */
	private final PermissionAskPort permissionAskPort;

	/**
	 * 子 Agent 执行器 —— 注入到 per-turn {@link OrchestratorStreamCallbacks}，承接原 infra 层
	 * {@code InvokeAgentToolExecutor.executeInvoke} 的领域委托回调，让 infra 层不接触领域 ID。
	 */
	private final AgentExecutor agentExecutor;

	/**
	 * 用户问题询问端口 —— 注入到 per-turn {@link OrchestratorStreamCallbacks}，承接原 infra 层
	 * {@code AskUserQuestionToolExecutor} 的领域委托回调。
	 */
	private final UserQuestionAskPort userQuestionAskPort;

	/**
	 * plan 模式指令模板内容（从 classpath:prompts/plan-mode.md 加载，turn 启动时注入到 ChatContext）。
	 * <p>
	 * 一次性加载，常驻内存。ChatContext 在 PLAN 模式下每次 API 调用前据此生成动态附件。
	 * </p>
	 */
	private final String planModeInstructions;

	/**
	 * 文件快照端口 —— 注入到 per-turn {@link OrchestratorStreamCallbacks}，承接原 infra 层
	 * {@code FileWriteToolExecutor}/{@code FileEditToolExecutor} 的领域委托回调。
	 */
	private final FileSnapshotPort fileSnapshotPort;

	/**
	 * Jackson ObjectMapper —— 注入到 per-turn {@link OrchestratorStreamCallbacks}，用于构造询问
	 * JSON。
	 */
	private final ObjectMapper objectMapper;

	/**
	 * 权限规则配置提供者 -- 构造 {@link PermissionService} 实例注入到 per-turn
	 * {@link OrchestratorStreamCallbacks}，供 {@code onToolGate} 做权限决策。
	 */
	private final PermissionConfigProvider permissionConfigProvider;

	private final SessionRuntimeRegistry runtimeRegistry;

	/**
	 * 模型注册表 -- 注入到 per-turn {@link OrchestratorStreamCallbacks}，供
	 * {@code currentModelSelector()} 解析当前会话模型（替代原 gateway 持有的 runtime 形参）。
	 */
	private final ModelRegistry modelRegistry;

	/**
	 * 内容变更协调者 —— 注入 per-turn {@link OrchestratorStreamCallbacks}，驱动
	 * skill/agent/rules/yuemo.md/mcp 动态感知与 ChatContext 双通道 prompt 重拼（开关关闭时 no-op）。
	 */
	private final ContentReloadCoordinator contentReloadCoordinator;

	/**
	 * 记忆提取协调器 —— 收到用户输入时异步提取潜在记忆。
	 */
	private final MemoryExtractionCoordinator memoryExtractionCoordinator;

	/**
	 * 记忆反思协调器 —— 回合结束时异步把纠正/工具失败反思成规则。
	 */
	private final MemoryReflectionCoordinator memoryReflectionCoordinator;

	/**
	 * 记忆召回可见性协调器 —— turn 启动时内联委托，统计注入记忆条数并发布 MemoryRecalled 事件。
	 */
	private final MemoryRecallCoordinator memoryRecallCoordinator;

	/**
	 * 工具运行时可达性端口 —— turn 启动时（{@code contextAssembler.initialize} 内部）已实时探测并缓存， 本编排器据此计算
	 * per-turn 记忆激活标记 {@code memoryActive}（记忆开关开启且探索成功）。
	 */
	private final ToolReachabilityPort reachabilityPort;

	/**
	 * 会话标题订阅器 —— 收到首条 Prompted 时异步生成标题（横切，事件订阅触发）。
	 */
	private final TurnTitleSubscriber turnTitleSubscriber;

	/**
	 * 会话待办订阅器 —— 收到 TurnStarted 时清空 todos（横切，事件订阅触发）。
	 */
	private final TurnTodoSubscriber turnTodoSubscriber;

	/**
	 * 媒体附件规范化器 —— appendUserMessage 之前把 base64 附件透明转为本地媒体引用（jsonl 只存引用）。
	 */
	private final MediaAttachmentNormalizer mediaAttachmentNormalizer;

	public ChatStreamOrchestrator(AgentStreamGateway agentStreamGateway, EventBus eventBus, ToolRegistry toolRegistry,
			SessionRepository sessionRepository, ChatContextAssembler contextAssembler,
			ChatContextInitializer chatContextInitializer, EventStore eventStore, AgentResolver agentResolver,
			TtsTriggerPolicyFactory ttsTriggerPolicyFactory, TtsRequesterFactory ttsRequesterFactory,
			TtsTextProcessor ttsTextProcessor, TodoRepository todoRepository, PermissionAskPort permissionAskPort,
			AgentExecutor agentExecutor, UserQuestionAskPort userQuestionAskPort, FileSnapshotPort fileSnapshotPort,
			ObjectMapper objectMapper, PermissionConfigProvider permissionConfigProvider,
			SessionRuntimeRegistry runtimeRegistry, @Value("classpath:prompts/plan-mode.md") Resource planModeResource,
			ModelRegistry modelRegistry, ContentReloadCoordinator contentReloadCoordinator,
			MemoryExtractionCoordinator memoryExtractionCoordinator,
			MemoryReflectionCoordinator memoryReflectionCoordinator, MemoryRecallCoordinator memoryRecallCoordinator,
			ToolReachabilityPort reachabilityPort, TurnTitleSubscriber turnTitleSubscriber,
			TurnTodoSubscriber turnTodoSubscriber, MediaAttachmentNormalizer mediaAttachmentNormalizer) {
		this.agentStreamGateway = agentStreamGateway;
		this.eventBus = eventBus;
		this.toolRegistry = toolRegistry;
		this.sessionRepository = sessionRepository;
		this.contextAssembler = contextAssembler;
		this.chatContextInitializer = chatContextInitializer;
		this.eventStore = eventStore;
		this.agentResolver = agentResolver;
		this.ttsTriggerPolicyFactory = ttsTriggerPolicyFactory;
		this.ttsRequesterFactory = ttsRequesterFactory;
		this.ttsTextProcessor = ttsTextProcessor;
		this.todoRepository = todoRepository;
		this.permissionAskPort = permissionAskPort;
		this.agentExecutor = agentExecutor;
		this.userQuestionAskPort = userQuestionAskPort;
		this.fileSnapshotPort = fileSnapshotPort;
		this.objectMapper = objectMapper;
		this.permissionConfigProvider = permissionConfigProvider;
		this.runtimeRegistry = runtimeRegistry;
		this.modelRegistry = modelRegistry;
		this.contentReloadCoordinator = contentReloadCoordinator;
		this.memoryExtractionCoordinator = memoryExtractionCoordinator;
		this.memoryReflectionCoordinator = memoryReflectionCoordinator;
		this.memoryRecallCoordinator = memoryRecallCoordinator;
		this.reachabilityPort = reachabilityPort;
		this.turnTitleSubscriber = turnTitleSubscriber;
		this.turnTodoSubscriber = turnTodoSubscriber;
		this.mediaAttachmentNormalizer = mediaAttachmentNormalizer;
		try {
			this.planModeInstructions = new String(planModeResource.getContentAsByteArray(), StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			throw new IllegalStateException("加载 prompts/plan-mode.md 失败", e);
		}
	}

	/**
	 * 异步触发 chatStream。
	 * <p>
	 * 整个启动过程（promote + buildContext + gateway 构造 + 订阅）异步执行在
	 * {@link #CHAT_STREAM_SCHEDULER} 上， 避免阻塞 admitPrompt HTTP 线程，使 AdmittedResult
	 * 立即返回、前端能更早进入 SSE 监听。
	 * </p>
	 * @param session 会话聚合根（admit 同步段已产出 PromptAdmitted，promote 阶段复用此实例产出
	 * Prompted；sessionId 从 session.id() 派生）
	 * @param command prompt 命令（含 prompt 文本 + provider/model/agent 覆盖项）
	 * @param messageId admit 同步段分配的消息 ID（promote 阶段复用，不重复分配）
	 * @param workspace 工作区聚合根（用于事件发布与持久化的作用域参数）
	 */
	public void start(Session session, AdmitPromptCommand command, PromptMessageId messageId, Workspace workspace,
			SessionRuntimeRegistry.SessionRuntimeEntry entry) {
		Mono.fromRunnable(() -> doStart(session, command, messageId, workspace, entry))
			.subscribeOn(CHAT_STREAM_SCHEDULER)
			.subscribe();
	}

	/**
	 * chatStream 启动执行体（在 {@link #CHAT_STREAM_SCHEDULER} 上运行），按阶段顺序编排：注册 turn 边界横切订阅者 → 解析
	 * turn 启动要素（model/agent/白名单） → {@link #assembleTurnCache} 装载 turn 级容器 → 宣告 turn
	 * （TurnStarted + Prompted） → 记忆横切（异步提取 + 同步召回） → {@link #openChatStream} 启动 LLM 流 →
	 * {@link #wireCompletion} 挂载收尾回调。 启动阶段异常时必须释放 busy（否则会话永久卡死）；仅当 TurnStarted 已发布才补发
	 * TurnFailed，让前端 finalize turn builder。
	 * </p>
	 * <p>
	 * turnId 独立生成（与 messageId 解耦）：一次用户输入 = 一个 turn = 一条 AssistantMessage。step 事件携带 turnId
	 * 归属到对应 turn，completion 回调据异常类型区分 TurnEnded/TurnFailed。
	 * </p>
	 * <p>
	 * 事件产生权归聚合根（DDD 原则）：gateway 内部"会改聚合状态"的事件源（step / tool 边界）经
	 * {@link OrchestratorStreamCallbacks} 回调 Session 聚合根命令方法产出事件后批量推送到 EventBus； chunk
	 * 级流式事件（TextDelta / ReasoningDelta 等）与压缩事件（CompactionStarted/Delta/Ended）、
	 * 上下文统计事件（ContextUpdated）不改聚合状态，由 infra 层 advisor 直接调 eventBus.publish 推送（迁移期）。
	 * EventBus 内部完成落盘 + SSE + 同步通知
	 * SyncSubscriber（MessageStore/SessionProjector/SessionUsage）， 三者天然一致。Session.failStep
	 * 内部已标记 turnFailed，无需 wrapperPublisher 检测 StepFailed。
	 * </p>
	 */
	private void doStart(Session session, AdmitPromptCommand command, PromptMessageId messageId, Workspace workspace,
			SessionRuntimeRegistry.SessionRuntimeEntry entry) {
		SessionId sessionId = session.id();
		// 标记 TurnStarted 是否已发布（启动失败兜底据此判断：仅已发布时前端才有可 finalize 的 builder）
		boolean turnAnnounced = false;
		try {
			// ── 1. 注册 turn 边界横切订阅者（turn 结束由 cleanupTurn 统一注销）：
			// 待办清单随 TurnStarted 清空、会话标题随首条 Prompted 生成。
			eventBus.registerSyncSubscriber(sessionId,
					envelopes -> turnTodoSubscriber.onTurnStarted(envelopes, workspace.id(), sessionId));
			eventBus.registerSyncSubscriber(sessionId,
					envelopes -> turnTitleSubscriber.onPrompted(envelopes, session, command.prompt(), workspace));

			// ── 2. 解析 turn 启动要素。运行时不再兜底：agent/model 由创建时固化在 session 属性中
			// （createSession 已解析 defaultAgent/defaultModel），模型切换走 switchModel 改 session
			// meta，
			// 不接受 command 的 per-turn 覆盖。
			ModelSelector modelSelector = session.resolveOrThrowModel(null, null);
			ToolWhitelist toolWhitelist = ToolWhitelist.all(toolRegistry.allToolNames());
			AgentDefinition agent = agentResolver.resolve(session, null, workspace);

			// ── 3. 组装 turn 级容器并装载（turn 开始时加载
			// Session/ChatContext/Projector/SessionUsage，turn
			// 结束时由 cleanupTurn 清理）
			TurnScopedCache turnCache = assembleTurnCache(session, sessionId, workspace, modelSelector, agent,
					toolWhitelist);
			entry.beginTurnCache(turnCache);

			// ── 4. 宣告 turn：TurnStarted → 用户消息 Prompted
			AgentSnapshot agentSnapshot = buildAgentSnapshot(agent, modelSelector);
			TurnStarted turnStarted = session.startTurn(messageId, agentSnapshot, modelSelector, null);
			eventBus.publish(turnStarted, sessionId);
			// TurnStarted 一经发布即置位：此后任何启动失败都必须补发 TurnFailed 终结前端 builder
			turnAnnounced = true;
			Prompted prompted = session.appendUserMessage(messageId, command.prompt(), command.referencedSkills(),
					command.skillDescriptions(), mediaAttachmentNormalizer.normalize(command.attachments(), sessionId),
					command.inputMode());
			eventBus.publish(prompted, sessionId);
			// 此处不 saveMeta：无 usage 参数的重载会把 meta.json 的 usage 节点抹成 null（原子重写），
			// turn 中途崩溃后 usage 基线永久丢失。timestamps 变更由 turn 收尾
			// persistUsageSnapshot 的 saveMeta(session, snapshot) 一并落盘。

			// ── 5. 记忆横切（本编排入口仅服务主会话，子代理走 YuemoSubagentExecutor，不经过 doStart）：
			// 仅当 per-turn 记忆激活标记为 true（记忆开关开启且探索成功）才执行记忆组件：
			// 提取（写路径，异步 fire-and-forget，LLM 蒸馏失败或输出无法解析时直接跳过，不回退启发式存储）+ 召回可见性
			// （读路径，统计注入条数发布 MemoryRecalled 事件）。记忆注入已由 MemoryIndexSectionProvider（USER
			// 通道全量 ACTIVE
			// 索引）接管，
			// 不再写回 ChatContext。标记为 false 时记忆工具已被剔出白名单、记忆段不产出，此处直接跳过。
			if (turnCache.memoryActive()) {
				// 记忆召回可见性事件（per-turn 固定，MemoryRecalled）。记忆提取（写路径）已移至回合结束后
				// 触发（见 wireCompletion，届时 LLM 已产出回复，可做带语境的「消息对」提取）。
				memoryRecallCoordinator.reportInjected(sessionId, workspace.id());
			}

			// ── 6. 启动 LLM 流并挂载收尾回调
			ChatStreamHandle handle = openChatStream(turnCache);
			entry.execution().setHandle(handle);
			wireCompletion(handle, session, command, turnCache, workspace, entry);
		}
		catch (Exception e) {
			log.error("[chatStream] 启动失败，强制释放 busy | sessionId={}", sessionId, e);
			// try/finally 双保险：publish/failTurn 自身再抛异常（双故障）也不能跳过 cleanupTurn，
			// 否则 busy 永不释放、会话永久卡死。
			try {
				// 仅当 TurnStarted 已发布（前端已有对应 builder）才补发 TurnFailed；否则 failTurn 会伪造一个
				// 从未开始的 turnId 发布悬空事件，无 builder 可 finalize。
				if (turnAnnounced) {
					eventBus.publish(session.failTurn(ErrorInfo.from(AppError.TURN_STARTUP_FAILED)), sessionId);
				}
			}
			finally {
				cleanupTurn(sessionId, entry);
			}
		}
	}

	/**
	 * 构造 per-turn {@link OrchestratorStreamCallbacks} 并启动 LLM 流。
	 * <p>
	 * TTS 触发策略与合成请求器按 {@code session.ttsEnabled()} 创建（禁用时工厂返回 NoOp 实现）；权限服务以 per-turn
	 * 实例注入，供 {@code onToolGate} 做权限决策。
	 * </p>
	 */
	private ChatStreamHandle openChatStream(TurnScopedCache turnCache) {
		Session session = turnCache.session();
		log.info("[chatStream] 启动 LLM 调用 | sessionId={} | turnId={} | contextSize={} | model={}", session.id(),
				session.currentTurnId(), turnCache.chatContext().contextMessages().size(),
				turnCache.runtime().modelSelector());
		TtsTriggerPolicy ttsTriggerPolicy = ttsTriggerPolicyFactory.create(session.ttsEnabled());
		TtsRequester ttsRequester = ttsRequesterFactory.create(session.ttsEnabled());
		return agentStreamGateway.chatStream(new OrchestratorStreamCallbacks(session, turnCache.chatContext(), eventBus,
				ttsTriggerPolicy, ttsRequester, ttsTextProcessor, permissionAskPort, agentExecutor, userQuestionAskPort,
				sessionRepository, todoRepository, fileSnapshotPort, objectMapper, turnCache,
				new PermissionService(permissionConfigProvider), modelRegistry, toolRegistry,
				contentReloadCoordinator));
	}

	/**
	 * 挂载 LLM 流完成收尾回调：区分正常完成 / 用户取消 / 异常终结三分支产出 turn 终结事件，随后统一走 {@link #cleanupTurn} 清理。
	 */
	private void wireCompletion(ChatStreamHandle handle, Session session, AdmitPromptCommand command,
			TurnScopedCache turnCache, Workspace workspace, SessionRuntimeRegistry.SessionRuntimeEntry entry) {
		SessionId sessionId = session.id();
		ModelSelector modelSelector = turnCache.runtime().modelSelector();
		handle.completion().whenComplete((v, err) -> {
			try {
				Throwable cause = (err instanceof CompletionException && err.getCause() != null) ? err.getCause() : err;
				if (cause instanceof CancellationException) {
					// 用户取消走 USER_CANCELLED reason（取消是可控终结，非异常终结）
					log.info("[chatStream] LLM 调用被用户取消 | sessionId={}", sessionId);
					publishIfPresent(session.endTurnWithUserCancelled(), sessionId);
				}
				else if (err != null) {
					log.error("[chatStream] LLM 调用失败 | sessionId={}", sessionId, err);
					eventBus.publish(session.failTurn(ErrorInfo.from(AppError.LLM_CALL_FAILED)), sessionId);
				}
				else {
					log.info("[chatStream] LLM 调用完成 | sessionId={}", sessionId);
					publishIfPresent(session.endTurn(), sessionId);
					// L4 反思（GAP-4）：turn 正常结束后异步把「用户纠正信号 + 工具失败」反思成行为规则。
					// fire-and-forget，绝不阻塞 turn 收尾。仅当 per-turn 记忆激活标记为 true 时执行。
					if (turnCache.memoryActive()) {
						// 记忆提取（写路径，异步 fire-and-forget）：此刻 LLM 已产出回复，以最近对话摘录
						// （含助手回复）做带语境的「消息对」提取，可消解指代、沉淀助手侧信息。
						memoryExtractionCoordinator.extractFromTurn(command.prompt(),
								turnCache.chatContext().messages(), workspace.id(), sessionId, modelSelector);
						memoryReflectionCoordinator.reflectOnTurn(command.prompt(), turnCache.chatContext().messages(),
								workspace.id(), sessionId, modelSelector);
					}
				}
			}
			finally {
				cleanupTurn(sessionId, entry);
			}
		});
	}

	/**
	 * turn 收尾统一清理（正常完成 / 用户取消 / 异常终结 / 启动失败四条路径共用）。
	 * <p>
	 * 顺序不可反：必须先注销本 turn 注册的同步订阅者、再清理容器并推送快照、最后释放 handle 与 busy —— 若先释放 busy，新 turn
	 * 可能已重新注册订阅者，随后被本 turn 的全量注销清空（跨 turn 静默丢事件）。
	 * </p>
	 */
	private void cleanupTurn(SessionId sessionId, SessionRuntimeRegistry.SessionRuntimeEntry entry) {
		try {
			eventBus.unregisterSyncSubscribers(sessionId);
			TurnScopedCache oldCache = entry.endTurnCache();
			if (oldCache != null) {
				publishContextUpdated(sessionId, oldCache, Set.of(ChangedSection.MESSAGES));
				persistUsageSnapshot(sessionId, oldCache);
			}
		}
		catch (Exception e) {
			log.error("[chatStream] turn 收尾清理失败 | sessionId={}", sessionId, e);
		}
		finally {
			entry.execution().removeHandle();
			entry.execution().releaseBusy();
		}
	}

	/** 事件非空才发布（endTurn/endTurnWithUserCancelled 在 turn 已终结时返回 null，需静默跳过）。 */
	private void publishIfPresent(SessionEvent event, SessionId sessionId) {
		if (event != null) {
			eventBus.publish(event, sessionId);
		}
	}

	/**
	 * 组装 turn 级容器（turn 开始时装载）。
	 * <p>
	 * 内联原 initializeChatContext + ensureSessionUsage 的职责： 构建 ChatContext（MessageStore +
	 * SystemPromptStore + CompactionEngine）、注册 MessageStore/Projector 同步订阅、回放历史事件、恢复
	 * usage 基线、组装配运行时元数据与 turn 级白名单容器。
	 * </p>
	 * @param session 会话聚合根（turn 开始从 meta 加载）
	 * @param sessionId 会话 ID
	 * @param workspace 工作区聚合根
	 * @param modelSelector 模型选择器
	 * @param agent Agent 定义（可为 null）
	 * @param toolWhitelist 工具白名单
	 * @return 已填充的 turn 级容器
	 */
	private TurnScopedCache assembleTurnCache(Session session, SessionId sessionId, Workspace workspace,
			ModelSelector modelSelector, AgentDefinition agent, ToolWhitelist toolWhitelist) {
		// 1. 构建 ChatContext（MessageStore + SystemPromptStore + CompactionEngine）
		ChatContext chatContext = contextAssembler.initialize(sessionId, workspace, modelSelector, agent, toolWhitelist,
				SystemPromptContext.MAIN_SESSION_DEPTH, session.toolMode(), session.dynamicToolNames());
		// 2. 注册 MessageStore 同步订阅 + 回放全部历史事件（LLM 视图）
		chatContextInitializer.initialize(chatContext, sessionId);
		// 同步当前 PermissionMode + 注入 plan 模式指令（确保服务重启后 PLAN 模式立即生效）
		chatContext.setPermissionMode(session.permissionMode());
		chatContext.setPlanModeInstructions(planModeInstructions);
		// 3. 构建投影器 + 注册同步订阅 + 回放全部历史事件（前端视图）
		SessionProjector projector = new SessionProjector();
		eventBus.registerSyncSubscriber(sessionId, projector::projectIncremental);
		projector.projectIncremental(eventStore.loadAfter(sessionId, 0L));
		// 4. 从 meta 恢复 usage 基线 + 注册同步订阅
		SessionUsage sessionUsage = chatContextInitializer.initializeSessionUsage(sessionId);
		// 5. 组装配运行时元数据 + 全新 turn 级白名单容器（只作用于当前 turn）
		RequestRuntime runtime = new RequestRuntime(workspace, modelSelector, agent != null ? agent.name() : null,
				agent, SystemPromptContext.MAIN_SESSION_DEPTH);
		TurnToolWhitelistHolder turnToolWhitelistHolder = new TurnToolWhitelistHolder();
		// 6. per-turn 记忆激活标记：记忆开关开启且探索（embedding 可达性探测，contextAssembler.initialize
		// 内已完成）成功。
		// 此标记是本 turn 内记忆工具白名单注入与记忆组件（召回/提取/反思/压缩钩子）的统一门控依据。
		boolean memoryActive = reachabilityPort.current().memoryReachable();
		return new TurnScopedCache(session, chatContext, projector, sessionUsage, runtime, turnToolWhitelistHolder,
				memoryActive);
	}

	private AgentSnapshot buildAgentSnapshot(AgentDefinition agent, ModelSelector modelSelector) {
		String agentName = agent != null ? agent.name() : "default";
		String modelId = modelSelector.model();
		int maxSteps = agent != null ? agent.maxSteps() : 0;
		Set<String> emptyPermissions = Set.of();
		ToolPermissions toolPermissions = new ToolPermissions(emptyPermissions, emptyPermissions, emptyPermissions);
		return new AgentSnapshot(agentName, modelId, maxSteps, toolPermissions);
	}

	private void publishContextUpdated(SessionId sessionId, TurnScopedCache cache,
			Set<ChangedSection> changedSections) {
		ChatContext chatContext = cache.chatContext();
		if (chatContext == null) {
			return;
		}
		ChatContextSnapshot snapshot = chatContext.snapshot(cache.runtime().modelSelector());
		eventBus.publish(new ContextUpdated(sessionId, snapshot, changedSections, Instant.now()), sessionId);
	}

	private void persistUsageSnapshot(SessionId sessionId, TurnScopedCache cache) {
		SessionUsage usage = cache.sessionUsage();
		if (usage == null) {
			return;
		}
		UsageSnapshot snapshot = usage.snapshot();
		// Session 在容器内：metaLock 内持久化 usage 快照（Session 从容器取）
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		entry.metaLockRun(() -> sessionRepository.saveMeta(cache.session(), snapshot));
	}

}
