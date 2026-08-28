package com.yuemo.ai.chat.application.stream;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.yuemo.ai.chat.application.content.ContentReloadCoordinator;
import com.yuemo.ai.chat.application.event.EventBus;
import com.yuemo.ai.chat.application.service.TurnScopedCache;
import com.yuemo.ai.chat.domain.enums.ChangedSection;
import com.yuemo.ai.chat.domain.enums.CompactionReason;
import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.configuration.PermissionDecision;
import com.yuemo.ai.chat.domain.model.configuration.TodoItem;
import com.yuemo.ai.chat.domain.model.chatcontext.*;
import com.yuemo.ai.chat.domain.model.session.ParentInfo;

import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.StepStartOutcome;
import com.yuemo.ai.chat.domain.model.session.event.CompactionEnded;
import com.yuemo.ai.chat.domain.model.session.event.CompactionStarted;
import com.yuemo.ai.chat.domain.model.session.event.ContextUpdated;
import com.yuemo.ai.chat.domain.model.session.event.StepEnded;
import com.yuemo.ai.chat.domain.model.session.event.StepFailed;
import com.yuemo.ai.chat.domain.model.session.event.StepStarted;
import com.yuemo.ai.chat.domain.model.session.event.ToolFailed;
import com.yuemo.ai.chat.domain.model.session.event.ToolStarted;
import com.yuemo.ai.chat.domain.model.session.event.ToolSuccess;
import com.yuemo.ai.chat.domain.model.session.event.ToolTruncated;
import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.SnapshotId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.executor.AgentExecutor;
import com.yuemo.ai.chat.domain.port.executor.SubagentResult;
import com.yuemo.ai.chat.domain.port.gateway.CompactionCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.ToolGateResult;
import com.yuemo.ai.chat.domain.port.gateway.TtsRequester;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicy;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepEndContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepFailContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepStartResult;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolFailContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolStartContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolSuccessContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolTruncateContext;
import com.yuemo.ai.chat.domain.port.permission.PermissionAskPort;
import com.yuemo.ai.chat.domain.port.question.UserQuestionAskPort;
import com.yuemo.ai.chat.domain.port.registry.ModelRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;
import com.yuemo.ai.chat.domain.port.repository.TodoRepository;
import com.yuemo.ai.chat.domain.port.snapshot.FileSnapshotPort;
import com.yuemo.ai.chat.domain.port.tts.SessionTtsSynthesisContext;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisContext;
import com.yuemo.ai.chat.domain.service.PermissionService;

import tools.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

/**
 * 编排器流式回调实现 —— 把 infrastructure 层 advisor 的统一回调分发到
 * {@link MessageStreamHandler}（流式聚合 + TTS 编排）与 {@link Session} 聚合根命令方法（领域事实产出）。
 * <p>
 * 实现 {@link StreamCallbacks} 端口，由 {@code ChatStreamOrchestrator} 在 turn 启动时构造一个实例传入
 * gateway。本类持有当前 step 的 {@link MessageStreamHandler} 引用（per-step 创建/销毁），把：
 * </p>
 * <ul>
 * <li><b>step / tool 边界回调</b> → 调 {@link Session} 命令方法（{@code startStep}/{@code endStep}/
 * {@code failStep}/{@code startToolCall}/{@code finishToolCall}/{@code failToolCall}/
 * {@code truncateToolCall}）产出 durable 事件，命令方法直接返回事件对象，本类立即发布到
 * {@link EventBus}</li>
 * <li><b>流式增量回调</b>（text/reasoning delta）→ 委托 {@link MessageStreamHandler}，由 Handler 产出
 * live 事件并触发 TTS 编排</li>
 * <li><b>step 输出完成回调</b>（{@code onTextComplete}/{@code onReasoningComplete}）→ 委托 Handler
 * 调 {@code completeText}/{@code completeReasoning} 产出 durable 事件</li>
 * <li><b>压缩自主触发</b> → {@code onStepStart} 内部调 {@link ChatContext#maybeCompact} 执行压缩决策
 * （advisor 不感知压缩，本类内聚）</li>
 * </ul>
 *
 * <p>
 * <b>事件产出双轨</b>：
 * </p>
 * <ul>
 * <li>live 事件（TextStarted/TextDelta/AudioStarted/AudioDelta 等）由 {@link MessageStreamHandler}
 * 直接经 {@link EventBus#publish} 推送</li>
 * <li>durable 事件（StepStarted/StepEnded/ToolStarted/ToolSuccess/ToolFailed/ToolTruncated/
 * TextEnded/ReasoningEnded/AudioEnded/AudioFailed）由 {@link Session} 命令方法直接返回事件对象，
 * 本类立即调 {@link EventBus#publish} 发布（无共享队列，无 pullEvents）</li>
 * </ul>
 *
 * <p>
 * <b>ContextUpdated 推送</b>：在 step 结束、工具成功、工具失败后推送 {@link ContextUpdated}
 * （transient 领域事实，durable=false），携带 {@link ChatContext} 最新快照，让前端实时更新上下文进度条。
 * 替代原 {@code ContextChangedSignal}（已删除）。
 * </p>
 *
 * <p>
 * <b>step 终结时序</b>：{@code onStepEnd} 先调 {@code handler.completeReasoning()} +
 * {@code handler.completeText()}（确保 ReasoningEnded/TextEnded 在 StepEnded 之前产出，且推理先于正文）， 再调
 * {@code session.endStep}。这与设计文档 11.3 节"TextEnded 先于 StepEnded"的顺序语义一致。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Adv as infra advisor
 *     participant SC as StreamCallbacks
 *     participant Impl as OrchestratorStreamCallbacks
 *     participant H as MessageStreamHandler
 *     participant Sess as Session 聚合根
 *     participant Bus as EventBus
 *
 *     Note over Adv: 每轮 LLM 调用前
 *     Adv->>SC: onStepStart(ctx)
 *     SC->>Impl: 调实现
 *     Impl->>Sess: startStep(agent, model) → StepStarted
 *     Impl->>H: new MessageStreamHandler(stepId)
 *     Impl->>Bus: publish(StepStarted)
 *
 *     Note over Adv: LLM 流式 chunk
 *     Adv->>SC: onTextDelta(delta)
 *     SC->>Impl: 调实现
 *     Impl->>H: onTextDelta(delta)
 *     H->>Bus: publish(TextStarted/TextDelta, live)
 *
 *     Note over Adv: LLM 输出结束
 *     Adv->>SC: onTextComplete()
 *     Impl->>H: completeText() → session.completeText → TextEnded
 *     Impl->>Bus: publish(TextEnded)
 *
 *     Note over Adv: 每轮 LLM 调用后
 *     Adv->>SC: onStepEnd(ctx)
 *     Impl->>Sess: endStep(stepId, ...) → StepEnded
 *     Impl->>Bus: publish(StepEnded)
 *     Impl->>Bus: publish(ContextUpdated)
 * ```
 * @formatter:on
 *
 * 这个callback是无奈之举，项目使用了spring ai的工具循环chatclient，它属于infra层但是它里面的编排应该是application的事情，
 * 无奈只能采用callback来回调，这样虽然编译器没有 infra依赖application，但是运行期 infra->application的依赖，导致里层依赖
 * 外层的反例,只有不使用chatclient，自己在application中写循环编排，这样才能做到分层干净彻底，现在这样做只是尽量将编排往
 * application层移，无法根除编排任务处于infra层等问题。
 *
 * @author yuemo
 */
