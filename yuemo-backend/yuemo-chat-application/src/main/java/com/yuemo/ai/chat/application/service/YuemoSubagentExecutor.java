package com.yuemo.ai.chat.application.service;

import com.yuemo.ai.chat.application.content.ContentReloadCoordinator;
import com.yuemo.ai.chat.application.event.EventBus;
import com.yuemo.ai.chat.application.query.SessionProjector;
import com.yuemo.ai.chat.application.stream.OrchestratorStreamCallbacks;
import com.yuemo.ai.chat.application.stream.TtsTextProcessor;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.chatcontext.RequestRuntime;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.chatcontext.TurnToolWhitelistHolder;
import com.yuemo.ai.chat.domain.model.session.usage.SessionUsage;
import com.yuemo.ai.chat.domain.model.session.AgentSnapshot;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.ToolPermissions;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.ParentInfo;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.TextEnded;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.executor.AgentExecutor;
import com.yuemo.ai.chat.domain.port.executor.SubagentResult;
import com.yuemo.ai.chat.domain.port.gateway.*;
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
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import tools.jackson.databind.ObjectMapper;

/**
 * 子 Agent 执行器 -- {@link AgentExecutor} 端口的 application 实现。
 * <p>
 * 编排子 Agent 的完整执行流程：fork 子 session -> 创建子 SessionRuntimeEntry + 注册 SyncSubscriber -> 经
 * {@link AgentStreamGateway} 流式调用 LLM -> 阻塞等待完成 -> 返回最终文本。 子 session 事件独立持久化到父会话目录的
 * subagents/ 子目录下（对齐 Claude Code 的 subagents/ 设计）。
 * </p>
 * <p>
 * 对齐 opencode 的 {@code TaskTool}：子 Agent 走与主聊天相同的 LLM 调用入口（{@code AgentStreamGateway}）， 子
 * session 独立持久化事件，parentSessionId 指向父会话。防递归（子 Agent 不能再调 Task）由调用方
 * InvokeAgentTool 构造 {@link ToolWhitelist} 时排除，本类不关心。
 * </p>
 * <p>
 * <b>统一事件出口</b>：subagent 与主 session 架构对称，走完整 SessionRuntimeEntry + EventBus 路径。 turn 启动时构造
 * per-turn {@link OrchestratorStreamCallbacks}（实现 {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks}
 * 端口）传入 gateway，gateway 内部所有"会改聚合状态"的事件源（step / tool 边界）经 callbacks 回调子 Session 聚合根
 * 产出事件后批量推送到 EventBus； chunk 级流式事件（TextDelta / ReasoningDelta 等）由 infra 层 advisor 直接调
 * {@code eventBus.publish} 推送（迁移期，阶段 5 改为经 callbacks.onTextDelta 推送）。 EventBus 内部统一完成：
 * </p>
 * <ul>
 * <li>{@code eventBus.publish(event, childSid)} -- 落盘到子 jsonl + 推 globalSink（parentInfo 随事件自携带）+
 * 通知子 SyncSubscriber（Projector + MessageStore + SessionUsage）</li>
 * <li>子 session 事件直接推 globalSink，前端按 data.parentInfo.parentSessionId 路由到父 session（子 session
 * 事件通过 publish 单入口直接推 globalSink）</li>
 * <li>text-capture SyncSubscriber 捕获子 session 的 TextEnded 事件提取最终文本，替代旧 subagentPublisher lambda
 * 的 TextEnded 拦截逻辑</li>
 * </ul>
 * <p>
 * 删除所有双写路径：不再调 {@code context.appendMessages(task)} —— user task 通过
 * {@code child.appendUserMessage + eventBus.publish(Prompted)} 由 EventBus 同步通知 MessageStore.applyEvents 自动回流。
 * </p>
 * <p>
 * ponytail 天花板：
 * <ul>
 * <li>子 session 不接 steer（一次性同步任务，无人在执行中插队）</li>
 * <li>子 session 事件落盘到 subagents/ 子目录，重启后从 jsonl 回放可恢复</li>
 * <li>子 session 独立计费，父 SessionUsage 不再上卷 subagentUsages；前端展示总 usage 时通过
 * childSessionId 关联查询子 session 的 usage 接口</li>
 * <li>同步阻塞占用调用线程，单 turn 串行调用安全；并发子 agent 是天花板</li>
 * <li>子 session 创建完整 SessionRuntimeEntry，注册 3 个 SyncSubscriber（与主 session 对称）</li>
 * </ul>
 * </p>
 * <p>
 * 执行流程：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Tool as InvokeAgentTool
 *     participant Sub as YuemoSubagentExecutor
 *     participant Reg as SessionRuntimeRegistry
 *     participant Child as 子 Session
 *     participant RT as SessionRuntimeEntry
 *     participant CB as OrchestratorStreamCallbacks
 *     participant GW as AgentStreamGateway
 *     participant Bus as EventBus
 *     participant GS as GlobalSink
 *
 *     Tool->>Sub: execute(agent, task, parentSid, parentTurnId, rootTurnId, parentStepId, workspace, permissionMode, mainModel, toolWhitelist, depth)
 *     Sub->>Child: createSubagent + saveMeta
 *     Sub->>Bus: registerSession(childSid, wsId) 注册子 session + workspace 映射
 *     Sub->>Reg: getOrCreateEntry(childSid) 创建子 SessionRuntimeEntry
 *     Sub->>Sub: buildAgentSnapshot(agent, model) 构造 turn 内不变的配置快照
 *     Sub->>Child: startTurn(messageId, agentSnapshot, model, parentInfo) → TurnStarted
 *     Sub->>Bus: publish(TurnStarted, childSid) 推 globalSink + 落盘到子 jsonl
 *     Sub->>Child: appendUserMessage(task) → Prompted
 *     Sub->>Bus: publish(Prompted, childSid)
 *     Sub->>RT: initializeChatContext(assembler, initializer, ...)
 *     Sub->>Bus: registerSyncSubscriber(text-capture) 捕获 TextEnded 提取最终文本
 *     Sub->>Sub: 构造 TtsTriggerPolicy/TtsRequester + OrchestratorStreamCallbacks
 *     Sub->>GW: chatStream(callbacks)
 *     GW-->>Sub: ChatStreamHandle
 *
 *     loop 事件流（实时）
 *         GW->>CB: onStepStart/End/Fail | onToolStart/Success/Fail/Truncate
 *         CB->>Child: startStep/endStep/... 直接返回事件
 *         CB->>Bus: publish(event, childSid) 单事件直推 → 落盘 + 推 globalSink + 通知子 SyncSubscriber
 *         GW->>Bus: publish(TextDelta/ReasoningDelta) chunk 级流式（迁移期）
 *     end
 *
 *     Sub->>Sub: handle.completion().get() ← 阻塞等待
 *     Sub->>Child: endTurn → TurnEnded/TurnFailed（直接返回事件）
 *     Sub->>Bus: publish(endEvent, childSid)
 *     Sub->>Reg: runtimeRegistry.remove(childSid) + eventBus.remove(childSid)
 *     Sub-->>Tool: 最终文本
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public final class YuemoSubagentExecutor implements AgentExecutor {

	private final SessionRepository sessionRepository;

	private final AgentStreamGateway agentStreamGateway;

	private final ChatContextAssembler contextAssembler;

	private final ChatContextInitializer chatContextInitializer;

	private final EventStore eventStore;

	private final ModelRegistry modelRegistry;

	private final ToolRegistry toolRegistry;

	private final SessionRuntimeRegistry runtimeRegistry;

	/**
	 * 事件总线，用于把 subagent 事件实时推送到 globalSink（前端按 parentInfo 路由到父 session）
	 */
	private final EventBus eventBus;

	/**
	 * 可播报文本处理器 -- 注入到 per-turn {@link OrchestratorStreamCallbacks}，合成前净化 TTS 分段文本。
	 */
	private final TtsTextProcessor ttsTextProcessor;

	/**
	 * 子 Agent 执行超时（分钟）；0 表示不超时（无限等待），默认 10 分钟
	 */
	private final long timeoutMinutes;

	/**
	 * 权限询问端口 —— 注入到 per-turn {@link OrchestratorStreamCallbacks}，承接原 infra 层
	 * {@code ParallelToolCallingManager.callPermissionAsk} 的领域委托回调，让 infra 层不接触领域 ID。
	 */
	private final PermissionAskPort permissionAskPort;

	/**
	 * 用户问题询问端口 —— 注入到 per-turn {@link OrchestratorStreamCallbacks}，承接原 infra 层
	 * {@code AskUserQuestionToolExecutor} 的领域委托回调。
	 */
	private final UserQuestionAskPort userQuestionAskPort;

	/**
	 * Todo 任务清单持久化端口 —— 注入到 per-turn {@link OrchestratorStreamCallbacks}，承接原 infra 层
	 * {@code TodoReadToolExecutor}/{@code TodoWriteToolExecutor} 的领域委托回调。
	 */
	private final TodoRepository todoRepository;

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

	/**
	 * 子代理句柄注册表 -- 登记本工具执行的子代理 handle，供父会话中断时级联终止整棵子代理树。
	 */
	private final SubagentHandleRegistry subagentHandleRegistry;

	/**
	 * 内容变更协调者 —— 注入子会话 {@link OrchestratorStreamCallbacks}，驱动
	 * skill/agent/rules/yuemo.md/mcp 动态感知与 ChatContext 双通道 prompt 重拼（开关关闭时 no-op）。
	 */
	private final ContentReloadCoordinator contentReloadCoordinator;

	/**
	 * 工具运行时可达性端口 —— 子会话 turn 缓存构造时经 {@link ChatContextAssembler#initialize} 已实时探测，
	 * 据此计算子会话 per-turn 记忆激活标记 {@code memoryActive}（与主会话同源）。
	 */
	private final ToolReachabilityPort reachabilityPort;

	public YuemoSubagentExecutor(SessionRepository sessionRepository, AgentStreamGateway agentStreamGateway,
			ChatContextAssembler contextAssembler, ChatContextInitializer chatContextInitializer, EventStore eventStore,
			ModelRegistry modelRegistry, ToolRegistry toolRegistry, SessionRuntimeRegistry runtimeRegistry,
			EventBus eventBus, TtsTextProcessor ttsTextProcessor, ToolConfigPort toolConfigPort,
			PermissionAskPort permissionAskPort, UserQuestionAskPort userQuestionAskPort, TodoRepository todoRepository,
			FileSnapshotPort fileSnapshotPort, ObjectMapper objectMapper,
			PermissionConfigProvider permissionConfigProvider, SubagentHandleRegistry subagentHandleRegistry,
			ContentReloadCoordinator contentReloadCoordinator, ToolReachabilityPort reachabilityPort) {
		this.sessionRepository = sessionRepository;
		this.agentStreamGateway = agentStreamGateway;
		this.contextAssembler = contextAssembler;
		this.chatContextInitializer = chatContextInitializer;
		this.eventStore = eventStore;
		this.modelRegistry = modelRegistry;
		this.toolRegistry = toolRegistry;
		this.runtimeRegistry = runtimeRegistry;
		this.eventBus = eventBus;
		this.ttsTextProcessor = ttsTextProcessor;
		this.timeoutMinutes = toolConfigPort.subagent().timeoutMinutes();
		this.permissionAskPort = permissionAskPort;
		this.userQuestionAskPort = userQuestionAskPort;
		this.todoRepository = todoRepository;
		this.fileSnapshotPort = fileSnapshotPort;
		this.objectMapper = objectMapper;
		this.permissionConfigProvider = permissionConfigProvider;
		this.subagentHandleRegistry = subagentHandleRegistry;
		this.contentReloadCoordinator = contentReloadCoordinator;
		this.reachabilityPort = reachabilityPort;
	}

	@Override
	public SubagentResult execute(AgentDefinition agent, String task, SessionId parentSessionId, TurnId parentTurnId,
			TurnId rootTurnId, StepId parentStepId, Workspace workspace, PermissionMode permissionMode,
			ModelSelector mainModel, ToolWhitelist toolWhitelist, int subagentDepth, ToolMode toolMode,
			CompletableFuture<Void> parentCancellation) {

		// 1. 创建子 session（parentInfo 携带父侧关系信息），workspace 直接用参数传入的（subagent 与 main
		// agent 共享 workspace）
		ModelSelector model = agent.hasOwnModel() ? modelRegistry.findByModelName(agent.model()).orElse(mainModel)
				: mainModel;
		// subagent parent 关系信息，随 TurnStarted/TurnEnded/TurnFailed 事件自携带，
		// 前端收到 TurnStarted 时建立 childSessionId -> parentInfo 映射，
		// 收到 TurnEnded/TurnFailed 时删除映射。其余事件靠 data.sessionId() 查映射路由。
		// rootTurnId 透传父侧的根 turn ID（main session 调用时 = parentTurnId，subagent 嵌套时从父透传），
		// 供文件快照级联回滚与 callback 查询（替代原 ToolContext.ROOT_TURN_ID_KEY 注入）
		ParentInfo parentInfo = new ParentInfo(parentSessionId, parentTurnId, parentStepId, rootTurnId, agent.name(),
				subagentDepth, task);
		// permissionMode 由调用方从 ToolContext 注入（fast-fail 契约保证非 null）， 子 session 创建时直接继承，
		// 不再 loadMeta 父 session；toolMode 同样由调用方（onInvokeSubagent）从父 session 传入，
		// 保证子 Agent 与父会话工具装配口径一致（父开隐藏则子也开隐藏）
		Session child = Session.createSubagent(parentInfo, workspace.id(), agent.name(), model, permissionMode,
				toolMode);

		// 子 session 创建后立即 saveMeta 注册到 SessionPathCache + 持久化 meta 文件
		sessionRepository.saveMeta(child);
		PromptMessageId messageId = PromptMessageId.create();

		// 2. 创建子运行时条目 + 组装 turn 级容器（与主 session 对称，注册 3 个 SyncSubscriber）
		// 注册子 session workspace 映射（parentInfo 随事件自携带）
		eventBus.registerSession(child.id(), workspace.id());
		SessionRuntimeRegistry.SessionRuntimeEntry childEntry = runtimeRegistry.getOrCreateEntry(child.id());
		TurnScopedCache childCache = assembleChildTurnCache(child, child.id(), workspace, model, agent, toolWhitelist,
				subagentDepth);
		childEntry.beginTurnCache(childCache);

		// 3. 构造 AgentSnapshot：从 AgentDefinition 派生 turn 内不变的配置快照，驱动 step 上限检查。
		// 与主 session 的 ChatStreamOrchestrator.buildAgentSnapshot 对称。
		// TTS 开关与合成参数是全局配置，由编排器直接创建 TtsTriggerPolicy/TtsRequester，与快照无关。
		// toolPermissions 暂用空集合（不限制），后续 AgentDefinition 扩展后从此处派生。
		AgentSnapshot agentSnapshot = buildAgentSnapshot(agent, model);

		// 4. turn 开始：child.startTurn 直接返回 TurnStarted 事件，调用方立即发布到 EventBus。
		// subagent 执行 = 子 session 的一个 turn，turnId 由 startTurn 生成。
		// parentInfo 随 TurnStarted 事件自携带，前端据此建立 childSessionId -> parentInfo 映射。
		// 新签名携带 AgentSnapshot，驱动 step 上限检查（Turn.startStep）与 TTS 编排配置。
		SessionEvent turnStarted = child.startTurn(messageId, agentSnapshot, model, parentInfo);
		eventBus.publish(turnStarted, child.id());

		// 5. 写入 task 作为子 session 的唯一 user message -> Prompted 事件
		// 直接发布 Prompted，EventBus 同步通知 MessageStore.applyEvents 自动回流到 ChatContext.messages
		// subagent 场景无 skill 引用，传空列表 + 空 Map
		SessionEvent prompted = child.appendUserMessage(messageId, task, List.of(), Map.of());
		eventBus.publish(prompted, child.id());

		// 6. 子 ChatContext 已随容器组装（注册 SyncSubscriber + 回放历史）
		// subagent 是新创建 session，子 jsonl 历史仅含刚写入的 TurnStarted + Prompted 事件
		// 回放后 MessageStore.messages 自动包含 user task，无需手动 appendMessages
		ChatContext context = childCache.chatContext();

		// 7. 注册 text-capture SyncSubscriber —— 捕获子 session 的 TextEnded 事件提取最终文本
		// 替代旧 subagentPublisher lambda 的 TextEnded 拦截逻辑：OrchestratorStreamCallbacks 直接用
		// eventBus 发布事件，通过 SyncSubscriber 同步接收 durable 事件（TextEnded 是 durable）捕获最终文本。
		// eventBus.remove(child.id()) 时自动清理，无需显式注销。
		AtomicReference<String> finalText = new AtomicReference<>("");
		eventBus.registerSyncSubscriber(child.id(), envelopes -> {
			for (EventEnvelope envelope : envelopes) {
				if (envelope.data() instanceof TextEnded te) {
					finalText.set(te.text());
				}
			}
		});

		// 8. subagent 不做 TTS 转化与输出 -- TTS 只对 main agent 输出。
		// 原因：subagent 是后台代理，其文本结果由父 session 通过 TextEnded 事件捕获后统一呈现，
		// 不需要语音播报。且 subagent 的 session 生命周期短（执行完即清理 EventBus 映射），
		// TTS 异步回调可能晚于 session 清理到达，导致 EventBus.publishBatch 抛
		// "session 未注册 workspace 映射" 异常（见日志 fortest/1.txt）。
		// 使用 NoOp 端口从源头切断：NoOp policy 永不触发分段，NoOp requester 永不合成，
		// MessageStreamHandler 的 tryTriggerTts/forceTriggerTts 路径不会进入 triggerTtsSegment，
		// 不产生 AudioStarted/AudioDelta/AudioEnded/AudioFailed 事件。
		TtsTriggerPolicy ttsTriggerPolicy = TtsTriggerPolicy.NO_OP;
		TtsRequester ttsRequester = TtsRequester.NO_OP;

		// 9. 构造 per-turn OrchestratorStreamCallbacks —— 把 infra 层 advisor 的统一回调分发到
		// MessageStreamHandler（流式聚合 + TTS 编排）与子 Session 聚合根命令方法（领域事实产出）。
		// 与主 session 的 ChatStreamOrchestrator 对称：事件产生权归聚合根（DDD 原则），
		// infra 层不再直接 new step/tool 事件。OrchestratorStreamCallbacks 内部用 eventBus 发布事件到子
		// session。permissionAskPort 注入：infra 层不接触领域 ID，由回调内聚 session 自查。
		// agentExecutor 传 NO_OP：subagent 工具白名单已排除 InvokeAgent，onInvokeSubagent 永不触发。
		OrchestratorStreamCallbacks callbacks = new OrchestratorStreamCallbacks(child, context, eventBus,
				ttsTriggerPolicy, ttsRequester, ttsTextProcessor, permissionAskPort, AgentExecutor.NO_OP,
				userQuestionAskPort, sessionRepository, todoRepository, fileSnapshotPort, objectMapper, childCache,
				new PermissionService(permissionConfigProvider), modelRegistry, toolRegistry, contentReloadCoordinator);

		// 10. 调用 gateway 新签名（与主 session 对称，返回 ChatStreamHandle）
		// 只透传 callbacks 单一端口，不透传任何领域 ID 与运行时状态--sessionId/turnId/rootTurnId/
		// parentSessionId/model/workspace/subagentDepth 均由 callback 从 session/turnCache
		// 自查，
		// 对齐 "Spring AI 只管 LLM 产生数据 + 回调通知领域" 的隔离原则。
		// parentCancellation 传入父会话取消令牌：子流取消令牌随父令牌点亮而点亮（Task 7 令牌传播），
		// 兜底 cancelSubtree 的注册窗口竞态——父中断后子代理内部工具协作式取消自动生效。
		ChatStreamHandle handle = agentStreamGateway.chatStream(callbacks, parentCancellation);
		// 登记子代理 handle 到注册表，供父会话中断时级联终止本子代理（与 finally 的 unregister 对应）
		subagentHandleRegistry.register(parentSessionId, child.id(), handle);

		try {
			// 11. 阻塞等待 LLM 调用完成
			if (timeoutMinutes > 0) {
				handle.completion().get(Duration.ofMinutes(timeoutMinutes).toNanos(), TimeUnit.NANOSECONDS);
			}
			else {
				handle.completion().get();
			}
			// 正常完成：child.endTurn 直接返回 TurnEnded 或 TurnFailed 事件（按 turnFailed 标记互斥）
			SessionEvent endEvent = child.endTurn();
			if (endEvent != null) {
				eventBus.publish(endEvent, child.id());
			}
			saveChildMetaQuietly(child);
		}
		catch (Exception e) {
			// 超时或异常时主动取消 LLM 流，释放上游连接资源（对齐 opencode 的 Effect.onInterrupt + finalize）
			// ponytail: handle.cancel() 内部触发 LLM 流的 doOnCancel，释放 WebClient 连接，避免超时后连接泄漏
			try {
				handle.cancel();
			}
			catch (Exception cancelEx) {
				log.debug("[subagent] handle.cancel 异常（可忽略，资源已释放或流已结束） | child={}", child.id(), cancelEx);
			}
			if (e.getCause() instanceof TimeoutException || e instanceof TimeoutException) {
				log.error("[subagent] 子 Agent 执行超时 | parent={} | child={} | agent={} | timeout={}min", parentSessionId,
						child.id(), agent.name(), timeoutMinutes);
				ErrorInfo timeoutError = ErrorInfo.from(AppError.SUBAGENT_TIMEOUT, timeoutMinutes);
				SessionEvent timeoutFailEvent = child.failTurn(timeoutError);
				eventBus.publish(timeoutFailEvent, child.id());
				saveChildMetaQuietly(child);
				return new SubagentResult(AppError.SUBAGENT_TIMEOUT.format(timeoutMinutes) + "，请重试或简化任务。", child.id());
			}
			log.error("[subagent] 子 Agent 执行失败 | parent={} | child={} | agent={}", parentSessionId, child.id(),
					agent.name(), e);
			// ponytail: ErrorInfo 复用原始异常 message（最直接的失败诊断），code/retryable 来自 AppError；
			// SubagentResult 用 AppError.messageTemplate() + failureMsg 拼接，保留"Agent 执行失败:
			// <detail>"语义
			String failureMsg = e.getMessage() != null ? e.getMessage() : AppError.SUBAGENT_FAILED.messageTemplate();
			ErrorInfo failError = new ErrorInfo(failureMsg, AppError.SUBAGENT_FAILED.code(), null,
					AppError.SUBAGENT_FAILED.retryable());
			SessionEvent failEvent = child.failTurn(failError);
			eventBus.publish(failEvent, child.id());
			saveChildMetaQuietly(child);
			return new SubagentResult("Agent 执行失败: " + failureMsg, child.id());
		}
		finally {
			// 从注册表注销（父会话中断时 cancelSubtree 已移除条目，此处幂等 no-op）
			subagentHandleRegistry.unregister(parentSessionId, child.id());
			// 清理 turn 级容器（置 null 等 GC 回收）
			childEntry.endTurnCache();
			// 清理子 runtime + 子 EventBus sink（含子 SyncSubscriber）
			runtimeRegistry.remove(child.id());
			eventBus.remove(child.id());
		}

		String result = finalText.get();
		return new SubagentResult(result.isBlank() ? "（Agent 无输出）" : result, child.id());
	}

	/**
	 * 从 AgentDefinition 构造 turn 内不变的 AgentSnapshot。
	 * <p>
	 * 与主 session 的 {@code ChatStreamOrchestrator.buildAgentSnapshot} 对称。 AgentSnapshot 驱动
	 * step 数 上限检查（{@code Turn.startStep}）。TTS 编排不依赖本快照（TTS 开关是全局配置）。
	 * </p>
	 * <p>
	 * ponytail: toolPermissions 暂用空集合（不限制），后续 AgentDefinition 扩展后从此处派生。
	 * </p>
	 * @param agent Agent 定义（提供 name/maxSteps，非空）
	 * @param modelSelector 模型选择器（提供 modelId）
	 * @return turn 内不变的 AgentSnapshot
	 */
	private AgentSnapshot buildAgentSnapshot(AgentDefinition agent, ModelSelector modelSelector) {
		Set<String> emptyPermissions = Set.of();
		ToolPermissions toolPermissions = new ToolPermissions(emptyPermissions, emptyPermissions, emptyPermissions);
		return new AgentSnapshot(agent.name(), modelSelector.model(), agent.maxSteps(), toolPermissions);
	}

	/**
	 * 组装子 session 的 turn 级容器（与主 session 的
	 * {@code ChatStreamOrchestrator.assembleTurnCache} 对称）。
	 * <p>
	 * 内联原 initializeChatContext + ensureSessionUsage 的职责： 构建 ChatContext、注册
	 * MessageStore/Projector 同步订阅、回放历史、恢复 usage 基线、组装配运行时元数据与 turn 级白名单容器。subagent 深度用参数
	 * {@code subagentDepth}（主 session 固定为
	 * {@code SystemPromptContext.MAIN_SESSION_DEPTH}）。
	 * </p>
	 */
	private TurnScopedCache assembleChildTurnCache(Session child, SessionId childSessionId, Workspace workspace,
			ModelSelector model, AgentDefinition agent, ToolWhitelist toolWhitelist, int subagentDepth) {
		ChatContext chatContext = contextAssembler.initialize(childSessionId, workspace, model, agent, toolWhitelist,
				subagentDepth, child.toolMode(), child.dynamicToolNames());
		chatContextInitializer.initialize(chatContext, childSessionId);
		// 同步当前 PermissionMode（子 session 继承父 session 的模式；plan 模式指令不注入子 Agent）
		chatContext.setPermissionMode(child.permissionMode());
		SessionProjector projector = new SessionProjector();
		eventBus.registerSyncSubscriber(childSessionId, projector::projectIncremental);
		projector.projectIncremental(eventStore.loadAfter(childSessionId, 0L));
		SessionUsage sessionUsage = chatContextInitializer.initializeSessionUsage(childSessionId);
		RequestRuntime runtime = new RequestRuntime(workspace, model, agent != null ? agent.name() : null, agent,
				subagentDepth);
		TurnToolWhitelistHolder turnToolWhitelistHolder = new TurnToolWhitelistHolder();
		// per-turn 记忆激活标记（与主会话同源：记忆开关开启且探索成功），子会话缓存字段与主会话保持一致
		boolean memoryActive = reachabilityPort.current().memoryReachable();
		return new TurnScopedCache(child, chatContext, projector, sessionUsage, runtime, turnToolWhitelistHolder,
				memoryActive);
	}

	/**
	 * 静默持久化子 session 元信息（meta 失败仅记录日志，不中断主流程）。
	 * <p>
	 * 正常路径（{@code child.endTurn}）与异常路径（{@code child.failTurn}）均调用本方法， 保证子 session 状态机
	 * 变更同步到会话元信息，避免事件流与 meta 不一致（重启后看到 ACTIVE 状态的失败子 session）。
	 * </p>
	 * @param child 子会话聚合根（已通过 endTurn/failTurn 更新状态机）
	 */
	private void saveChildMetaQuietly(Session child) {
		try {
			sessionRepository.saveMeta(child);
		}
		catch (Exception e) {
			log.warn("[subagent] 子 session meta 持久化失败 | child={}", child.id(), e);
		}
	}

}