@Slf4j
public final class OrchestratorStreamCallbacks implements StreamCallbacks {

	private final Session session;

	private final ChatContext chatContext;

	private final EventBus eventBus;

	private final TtsTriggerPolicy ttsTriggerPolicy;

	private final TtsRequester ttsRequester;

	/**
	 * 可播报文本处理器 —— 透传给 {@link MessageStreamHandler}，合成前净化 TTS 分段文本。
	 */
	private final TtsTextProcessor ttsTextProcessor;

	private final SessionId sessionId;

	/**
	 * 子 Agent 执行器 —— {@link #onInvokeSubagent} 回调时调 {@code execute} 创建子 session 并阻塞等待。
	 */
	private final AgentExecutor agentExecutor;

	/**
	 * 用户问题询问端口 —— {@link #onUserQuestionAsk} 回调时调 {@code ask} 阻塞等待用户回复。
	 */
	private final UserQuestionAskPort userQuestionAskPort;

	/**
	 * 会话仓储端口 -- 进入/退出 plan 模式后持久化会话元信息。
	 * <p>
	 * session.enterPlanMode/exitPlanMode 仅修改内存状态，需调 saveMeta 持久化到 session.json， 确保服务重启后
	 * PermissionMode 不丢失。
	 * </p>
	 */
	private final SessionRepository sessionRepository;

	/**
	 * Todo 任务清单持久化端口 —— {@link #onReadTodos}/{@link #onWriteTodos} 回调时调 load/save。
	 */
	private final TodoRepository todoRepository;

	/**
	 * 文件快照端口 —— {@link #onCreateFileSnapshot} 回调时调 {@code createSnapshot} 备份原文件内容。
	 */
	private final FileSnapshotPort fileSnapshotPort;

	/**
	 * turn 级容器 -- 提供 {@link TurnScopedCache#turnToolWhitelistHolder()} 供
	 * {@link #onSkillAllowedTools} 回调写入，以及运行时元数据（workspace/model/agent）。
	 */
	private final TurnScopedCache turnCache;

	/**
	 * 权限域委托 -- 收敛工具门禁 / 权限询问 / plan 进出，持有其专用端口
	 * {permissionService}/{permissionAskPort}/{objectMapper}，主类仅做一行转发。
	 */
	private final PermissionGate permissionGate;

	/**
	 * 模型注册表 -- 供 {@link #currentModelSelector()} 解析当前会话模型（领域规则
	 * {@code RequestRuntime.resolveModel}）。
	 */
	private final ModelRegistry modelRegistry;

	/**
	 * 工具注册中心端口 -- 供工具门禁（{@code isAllowedTool}）与 Agent 禁用判定（{@code onToolGate}）查询全量工具名。
	 */
	private final ToolRegistry toolRegistry;

	/**
	 * 内容变更协调者 -- {@link #onStepStart} 内驱动动态感知：检测 skill/agent/rules/yuemo.md 磁盘变化并重拼
	 * ChatContext 双通道 prompt，保证每个 LLM step 用最新内容（开关关闭时 no-op）。
	 */
	private final ContentReloadCoordinator contentReloadCoordinator;

	/**
	 * 当前 step 的 {@link MessageStreamHandler} 引用（per-step 创建/销毁）。
	 * <p>
	 * 单线程访问：advisor 链在单个虚拟线程上同步执行，{@code onStepStart} 写入、{@code onStepEnd}/
	 * {@code onStepFail} 清空，期间的 {@code onTextDelta}/{@code onReasoningDelta}/
	 * {@code onTextComplete}/{@code onReasoningComplete} 在同一线程读取，无需同步。
	 * </p>
	 */
	private MessageStreamHandler currentHandler;

	/**
	 * 构造编排器流式回调。
	 * <p>
	 * 由 {@code ChatStreamOrchestrator} / {@code YuemoSubagentExecutor} 在 turn 启动时构造，注入
	 * turn 内固定的 TTS 端口实例（由工厂据全局 {@code TtsProviderRegistry} 创建）与 per-session 的
	 * {@link Session}/{@link ChatContext}/{@link EventBus}。
	 * </p>
	 * <p>
	 * 权限域专用端口 {@code permissionService}/{@code permissionAskPort}/{@code objectMapper}
	 * 直接注入 {@link PermissionGate}；{@code sessionRepository} 因
	 * {@link #recordDynamicToolNames} 在主类保留一份。
	 * </p>
	 * @param session 会话聚合根（step/tool 命令方法 + 领域 ID 查询）
	 * @param chatContext 聊天上下文聚合根（maybeCompact/snapshot/白名单与工具名单查询）
	 * @param eventBus 事件总线（推送 durable + live 事件）
	 * @param ttsTriggerPolicy TTS 触发策略（TTS 禁用时为 NoOp）
	 * @param ttsRequester TTS 合成请求器（TTS 禁用时为 NoOp）
	 * @param ttsTextProcessor TTS 分段文本净化处理器（透传给 MessageStreamHandler）
	 * @param permissionAskPort 权限询问端口（PermissionGate 内部调 ask 阻塞等待）
	 * @param agentExecutor 子 Agent 执行器（onInvokeSubagent 创建子 session 并阻塞等待）
	 * @param userQuestionAskPort 用户问题询问端口（onUserQuestionAsk 调 ask 阻塞等待回复）
	 * @param sessionRepository 会话仓储端口（plan 切换/动态工具名单改写后持久化元信息）
	 * @param todoRepository Todo 任务清单持久化端口（onReadTodos/onWriteTodos）
	 * @param fileSnapshotPort 文件快照端口（onCreateFileSnapshot 备份原文件内容）
	 * @param objectMapper Jackson ObjectMapper（PermissionGate 构造询问 JSON）
	 * @param turnCache turn 级容器（运行时元数据 + turn 级工具白名单容器）
	 * @param permissionService 权限编排领域服务（PermissionGate 内调 decide）
	 * @param modelRegistry 模型注册表（currentModelSelector 解析当前会话模型）
	 * @param toolRegistry 工具注册中心（isKnownTool 判断全局工具存在性）
	 */
	public OrchestratorStreamCallbacks(Session session, ChatContext chatContext, EventBus eventBus,
			TtsTriggerPolicy ttsTriggerPolicy, TtsRequester ttsRequester, TtsTextProcessor ttsTextProcessor,
			PermissionAskPort permissionAskPort, AgentExecutor agentExecutor, UserQuestionAskPort userQuestionAskPort,
			SessionRepository sessionRepository, TodoRepository todoRepository, FileSnapshotPort fileSnapshotPort,
			ObjectMapper objectMapper, TurnScopedCache turnCache, PermissionService permissionService,
			ModelRegistry modelRegistry, ToolRegistry toolRegistry, ContentReloadCoordinator contentReloadCoordinator) {
		this.session = Objects.requireNonNull(session, "session 不能为空");
		this.chatContext = Objects.requireNonNull(chatContext, "chatContext 不能为空");
		this.eventBus = Objects.requireNonNull(eventBus, "eventBus 不能为空");
		this.ttsTriggerPolicy = Objects.requireNonNull(ttsTriggerPolicy, "ttsTriggerPolicy 不能为空");
		this.ttsRequester = Objects.requireNonNull(ttsRequester, "ttsRequester 不能为空");
		this.ttsTextProcessor = Objects.requireNonNull(ttsTextProcessor, "ttsTextProcessor 不能为空");
		this.sessionId = session.id();
		this.agentExecutor = Objects.requireNonNull(agentExecutor, "agentExecutor 不能为空");
		this.userQuestionAskPort = Objects.requireNonNull(userQuestionAskPort, "userQuestionAskPort 不能为空");
		this.sessionRepository = Objects.requireNonNull(sessionRepository, "sessionRepository 不能为空");
		this.todoRepository = Objects.requireNonNull(todoRepository, "todoRepository 不能为空");
		this.fileSnapshotPort = Objects.requireNonNull(fileSnapshotPort, "fileSnapshotPort 不能为空");
		this.turnCache = Objects.requireNonNull(turnCache, "turnCache 不能为空");
		this.modelRegistry = Objects.requireNonNull(modelRegistry, "modelRegistry 不能为空");
		this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry 不能为空");
		this.contentReloadCoordinator = Objects.requireNonNull(contentReloadCoordinator,
				"contentReloadCoordinator 不能为空");
		// 权限域专用端口收进 PermissionGate，主类不再持有这三个字段
		PermissionAskPort askPort = Objects.requireNonNull(permissionAskPort, "permissionAskPort 不能为空");
		PermissionService permService = Objects.requireNonNull(permissionService, "permissionService 不能为空");
		ObjectMapper jsonMapper = Objects.requireNonNull(objectMapper, "objectMapper 不能为空");
		this.permissionGate = new PermissionGate(permService, askPort, jsonMapper);
	}

	// ============ step 边界 ============

	@Override
	public StepStartResult onStepStart() {
		// 阶段 5：advisor 裸调 onStepStart()，由本实现调 session.startStep 分配 stepId。
		// agent/model 从 turnCache.runtime 取（不再经 advisor context 透传），与 turn
		// 启动时一致。
		// 达到 step 上限时 startStep 不再抛异常，而是仍创建收尾 step 并携带 endReason=STEP_LIMIT_REACHED，
		// 由 advisor 据此设置 tool_choice=none 让 LLM 输出最终文本。
		// contentReloadCoordinator 在取消息前做动态感知：skill/agent/rules/yuemo.md/mcp 存盘变化则 reload
		// +
		// 重拼 ChatContext 双通道 prompt，保证本 step LLM 调用即用最新（开关关闭时 no-op）。
		contentReloadCoordinator.refreshIfChanged(turnCache.runtime(), toolMode(), chatContext);
		StepStartOutcome outcome = session.startStep(turnCache.runtime().agentName(),
				turnCache.runtime().modelSelector());
		StepStarted event = outcome.started();
		StepId stepId = event.stepId();
		// 先发布 StepStarted，保证时序：StepStarted → [压缩事件] → LLM 调用
		eventBus.publish(event, sessionId);
		// 压缩自主触发（advisor 不感知压缩逻辑）：每轮 LLM 调用前检查 token 阈值，超限则压缩
		// 压缩后 ChatContext.messages 被替换为压缩基线 + 近端消息，doBeforeStream 重建 instructions 时取到最新
		// 传入 stepId：压缩事件携带触发 step，前端把压缩条嵌入该 step 内容之前
		CompactionCallbacks callbacks = buildCompactionCallbacks(session.currentTurnId(), stepId);
		chatContext.maybeCompact(session.currentTurnId(), turnCache.runtime().modelSelector(), callbacks,
				turnCache.runtime().workspace().cwd(), stepId);
		// 构造 TTS 合成上下文：通过 request 显式传递给异步合成线程（不再依赖 ThreadLocal）
		WorkspaceId workspaceId = turnCache.runtime().workspace().id();
		TtsSynthesisContext ttsCtx = new SessionTtsSynthesisContext(workspaceId, sessionId, session.parentSessionId(),
				session.currentTurnId(), stepId);
		currentHandler = new MessageStreamHandler(session, stepId, eventBus, ttsTriggerPolicy, ttsRequester,
				ttsTextProcessor, ttsCtx);
		return new StepStartResult(stepId, outcome.endReason());
	}

	@Override
	public List<ChatContextMessage> currentContextMessages() {
		// 返回 per-request 唯一事实源的 LLM 上下文消息列表，供 infra 层 advisor 重建 instructions。
		// 消息拼装规则内聚在 ChatContext 聚合根内，本端口只返回拼装结果，不暴露 ChatContext 聚合根本身。
		// 替代原从 context Map 按 CTX_CHAT_CONTEXT 魔法 key 取 ChatContext 的技术耦合。
		return chatContext.contextMessages();
	}

	@Override
	public Set<String> resolveLoadedToolNames() {
		// 纯查询：返回 ChatContext 内聚 ToolStore 的完整已加载名单（固定在前 + 动态装载保序在后，去重由 ToolStore 保证）。
		// 供编排层在 chatStream 初始注入与 advisor 在每轮 doBeforeStream 整体物化为 ToolCallback 数组放入
		// ChatOptions——工具的「是否已加载」判定、去重与加载顺序规则内聚在领域对象 ToolStore，调用方不再自行拼接。
		return chatContext.loadedToolNames();
	}

	@Override
	public boolean isLoadedTool(String toolName) {
		// 纯查询（无 ToolStore 初始化副作用）：经 ChatContext 内聚查询「固定注入 ∪ 搜索模式动态装载」的已加载集
		// （与 resolveLoadedToolNames 注入 tools 数组的工具完全一致），供 SearchTools/SearchExtraTools/
		// ExecuteExtraTool 判断目标工具是否已加载（已加载则提示直接调用、勿中转/勿发现），避免 infra 层重复实现
		// 已加载判定导致口径漂移。
		return chatContext.isLoadedTool(toolName);
	}

	@Override
	public ToolMode toolMode() {
		// 暴露当前会话的工具管理模式，供 advisor 判断是否 SEARCH 模式（仅 SEARCH 需修改 tools 数组，
		// ALL/HIDDEN 保持 tools 前缀冻结）。
		return session.toolMode();
	}

	@Override
	public Set<String> recordDynamicToolNames(Set<String> toolNames) {
		// 由 SearchToolsToolExecutor 在发现后调用：记录动态装载工具名到 ToolStore。
		// 返回值即变更信号：recordDynamicToolNames 内部原子合并，有真实合并返回合并后全量动态名单（保序），
		// 无变化返回 null——据此驱动落盘与事件，替代原先「先读快照再比较」的双重变更检测。
		Set<String> merged = chatContext.recordDynamicToolNames(toolNames);
		if (merged == null) {
			return null;
		}
		// 规则（去重 + 保序 + 是否已加载判定）内聚在 ToolStore，Session 只做被动持久化存储：
		// 把 ToolStore 产出的全量有序名单整体存入聚合根并落盘——重启后 ChatContext 初始化时预装载，
		// 同一 session 免重复搜索；replaceDynamicToolNames 返回 true 表示名单真实变化。
		if (session.replaceDynamicToolNames(List.copyOf(merged))) {
			sessionRepository.saveMeta(session);
		}
		// 动态装载集合真实变化（SEARCH 模式）→ 推送 ContextUpdated(TOOLS)，
		// 前端据此按 TOOLS 模块增量拉取，实时刷新「已加载工具」区块（快照 + SSE 动态更新方案）。
		publishContextUpdated(Set.of(ChangedSection.TOOLS));
		return merged;
	}

	@Override
	public boolean isAllowedTool(String toolName) {
		// 纯查询：白名单判断统一走领域值对象 ToolWhitelist.allows（单一事实源），供
		// SearchExtraTools 按白名单过滤搜索结果、ExecuteExtraTool 委托前按白名单拦截——
		// 受限子 Agent 无法发现/中转调用白名单外工具。与 onToolGate 白名单门禁口径一致。
		return chatContext.isAllowedTool(toolName);
	}

	@Override
	public Set<String> resolveAllowedToolNames() {
		// 纯查询：返回会话白名单工具全集（领域值对象 ToolWhitelist.allowedToolNames），
		// 供 SearchExtraTools 直接取允许集做发现校验/搜索语料，替代 infra 层依赖注册中心自行
		// 「全量 ∖ 白名单」过滤——白名单本身就是「当前会话允许使用的工具列表」，口径与 isAllowedTool 一致。
		return chatContext.allowedToolNames();
	}

	@Override
	public boolean isKnownTool(String toolName) {
		// 纯查询：全局工具注册表存在性判断（内置 + MCP 统一口径），供 ParallelToolCallingManager
		// 在未注册回调时区分「合法隐藏工具未装载」与「真未注册」——工具存在但未注入 tools 数组时，
		// 按当前 ToolMode 引导 LLM 走正确的装载/中转路径，而非报裸「未注册回调」。
		return toolRegistry.allToolNames().contains(toolName);
	}

	@Override
	public PermissionMode currentPermissionMode() {
		return session.permissionMode();
	}

	@Override
	public Workspace currentWorkspace() {
		// 工作区聚合根由 turn 级容器承载，infra 层经端口取，不再经 ToolContext Map 强转透传
		return turnCache.runtime().workspace();
	}

	@Override
	public SessionId currentSessionId() {
		// 当前会话 ID 由聚合根持有，infra 层经端口取，用于工具输出落盘到 per-session 目录
		return sessionId;
	}

	@Override
	public int currentSubagentDepth() {
		// 子 Agent 递归深度由 turn 级容器承载，infra 层经端口取，不再经 ToolContext Map 强转透传
		return turnCache.runtime().subagentDepth();
	}

	@Override
	public ModelSelector currentModelSelector() {
		// 模型解析是领域规则（RequestRuntime.resolveModel），经端口暴露给 gateway，gateway 不再持有 runtime 形参
		return turnCache.runtime().resolveModel(modelRegistry);
	}

	@Override
	public void onSkillAllowedTools(String skillName, Collection<String> allowedTools) {
		// 命令式回调：infra 上报 skill 声明的免询问工具，本层负责写入 turn 级白名单，
		// 领域实体 TurnToolWhitelistHolder 只在 application 层被变更。
		turnCache.turnToolWhitelistHolder().addAll(allowedTools);
	}

	@Override
	public void onStepEnd(StepEndContext ctx) {
		// 迟到回调防护：取消/异常终结后 turn 已终结（activeTurn=null），工具线程收尾触发的
		// onStepEnd 直接跳过（对齐 onStepFail 的 null-guard 模式），避免向已终结聚合根发命令抛
		// IllegalStateException。悬空 tool_calls 的消息序列修复由 MessageStore 读路径承担（见其 javadoc）。
		if (session.currentStepId() == null) {
			log.warn("[STREAM] onStepEnd 无进行中的 step（turn 已终结，多为用户取消后的迟到回调），跳过 endStep");
			return;
		}
		// 先 complete Text/Reasoning，确保 TextEnded/ReasoningEnded 在 StepEnded 之前产出
		// （设计文档 11.3 节顺序语义：TextEnded 先于 StepEnded）
		completeCurrentHandlerSafely();
		// 先读 currentStepId()（endStep 内部会置空 currentStep），再调 endStep 终结
		StepId stepId = session.currentStepId();
		StepEnded event = session.endStep(stepId, ctx.finish(), ctx.cost(), ctx.tokens(), ctx.files());
		// 记录本次 LLM 调用的真实 input tokens 锚点，供压缩引擎下次 doBeforeStream 作粗筛基准。
		// 放在 publish 之前记录：此时 MessageStore 尚未写入本次 assistant 输出，
		// 锚点消息条数作为增量基准，下次 maybeCompact 会把本次输出一并计入增量估算。
		chatContext.recordLlmInput(ctx.tokens());
		eventBus.publish(event, sessionId);
		currentHandler = null;
		publishContextUpdated(Set.of(ChangedSection.MESSAGES));
	}

	@Override
	public void onStepFail(StepFailContext ctx) {
		completeCurrentHandlerSafely();
		StepId stepId = session.currentStepId();
		if (stepId == null) {
			// 初始化失败发生在 step 创建之前（如 ChatClient 未预构建/模型被 apiKey 缺失跳过），无 step 可标记。
			// 跳过 failStep 避免二次崩溃（Turn.requireStep 对 null 抛"step 不存在"），真实错误由 gateway 侧
			// completion.completeExceptionally → wireCompletion 的 TurnFailed 兜底上抛给前端。
			log.warn("[STREAM] onStepFail 无进行中的 step（初始化失败），跳过 failStep: {}", ctx.error().message());
			currentHandler = null;
			return;
		}
		StepFailed event = session.failStep(stepId, ctx.error());
		eventBus.publish(event, sessionId);
		currentHandler = null;
	}

	// ============ 工具生命周期 ============

	@Override
	public void onToolStart(ToolStartContext ctx) {
		// 迟到回调防护：turn 已终结（用户取消）时跳过，不向已终结聚合根发 startToolCall
		if (session.currentStepId() == null) {
			log.warn("[STREAM] onToolStart 迟到回调（turn 已终结，用户取消），跳过: tool={}", ctx.tool());
			return;
		}
		ToolStarted event = session.startToolCall(session.currentStepId(), ctx.callId(), ctx.tool(), ctx.input(),
				ctx.provider());
		eventBus.publish(event, sessionId);
	}

	@Override
	public void onToolSuccess(ToolSuccessContext ctx) {
		// 迟到回调防护：turn 已终结（用户取消）时跳过，不向已终结聚合根发 finishToolCall
		if (session.currentStepId() == null) {
			log.warn("[STREAM] onToolSuccess 迟到回调（turn 已终结，用户取消），跳过: callId={} tool={}", ctx.callId(), ctx.tool());
			return;
		}
		ToolSuccess event = session.finishToolCall(session.currentStepId(), ctx.callId(), ctx.tool(), ctx.result(),
				ctx.provider());
		eventBus.publish(event, sessionId);
		// 工具结果加入 MessageStore → messages 变化，推送 ContextUpdated 让前端更新上下文统计
		publishContextUpdated(Set.of(ChangedSection.MESSAGES));
	}

	@Override
	public void onToolFail(ToolFailContext ctx) {
		// 迟到回调防护：turn 已终结（用户取消）时跳过，不向已终结聚合根发 failToolCall
		if (session.currentStepId() == null) {
			log.warn("[STREAM] onToolFail 迟到回调（turn 已终结，用户取消），跳过: callId={} tool={}", ctx.callId(), ctx.tool());
			return;
		}
		ToolFailed event = session.failToolCall(session.currentStepId(), ctx.callId(), ctx.tool(), ctx.error(),
				ctx.provider());
		eventBus.publish(event, sessionId);
		// 工具失败结果加入 MessageStore → messages 变化，推送 ContextUpdated 让前端更新上下文统计
		publishContextUpdated(Set.of(ChangedSection.MESSAGES));
	}

	@Override
	public void onToolTruncate(ToolTruncateContext ctx) {
		ToolTruncated event = session.truncateToolCall(session.currentStepId(), ctx.callId(), ctx.toolName(),
				ctx.arguments(), ctx.finishReason(), ctx.reasonDesc());
		eventBus.publish(event, sessionId);
		// ToolTruncated 落盘但不进入 ChatContext，messages 不变，不推 ContextUpdated
	}

	@Override
	public void onOutputTruncated() {
		// 输出截断（finish=length/pause_turn）：标记当前 turn 终结原因 OUTPUT_TRUNCATED，
		// 供 turn 终结时以该 reason 产出 TurnEnded，前端据此显示"继续"按钮。
		// 无条件触发：含纯文本截断无 tool call 的场景（先到先得，STEP_LIMIT_REACHED 优先）
		session.markOutputTruncated();
	}

	// ============ 流式增量 ============

	@Override
	public void onTextDelta(String delta) {
		MessageStreamHandler handler = currentHandler;
		if (handler == null) {
			log.warn("[OrchestratorStreamCallbacks] onTextDelta 时无活跃 handler，忽略 | sessionId={}", sessionId);
			return;
		}
		handler.onTextDelta(delta);
	}

	@Override
	public void onReasoningDelta(String reasoningKey, String delta) {
		MessageStreamHandler handler = currentHandler;
		if (handler == null) {
			log.warn("[OrchestratorStreamCallbacks] onReasoningDelta 时无活跃 handler，忽略 | sessionId={}", sessionId);
			return;
		}
		// 推理增量无条件解析并推送前端展示（链路1）。是否把推理作为上下文回传给 LLM（链路2）由
		// infra 层 YuemoToolCallingAdvisor 按当前模型 pushReasoningToLlm 开关独立判定，与本方法解耦。
		// reasoningKey 透传给 Handler，随 ReasoningEnded 持久化，保证回传时 key 与解析 key 一致。
		handler.onReasoningDelta(reasoningKey, delta);
	}

	@Override
	public void onTextComplete() {
		MessageStreamHandler handler = currentHandler;
		if (handler == null) {
			log.warn("[OrchestratorStreamCallbacks] onTextComplete 时无活跃 handler，忽略 | sessionId={}", sessionId);
			return;
		}
		handler.completeText();
	}

	@Override
	public void onReasoningComplete() {
		MessageStreamHandler handler = currentHandler;
		if (handler == null) {
			log.warn("[OrchestratorStreamCallbacks] onReasoningComplete 时无活跃 handler，忽略 | sessionId={}", sessionId);
			return;
		}
		// 无条件闭合推理段：onReasoningDelta 已无条件解析并发出 ReasoningStarted/ReasoningDelta，
		// 此处同步产出 ReasoningEnded 保证推理事件流闭合（无 ReasoningStarted 悬空）。
		handler.completeReasoning();
	}

	@Override
	public void onStreamReset() {
		MessageStreamHandler handler = currentHandler;
		if (handler == null) {
			log.warn("[OrchestratorStreamCallbacks] onStreamReset 时无活跃 handler，忽略 | sessionId={}", sessionId);
			return;
		}
		handler.reset();
	}

	// ============ 领域委托回调（infra 层不接触领域 ID，由本实现从 session 查询） ============

	/**
	 * 工具执行门禁 -- 决策逻辑收敛在 {@link PermissionGate#gate}，本方法仅做转发。
	 */
	@Override
	public ToolGateResult onToolGate(String toolCallId, String toolName, String inputJson, String permissionInput,
			String toolPath, Optional<ToolCategory> toolCategory) {
		return permissionGate.gate(toolCallId, toolName, inputJson, permissionInput, toolPath, toolCategory);
	}

	/**
	 * 发起权限询问并阻塞等待用户决策 -- 收敛在 {@link PermissionGate#askPermission}，本方法仅做转发。
	 */
	@Override
	public PermissionEffect onPermissionAsk(String toolCallId, String toolName, String inputJson) {
		return permissionGate.askPermission(toolCallId, toolName, inputJson);
	}

	/**
	 * 调度子 Agent 执行并阻塞等待结果。
	 * <p>
	 * 从 session 查询所有领域 ID（parentSessionId/parentTurnId/rootTurnId/parentStepId），构造
	 * {@link AgentExecutor#execute} 调用。替代原 {@code InvokeAgentToolExecutor.executeInvoke}
	 * 直接调 AgentExecutor + 从 ToolContext 透传 rootTurnId/parentStepId 的路径。
	 * </p>
	 * <p>
	 * rootTurnId 语义：main agent 场景（parentInfo=null）rootTurnId=当前 turnId；subagent 场景
	 * rootTurnId=parentInfo.rootTurnId()（始终指向最顶层主 session 的 turnId，供文件快照级联回滚）。
	 * </p>
	 */
	@Override
	public SubagentResult onInvokeSubagent(AgentDefinition agent, String prompt, ToolWhitelist toolWhitelist, int depth,
			CompletableFuture<Void> parentCancellation) {
		Workspace workspace = turnCache.runtime().workspace();
		TurnId currentTurnId = session.currentTurnId();
		StepId parentStepId = session.currentStepId();
		// main agent 场景：rootTurnId = 当前 turnId；subagent 场景：rootTurnId =
		// parentInfo.rootTurnId()
		// （始终指向最顶层主 session 的 turnId，供文件快照级联回滚）
		ParentInfo parentInfo = session.parentInfo();
		TurnId rootTurnId = (parentInfo != null) ? parentInfo.rootTurnId() : currentTurnId;
		SessionId parentSessionId = sessionId;
		TurnId parentTurnId = currentTurnId;
		// permissionMode 和 mainModel 由 session 自查，不再经 ToolContext 透传
		PermissionMode permissionMode = session.permissionMode();
		ModelSelector mainModel = session.model();
		log.info(
				"[OrchestratorStreamCallbacks] 调用子 Agent: parentSession={} parentTurn={} rootTurn={} parentStep={} agent={} depth={}",
				parentSessionId, parentTurnId, rootTurnId, parentStepId, agent.name(), depth);
		return agentExecutor.execute(agent, prompt, parentSessionId, parentTurnId, rootTurnId, parentStepId, workspace,
				permissionMode, mainModel, toolWhitelist, depth, session.toolMode(), parentCancellation);
	}

	@Override
	public PermissionEffect onEnterPlan(String toolCallId) {
		return permissionGate.enterPlan(toolCallId);
	}

	@Override
	public PermissionEffect onExitPlan(String toolCallId) {
		return permissionGate.exitPlan(toolCallId);
	}

	@Override
	public Map<String, String> onUserQuestionAsk(String questionsJson) {
		Workspace workspace = turnCache.runtime().workspace();
		TurnId turnId = session.currentTurnId();
		StepId stepId = session.currentStepId();
		ParentInfo parentInfo = session.parentInfo();
		SessionId askSessionId = (parentInfo != null) ? parentInfo.parentSessionId() : sessionId;
		SessionId childSessionId = (parentInfo != null) ? sessionId : null;
		try {
			return userQuestionAskPort.ask(askSessionId, childSessionId, workspace, turnId, stepId, questionsJson);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			log.warn("[OrchestratorStreamCallbacks] 用户问题询问被中断，返回空 Map");
			return Map.of();
		}
		catch (Exception e) {
			log.warn("[OrchestratorStreamCallbacks] 用户问题询问异常：{}，返回空 Map", e.getMessage());
			return Map.of();
		}
	}

	@Override
	public List<TodoItem> onReadTodos() {
		WorkspaceId workspaceId = turnCache.runtime().workspace().id();
		try {
			return todoRepository.load(workspaceId, sessionId);
		}
		catch (Exception e) {
			log.warn("[OrchestratorStreamCallbacks] 读取 todos 失败：{}，返回空列表", e.getMessage());
			return List.of();
		}
	}

	@Override
	public void onWriteTodos(List<TodoItem> todos) {
		WorkspaceId workspaceId = turnCache.runtime().workspace().id();
		try {
			todoRepository.save(workspaceId, sessionId, todos);
		}
		catch (Exception e) {
			// 包装为 RuntimeException 让 Executor 走 failure 路径
			throw new RuntimeException("保存 todos 失败: " + e.getMessage(), e);
		}
	}

	@Override
	public SnapshotId onCreateFileSnapshot(String originalFilePath) {
		WorkspaceId workspaceId = turnCache.runtime().workspace().id();
		TurnId currentTurnId = session.currentTurnId();
		ParentInfo parentInfo = session.parentInfo();
		// main agent 场景：rootTurnId = 当前 turnId；subagent 场景：rootTurnId =
		// parentInfo.rootTurnId()
		// （始终指向最顶层主 session 的 turnId，供文件快照级联回滚）
		TurnId rootTurnId = (parentInfo != null) ? parentInfo.rootTurnId() : currentTurnId;
		return fileSnapshotPort.createSnapshot(originalFilePath, workspaceId, currentTurnId, rootTurnId, sessionId);
	}

	// ============ 私有方法 ============

	/**
	 * 安全调用当前 Handler 的 completeReasoning + completeText（先推理后正文，与自然流序一致）。
	 * <p>
	 * step 失败路径（{@link #onStepFail}）或 step 结束路径（{@link #onStepEnd}）调用前， Handler 可能未创建 （如
	 * step 启动失败）或已完成。Handler 内部已保证幂等（{@code completeText} 仅在 {@code textStarted=true} 时产出
	 * TextEnded，{@code completeReasoning} 同理），本方法额外判空避免 NPE。
	 * </p>
	 */
	private void completeCurrentHandlerSafely() {
		MessageStreamHandler handler = currentHandler;
		if (handler == null) {
			return;
		}
		try {
			// 先闭合推理段再闭合正文段：保证 ReasoningEnded 先于 TextEnded 产出，
			// 供 MessageStore 在 TextEnded 分支消费该 step 暂存的 reasoning 并挂接。
			handler.completeReasoning();
			handler.completeText();
		}
		catch (Exception e) {
			log.error("[OrchestratorStreamCallbacks] 完成 Handler 文本/推理时异常 | sessionId={}", sessionId, e);
		}
	}

	/**
	 * 推送 ContextUpdated 事件（live-only），携带 ChatContext 最新快照。
	 * <p>
	 * 通过 {@link EventBus#publish} 单入口推送，EventBus 内部根据 durable=false 决定不落盘但 SSE 推送。 前端
	 * 收到后更新上下文进度条（token 数 / 阈值 / 消息条数 / 压缩状态），并按 {@code changedSections} 拉取对应分区详情。
	 * </p>
	 * @param changedSections 本次结构变化的模块标记集合（null 表示仅统计变化，前端无需刷新详情）
	 */
	private void publishContextUpdated(Set<ChangedSection> changedSections) {
		ChatContextSnapshot snapshot = chatContext.snapshot(turnCache.runtime().modelSelector());
		eventBus.publish(new ContextUpdated(sessionId, snapshot, changedSections, Instant.now()), sessionId);
	}

	/**
	 * 构造压缩回调实现 —— 把 {@link ChatContext#maybeCompact} 内部的压缩进度回调转换为
	 * {@link CompactionStarted}/{@link CompactionEnded} 事件推送到 EventBus。
	 * <p>
	 * 压缩事件不走 Session 聚合根（ChatContext 是独立聚合根，与 Session 平级）。CompactionStarted/Ended
	 * 由本回调直接通过 {@link EventBus#publish} 推送，durable=true 落盘 + SSE + 同步通知。
	 * </p>
	 * <p>
	 * stepId 是编排层（application）概念，CompactionEngine（domain）不感知，故不在
	 * {@link CompactionCallbacks} 接口上透传，而是由本方法捕获后填入压缩事件，供前端把压缩条 嵌入对应 step
	 * 内容之前。手动压缩路径不走本方法（其 stepId 为 null）。
	 * </p>
	 * @param turnId 当前 turn ID（压缩事件归属）
	 * @param stepId 触发压缩的 step ID（自动压缩=当前 step）
	 * @return 压缩回调实现
	 */
	private CompactionCallbacks buildCompactionCallbacks(TurnId turnId, StepId stepId) {
		return new CompactionCallbacks() {
			@Override
			public void onStarted(CompactionId compactionId) {
				eventBus.publish(new CompactionStarted(sessionId, turnId, stepId, compactionId,
						CompactionReason.AUTO.code(), Instant.now()), sessionId);
			}

			@Override
			public void onEnded(String summary, CompactionId compactionId, Long tailStartSeq) {
				eventBus.publish(new CompactionEnded(sessionId, turnId, stepId, compactionId,
						CompactionReason.AUTO.code(), summary, tailStartSeq, Instant.now()), sessionId);
				// 压缩完成后 messages 被替换为压缩基线 + 近端消息，推送 ContextUpdated 让前端更新上下文统计
				publishContextUpdated(Set.of(ChangedSection.MESSAGES));
			}
		};
	}

	// ============ 权限域委托（工具门禁 / 权限询问 / plan 进出） ============

	/**
	 * 权限域组合体 -- 收敛工具门禁、权限询问与 plan 模式进出的全部决策编排，持有其专用端口
	 * {permissionService}/{permissionAskPort}/{objectMapper}，主类仅做一行转发以降低本身职责宽度。
	 * <p>
	 * 非静态内部类：直接访问外层
	 * {@code session}/{@code sessionId}/{@code chatContext}/{@code turnCache}/
	 * {@code sessionRepository} 状态，无需重复持有引用。
	 * </p>
	 */
	private final class PermissionGate {

		private final PermissionService permissionService;

		private final PermissionAskPort permissionAskPort;

		private final ObjectMapper objectMapper;

		private PermissionGate(PermissionService permissionService, PermissionAskPort permissionAskPort,
				ObjectMapper objectMapper) {
			this.permissionService = permissionService;
			this.permissionAskPort = permissionAskPort;
			this.objectMapper = objectMapper;
		}

		/**
		 * 工具执行门禁 -- 在工具实际执行前做白名单门禁+权限决策+turn 级白名单检查+路径安全预检查+权限询问。
		 * <p>
		 * 决策流程：
		 * </p>
		 * <ol>
		 * <li>session 级白名单门禁：工具不在当前会话白名单内直接拒绝（覆盖普通工具与 ExecuteExtraTool 中转目标）</li>
		 * <li>PermissionService.decide 做状态机+规则匹配，返回 guardDecision 与 finalDecision</li>
		 * <li>finalDecision 为 Ask 时检查 turn 级白名单，命中升级为 Allow（安全兜底：仅升级 Ask，不覆盖 Deny）</li>
		 * <li>Deny -> 直接拒绝；Ask -> 调 {@link #askPermission} 阻塞询问；Allow -> 路径安全预检查</li>
		 * <li>路径越权复用 guardDecision：用户已确认/Allow 则 bypass，Deny 拒绝，Ask 再询问</li>
		 * </ol>
		 */
		ToolGateResult gate(String toolCallId, String toolName, String inputJson, String permissionInput,
				String toolPath, Optional<ToolCategory> toolCategory) {
			// session 级白名单门禁：工具不在当前会话白名单内直接拒绝。
			if (!chatContext.isAllowedTool(toolName)) {
				String reason = "工具 '" + toolName + "' 不在当前会话允许的工具白名单内，禁止执行";
				log.warn("[ToolGate] toolCallId={} tool={} 白名单门禁拒绝 | sessionId={}", toolCallId, toolName, sessionId);
				return ToolGateResult.deny(reason, ToolResultCode.PERMISSION_DENIED.code());
			}

			// 1. 权限决策（PermissionService 编排：状态机 + 规则匹配）
			PermissionMode mode = session.permissionMode();
			Workspace workspace = turnCache.runtime().workspace();
			AgentDefinition agent = turnCache.runtime().agent();
			PermissionService.DecisionResult decisionResult = permissionService.decide(workspace, agent, mode,
					toolCategory, toolName, permissionInput);
			PermissionDecision decision = decisionResult.finalDecision();
			PermissionDecision guardDecision = decisionResult.guardDecision();

			// 2. turn 级白名单检查：skill 的 allowedTools 声明命中时把 Ask 升级为 Allow（仅升级，不覆盖 Deny）
			if (decision instanceof PermissionDecision.Ask) {
				TurnToolWhitelistHolder whitelistHolder = turnCache.turnToolWhitelistHolder();
				if (whitelistHolder.contains(toolName)) {
					decision = new PermissionDecision.Allow("skill allowedTools 白名单放行");
				}
			}

			// 3. 三分支处理：Deny -> 拒绝；Ask -> 询问用户；Allow -> 路径安全预检查
			if (decision instanceof PermissionDecision.Deny denyDecision) {
				return ToolGateResult.deny(denyDecision.reason(), denyDecision.errorCode());
			}

			boolean userApproved = false;
			if (decision instanceof PermissionDecision.Ask) {
				PermissionEffect userDecision = askPermission(toolCallId, toolName, inputJson);
				if (userDecision != PermissionEffect.ALLOW) {
					return ToolGateResult.deny("用户拒绝或权限询问超时，工具执行被取消", "PERMISSION_DENIED_BY_USER");
				}
				userApproved = true;
			}

			// 4. 路径安全预检查（仅 DomainToolCallbackAdapter 的工具有 toolPath）
			if (toolPath != null && !toolPath.isBlank() && workspace != null) {
				try {
					Path resolved = workspace.resolvePath(toolPath);
					workspace.checkPathSafety(resolved);
				}
				catch (SecurityException e) {
					// 路径越权：复用 guardDecision 决策
					if (userApproved) {
						log.info("[ToolGate] toolCallId={} tool={} 路径越权 [{}] 外层已获用户确认，bypass", toolCallId, toolName,
								toolPath);
						return ToolGateResult.proceed();
					}
					if (guardDecision instanceof PermissionDecision.Allow) {
						log.info("[ToolGate] toolCallId={} tool={} 路径越权 [{}] 决策 Allow，bypass", toolCallId, toolName,
								toolPath);
						return ToolGateResult.proceed();
					}
					if (guardDecision instanceof PermissionDecision.Deny denyGuard) {
						String pathReason = "路径越权 [" + toolPath + "]: " + denyGuard.reason();
						return ToolGateResult.deny(pathReason, denyGuard.errorCode());
					}
					// Ask -> 询问用户
					PermissionEffect pathDecision = askPermission(toolCallId, toolName, inputJson);
					if (pathDecision != PermissionEffect.ALLOW) {
						return ToolGateResult.deny("用户拒绝路径越权访问或询问超时 [path=" + toolPath + "]",
								"PERMISSION_DENIED_BY_USER");
					}
				}
			}

			return ToolGateResult.proceed();
		}

		/**
		 * 发起权限询问并阻塞等待用户决策。
		 * <p>
		 * 从 session 查询 sessionId/turnId/stepId；subagent 场景（{@code parentInfo} 非空）询问事件推送到父
		 * SSE（askSessionId=父 sid、childSessionId=当前 sid），main agent 场景推送到当前 session SSE。
		 * </p>
		 */
		PermissionEffect askPermission(String toolCallId, String toolName, String inputJson) {
			Workspace workspace = turnCache.runtime().workspace();
			TurnId turnId = session.currentTurnId();
			StepId stepId = session.currentStepId();
			ParentInfo parentInfo = session.parentInfo();
			SessionId askSessionId = (parentInfo != null) ? parentInfo.parentSessionId() : sessionId;
			SessionId childSessionId = (parentInfo != null) ? sessionId : null;
			try {
				return permissionAskPort.ask(askSessionId, childSessionId, workspace, turnId, stepId,
						ToolCallId.of(toolCallId), toolName, inputJson);
			}
			catch (Exception e) {
				log.warn("[OrchestratorStreamCallbacks] 权限询问异常 toolCallId={} tool={}：{}，按 Deny 处理", toolCallId,
						toolName, e.getMessage());
				return PermissionEffect.DENY;
			}
		}

		/**
		 * 进入 plan 模式：权限询问 + 切换 PermissionMode 到 PLAN。
		 */
		PermissionEffect enterPlan(String toolCallId) {
			return doPlan(toolCallId, ToolType.PLAN_ENTER.toolName(), "是否进入 plan 模式进行任务规划？", true);
		}

		/**
		 * 退出 plan 模式：权限询问 + 恢复 PermissionMode 到 prePlanMode。
		 */
		PermissionEffect exitPlan(String toolCallId) {
			return doPlan(toolCallId, ToolType.EXIT_PLAN_MODE.toolName(), "是否退出 plan 模式并开始执行？", false);
		}

		/**
		 * plan 进出共用模板 -- 从 session 查询会话 ID 路由询问，ALLOW 后按 enter 分支切换 PermissionMode
		 * 并持久化会话元信息；异常返回 DENY（不抛出，让 Executor 走"用户拒绝"路径）。
		 */
		private PermissionEffect doPlan(String toolCallId, String toolName, String question, boolean enter) {
			Workspace workspace = turnCache.runtime().workspace();
			TurnId turnId = session.currentTurnId();
			StepId stepId = session.currentStepId();
			ParentInfo parentInfo = session.parentInfo();
			SessionId askSessionId = (parentInfo != null) ? parentInfo.parentSessionId() : sessionId;
			SessionId childSessionId = (parentInfo != null) ? sessionId : null;
			String tag = enter ? "[PLAN-ENTER]" : "[PLAN-EXIT]";
			try {
				String inputJson = objectMapper.writeValueAsString(Map.of("question", question));
				PermissionEffect decision = permissionAskPort.ask(askSessionId, childSessionId, workspace, turnId,
						stepId, ToolCallId.of(toolCallId), toolName, inputJson);
				if (decision != PermissionEffect.ALLOW) {
					log.info("{} session={} tool={} 用户拒绝", tag, sessionId, toolName);
					return PermissionEffect.DENY;
				}
				if (enter) {
					session.enterPlanMode();
					chatContext.setPermissionMode(PermissionMode.PLAN);
				}
				else {
					session.exitPlanMode();
					chatContext.setPermissionMode(session.permissionMode());
					chatContext.triggerExitNotification();
				}
				sessionRepository.saveMeta(session);
				log.info("{} session={} tool={} 已{} plan 模式", tag, sessionId, toolName, enter ? "进入" : "退出");
				return PermissionEffect.ALLOW;
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				log.warn("{} session={} tool={} 提问被中断", tag, sessionId, toolName);
				return PermissionEffect.DENY;
			}
			catch (Exception e) {
				log.warn("{} session={} tool={} 异常：{}，按 Deny 处理", tag, sessionId, toolName, e.getMessage());
				return PermissionEffect.DENY;
			}
		}

	}

}
