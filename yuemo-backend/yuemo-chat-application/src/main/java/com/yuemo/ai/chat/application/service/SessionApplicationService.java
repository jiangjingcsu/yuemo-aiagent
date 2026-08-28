package com.yuemo.ai.chat.application.service;

import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;

import lombok.extern.slf4j.Slf4j;

import com.yuemo.ai.chat.application.command.AdmitPromptCommand;
import com.yuemo.ai.chat.application.command.CreateSessionCommand;
import com.yuemo.ai.chat.application.event.EventBus;
import com.yuemo.ai.chat.application.query.SessionProjector;
import com.yuemo.ai.chat.application.result.AdmittedResult;
import com.yuemo.ai.chat.application.result.ContextResult;
import com.yuemo.ai.chat.application.result.SessionResult;
import com.yuemo.ai.chat.application.result.TurnListResult;
import com.yuemo.ai.chat.application.result.TurnMutationResult;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.ChangedSection;
import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolDescription;
import com.yuemo.ai.chat.domain.model.chatcontext.AgentOrModelSwitchContext;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextSnapshot;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.model.session.event.CompactionEnded;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.PromptAdmitted;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.message.MessagePart;
import com.yuemo.ai.chat.domain.model.session.message.PromptPartsResolver;
import com.yuemo.ai.chat.domain.model.session.message.TurnPage;
import com.yuemo.ai.chat.domain.model.session.usage.SessionUsage;
import com.yuemo.ai.chat.domain.model.session.usage.UsageSnapshot;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.gateway.AgentResolver;
import com.yuemo.ai.chat.domain.port.gateway.AudioFilePort;
import com.yuemo.ai.chat.domain.port.gateway.ChatContextAssembler;
import com.yuemo.ai.chat.domain.port.gateway.ChatContextInitializer;
import com.yuemo.ai.chat.domain.port.gateway.ChatStreamHandle;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.SessionCommandHandler;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;
import com.yuemo.ai.chat.domain.port.registry.ModelRegistry;
import com.yuemo.ai.chat.domain.port.registry.SkillRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;
import com.yuemo.ai.chat.domain.port.repository.SessionStorageCleaner;
import com.yuemo.ai.chat.domain.port.repository.TodoRepository;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.domain.port.snapshot.FileSnapshotPort;
import com.yuemo.ai.chat.domain.port.sandbox.SandboxStatusPort;
import com.yuemo.ai.chat.domain.port.store.EventStore;

import reactor.core.publisher.Flux;

import org.springframework.stereotype.Component;

/**
 * 会话应用服务 —— prompt admit + 事件流编排的核心。
 * <p>
 * 职责：编排用例，协调领域对象与端口。不直接管理事件持久化/sink/seq（统一委托给
 * {@link EventBus}）。chatStream 启动链路委托给 {@link ChatStreamOrchestrator}，
 * agent/model 切换时通过 {@link ChatContextAssembler#reloadForSwitch} 重算非事件流组件
 * 并委托 applyAgentOrModelSwitch 通知 per-session ChatContext，
 * per-session 运行时状态由 {@link SessionRuntimeRegistry} 管理。
 * </p>
 * <p>
 * 核心机制：
 * </p>
 * <ul>
 * <li><b>prompt admit 模式</b>：POST /prompt 同步返回 messageId，异步触发 chatStream</li>
 * <li><b>对齐 opencode 真两段式</b>：admit 同步段产 PromptAdmitted，promote（Prompted）由异步段
 * doStart 产出</li>
 * <li><b>繁忙直接拒绝</b>：tryAcquireBusy 失败时抛 {@link BusinessException}({@link AppError#SESSION_BUSY})</li>
 * <li><b>事件发布统一</b>：EventBus.publish/publishBatch 原子完成持久化 + 事件总线推送</li>
 * </ul>
 * <p>
 * prompt admit 流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant PC as PromptController
 *     participant APP as SessionApplicationService
 *     participant RT as SessionRuntimeEntry
 *     participant Sess as Session
 *     participant ES as EventBus
 *     participant ORC as ChatStreamOrchestrator
 *
 *     PC->>APP: admitPrompt(sessionId, cmd)
 *     APP->>RT: tryAcquireBusy → false? throw BusinessException(SESSION_BUSY)
 *     APP->>Sess: admitPrompt(prompt) → PromptAdmitted
 *     APP->>ES: publishBatch(PromptAdmitted)
 *     APP->>ORC: start(sessionId, session, cmd, messageId, ...)
 *     APP-->>PC: AdmittedResult{messageId}
 *
 *     Note over ORC: 异步 doStart
 *     ORC->>Sess: appendUserMessage(messageId, prompt) → Prompted
 *     ORC->>ES: publishBatch(Prompted)
 *     ORC->>GW: chatStream(...)
 *     loop 事件流
 *         ORC->>ES: publish(event)
 *     end
 *     ORC->>RT: releaseBusy
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public final class SessionApplicationService {

	private final SessionRepository sessionRepository;

	private final WorkspaceRepository workspaceRepository;

	private final EventBus eventBus;

	private final ModelRegistry modelRegistry;

	private final AgentRegistry agentRegistry;

	private final ToolRegistry toolRegistry;

	private final SkillRegistry skillRegistry;

	private final SessionRuntimeRegistry runtimeRegistry;

	private final ChatStreamOrchestrator chatStreamOrchestrator;

	private final ChatContextAssembler contextAssembler;

	private final ChatContextInitializer chatContextInitializer;

	private final SessionCommandHandler sessionCommandHandler;

	private final AgentResolver agentResolver;

	private final EventStore eventStore;

	private final FileSnapshotPort fileSnapshotPort;

	/**
	 * 业务配置端口：用于读取 turn 分页运行时配置（chat.turn.defaultLimit / maxLimit）。
	 * <p>
	 * 注入后由 {@link #listTurns} 优先使用配置值；chat.turn 段为 null 时由 {@code SessionProjector} 内部回退到
	 * {@code TurnPaginationConstants} 常量兜底。
	 * </p>
	 */
	private final BusinessConfigPort businessConfigPort;

	private final TodoRepository todoRepository;

	private final AudioFilePort audioFilePort;

	/**
	 * 子代理句柄注册表 -- 中断会话时级联终止该会话正在运行的整棵子代理树。
	 */
	private final SubagentHandleRegistry subagentHandleRegistry;

	private final SandboxStatusPort sandboxStatusPort;

	/**
	 * 会话存储清理（递归删除 session 独立目录，含 subagents/ 子树）
	 */
	private final SessionStorageCleaner sessionStorageCleaner;

	/**
	 * 记忆提取协调器 —— 会话物理删除前触发 on_session_end 蒸馏（跨会话洞察存 PROJECT/GLOBAL）
	 */
	private final MemoryExtractionCoordinator memoryExtractionCoordinator;

	/**
	 * 记忆用例端口 —— 删除 session 时级联清理其 SESSION 作用域记忆（孤儿清理）
	 */
	private final MemoryOperations memoryOperations;

	public SessionApplicationService(SessionRepository sessionRepository, WorkspaceRepository workspaceRepository,
			EventBus eventBus, ModelRegistry modelRegistry, AgentRegistry agentRegistry, ToolRegistry toolRegistry,
			SkillRegistry skillRegistry, SessionRuntimeRegistry runtimeRegistry,
			ChatStreamOrchestrator chatStreamOrchestrator, ChatContextAssembler contextAssembler,
			ChatContextInitializer chatContextInitializer, SessionCommandHandler sessionCommandHandler,
			AgentResolver agentResolver, EventStore eventStore, FileSnapshotPort fileSnapshotPort,
			BusinessConfigPort businessConfigPort, TodoRepository todoRepository, AudioFilePort audioFilePort,
			SubagentHandleRegistry subagentHandleRegistry, SandboxStatusPort sandboxStatusPort,
			SessionStorageCleaner sessionStorageCleaner, MemoryExtractionCoordinator memoryExtractionCoordinator,
			MemoryOperations memoryOperations) {
		this.sessionRepository = sessionRepository;
		this.workspaceRepository = workspaceRepository;
		this.eventBus = eventBus;
		this.modelRegistry = modelRegistry;
		this.agentRegistry = agentRegistry;
		this.toolRegistry = toolRegistry;
		this.skillRegistry = skillRegistry;
		this.runtimeRegistry = runtimeRegistry;
		this.chatStreamOrchestrator = chatStreamOrchestrator;
		this.contextAssembler = contextAssembler;
		this.chatContextInitializer = chatContextInitializer;
		this.sessionCommandHandler = sessionCommandHandler;
		this.agentResolver = agentResolver;
		this.eventStore = eventStore;
		this.fileSnapshotPort = fileSnapshotPort;
		this.businessConfigPort = businessConfigPort;
		this.todoRepository = todoRepository;
		this.audioFilePort = audioFilePort;
		this.subagentHandleRegistry = subagentHandleRegistry;
		this.sandboxStatusPort = sandboxStatusPort;
		this.sessionStorageCleaner = sessionStorageCleaner;
		this.memoryExtractionCoordinator = memoryExtractionCoordinator;
		this.memoryOperations = memoryOperations;
	}

	// ============ 会话 CRUD ============

	/**
	 * 创建会话。
	 * <p>
	 * 强制 workspaceId 关联：前端必须先创建 Workspace 再创建 Session。Workspace 通过
	 * {@link WorkspaceRepository#findById} 加载，cwd 由 workspace.cwd() 派生。
	 * </p>
	 * <p>
	 * <b>agent 创建时固化</b>：创建命令不再携带 agent，此处用 {@code agentRegistry.defaultAgent()} 解析出默认主
	 * Agent 名固化为 session 属性， 后续 turn 直接继承，运行时不再兜底。defaultAgent 缺失时抛
	 * {@link IllegalStateException}（软件配置错误，需用户在设置中配置 defaultAgent）。
	 * </p>
	 * <p>
	 * <b>模型解析</b>：创建时不固化模型，使用全局 defaultModel（settings.json）作为 session 初始 model；若缺失抛
	 * {@link IllegalStateException}。模型后续由 session 的 {@code switchModel} 修改（前端改 session
	 * meta 一次发送一次）。
	 * </p>
	 * <p>
	 * <b>标题默认</b>：创建时 title 固定为 null（未命名会话），首条 prompt 后由 {@code TitleGenerator} 异步生成并写回
	 * meta。前端收到 null 时显示占位文本（"未命名会话"）。
	 * </p>
	 * @param command 创建命令（含 workspaceId、permissionMode）
	 * @return 会话信息
	 */
	public SessionResult createSession(CreateSessionCommand command) {
		Workspace workspace = loadWorkspaceOrThrow(command.workspaceId());
		// agent：command.agent() 非空时直接固化，否则回落 defaultAgent；defaultAgent 缺失属软件配置错误，抛 500
		// 让用户感知
		String agentName = (command.agent() != null && !command.agent().isBlank()) ? command.agent().trim()
				: agentRegistry.defaultAgent()
					.map(AgentDefinition::name)
					.orElseThrow(() -> new BusinessException(AppError.DEFAULT_AGENT_NOT_CONFIGURED));
		// model：command.provider()/model() 同时非空时直接固化，否则回落 defaultModel；缺失属软件配置错误，抛 500
		// 让用户感知
		ModelSelector modelSelector;
		if (command.provider() != null && !command.provider().isBlank() && command.model() != null
				&& !command.model().isBlank()) {
			modelSelector = ModelSelector.of(command.provider(), command.model());
		}
		else {
			ModelRegistry.DefaultModel defaultModel = modelRegistry.defaultModel();
			if (defaultModel == null) {
				throw new BusinessException(AppError.DEFAULT_MODEL_NOT_CONFIGURED);
			}
			modelSelector = ModelSelector.of(defaultModel.provider(), defaultModel.model());
		}
		Session session = Session.create(workspace, agentName, modelSelector);
		// 应用新会话默认权限模式：前端必发草稿当前生效值，直接以发送值创建领域对象。null 由 switchPermissionMode
		// 归一回退 DEFAULT（与 Session 构造器/reconstitute 的 null 回退语义一致，不再走 BYPASS_PERMISSIONS
		// 兜底）
		session.switchPermissionMode(command.permissionMode());
		// 应用初始 TTS 播报开关（草稿态语音模式激活时透传，避免首条 AI 回复丢失语音；null 时保持 create 默认 false）
		if (Boolean.TRUE.equals(command.ttsEnabled())) {
			session.switchTtsEnabled(true);
		}
		// 工具管理模式：command.toolMode() 非空时优先采用（草稿态前端预选），否则回落全局默认 hiddenTools.mode；创建后不可变
		ToolMode globalToolMode = businessConfigPort.current().chat().hiddenTools().mode();
		session.switchToolMode(command.toolMode() != null ? command.toolMode() : globalToolMode);
		sessionRepository.saveMeta(session);
		// 注册 session-workspace 映射：publishBatch 据此查找对应 workspace sink 推送 live
		// 事件
		// 设计 X（纯 live 管道）：单一 workspace SSE 连接承载该 workspace 下所有 session 的 live 事件
		eventBus.registerSession(session.id(), workspace.id());
		return SessionResult.from(session, workspace);
	}

	/**
	 * 列出工作区下所有会话（仅元信息）。
	 * @param workspaceId 工作区 ID
	 * @param includeArchived 是否包含已归档会话
	 * @return 会话列表（按更新时间倒序）
	 */
	public List<SessionResult> listSessions(WorkspaceId workspaceId, boolean includeArchived) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		List<SessionResult> results = new ArrayList<>();
		for (Session s : sessionRepository.findAllByWorkspace(workspace.id())) {
			if (!includeArchived && !s.isActive()) {
				continue;
			}
			// 惰性清理：事件流为空的孤儿 session（有 meta 无事件）不返回 + 异步删除
			if (eventStore.currentVersion(s.id()) == 0) {
				final SessionId sid = s.id();
				Thread.startVirtualThread(() -> {
					try {
						deleteSession(sid, workspace.id());
						log.info("[listSessions] 惰性清理孤儿空 session | sessionId={}", sid);
					}
					catch (RuntimeException e) {
						log.warn("[listSessions] 惰性清理失败 | sessionId={} | err={}", sid, e.getMessage());
					}
				});
				continue;
			}
			results.add(SessionResult.from(s, workspace));
		}
		return results;
	}

	/**
	 * 查询会话详情（仅元信息，不含消息）。
	 * <p>
	 * 仅校验存在 + 注册 session-workspace 映射（幂等），不触发任何 ChatContext/Projector 初始化—— 历史消息查询
	 * (listTurns/getContextInfo) 走按需扫描事件流，无需常驻运行时。前端 Sidebar 点击会话时首个调用的接口就是本方法。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param workspaceId 工作区 ID
	 * @return 会话信息
	 */
	public SessionResult getSession(SessionId sessionId, WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		Session session = loadSessionOrThrow(sessionId);
		// 注册 session-workspace 映射（幂等），保证后续 publish 能路由到对应 workspace SSE sink
		eventBus.registerSession(session.id(), workspace.id());
		return SessionResult.from(session, workspace);
	}

	/**
	 * 删除会话（递归删除子 session + 事件流 + 元信息 + todos + 快照 + 运行时状态 + 事件总线）。
	 * <p>
	 * 主 session 删除时递归清理其下所有子 session（subagent）——子 session 持有独立的 SessionRuntimeEntry 和
	 * EventBus 映射（由 {@code YuemoSubagentExecutor} 创建时注册）， 必须逐个关闭 runtime + 清理 EventBus
	 * 映射，否则内存泄漏。
	 * </p>
	 * <p>
	 * 三阶段删除（主/子 session 统一处理）：
	 * </p>
	 * <ol>
	 * <li><b>关闭 runtime</b>：cancel handle + join 等待 completion 回调结束。回调内部会
	 * publishBatch(TurnEnded) + saveMeta，若先删文件再 close，回调的 saveMeta 会重建已删 meta 文件；若先
	 * eventBus.remove 再 close， 回调的 publishBatch 会因映射缺失抛
	 * IllegalStateException。close().join 保证回调先安全执行完。</li>
	 * <li><b>删文件</b>：事件流(EventStore) + 元信息/衍生物目录(SessionRepository) +
	 * todos(TodoRepository) + 该 session 的文件快照(FileSnapshotPort)。子 session 先于主 session，因主
	 * session 的衍生物目录递归包含 subagents/ 子目录。</li>
	 * <li><b>级联清理会话记忆</b>：物理删除该会话的 SESSION 作用域记忆（SESSION_SUMMARY / SESSION_INSIGHT，对齐
	 * opencode cascade 语义）；阶段 1.5 蒸馏产出的跨会话记忆（PROJECT/GLOBAL）保留 （对齐 ChatGPT 记忆与对话解耦）。失败仅
	 * warn 不阻断。</li>
	 * <li><b>清内存</b>：runtimeRegistry.remove + eventBus.remove（close 已保证回调执行完毕，remove
	 * 安全）。</li>
	 * </ol>
	 * @param sessionId 会话 ID
	 * @param workspaceId 工作区 ID（校验存在 + 定位 todos/快照）
	 */
	public void deleteSession(SessionId sessionId, WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		List<Session> children = sessionRepository.findByParent(sessionId);
		// 阶段1：关闭所有 runtime（主+子），保证 completion 回调执行完毕，避免回调 saveMeta 重建已删文件
		closeRuntimeIfPresent(sessionId);
		for (Session child : children) {
			closeRuntimeIfPresent(child.id());
		}
		// 阶段1.5：on_session_end —— 物理删除前同步截取主会话对话副本并异步蒸馏为跨会话记忆（事件流此刻仍在）
		memoryExtractionCoordinator.extractSessionEnd(sessionId, workspace.id());
		// 阶段2+3：删文件 + 级联清理会话记忆 + 清内存（子 session 先于主 session，主 session 目录递归包含 subagents/）
		for (Session child : children) {
			deleteSessionFiles(child.id());
			purgeSessionMemoriesQuietly(child.id());
			runtimeRegistry.remove(child.id());
			eventBus.remove(child.id());
		}
		deleteSessionFiles(sessionId);
		purgeSessionMemoriesQuietly(sessionId);
		runtimeRegistry.remove(sessionId);
		eventBus.remove(sessionId);
	}

	/**
	 * 级联清理会话记忆（物理删除 SESSION_SUMMARY/SESSION_INSIGHT 等会话作用域记忆）。
	 * <p>
	 * 失败仅 warn 不阻断删除主流程（对齐记忆操作不新增故障面惯例）；残留孤儿可由后续手动清理兜底。 蒸馏产出的跨会话记忆（PROJECT/GLOBAL）不受影响。
	 * </p>
	 */
	private void purgeSessionMemoriesQuietly(SessionId sessionId) {
		try {
			int purged = memoryOperations.purgeSessionMemories(sessionId);
			if (purged > 0) {
				log.info("[SESSION] 会话记忆级联清理: sessionId={}, 清理 {} 条", sessionId.value(), purged);
			}
		}
		catch (Exception e) {
			log.warn("[SESSION] 会话记忆级联清理失败（不阻断删除）: sessionId={}, error={}", sessionId.value(), e.getMessage());
		}
	}

	/**
	 * 关闭 per-session runtime（若存在）。cancel handle + join 等待 completion 回调结束。
	 */
	private void closeRuntimeIfPresent(SessionId sessionId) {
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getEntry(sessionId);
		if (entry != null) {
			entry.execution().close();
		}
	}

	/**
	 * 删除单条 session 的持久化文件。
	 * <p>
	 * 新目录结构下，session 的全部文件（events/audio/meta/todos/tool-output/snapshots/tts-audio 及
	 * subagents/ 子树）都收敛在 session 独立目录下，由 {@link SessionStorageCleaner} 递归删一个目录即可，零孤儿风险。
	 * </p>
	 * <p>
	 * 不含 runtime/EventBus 内存清理（由调用方 {@link #deleteSession} 统一编排）。 调用方负责递归遍历子 session。
	 * </p>
	 */
	private void deleteSessionFiles(SessionId sessionId) {
		sessionStorageCleaner.deleteSessionDir(sessionId);
	}

	/**
	 * 归档会话。
	 * @param sessionId 会话 ID
	 * @param workspaceId 工作区 ID
	 * @return 更新后的会话信息
	 */
	public SessionResult archiveSession(SessionId sessionId, WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		Session session = loadSessionOrThrow(sessionId);
		session.archive();
		sessionRepository.saveMeta(session);
		return SessionResult.from(session, workspace);
	}

	/**
	 * 恢复归档会话（将 status 从 ARCHIVED 改回 ACTIVE）。
	 * @param sessionId 会话 ID
	 * @param workspaceId 工作区 ID
	 * @return 更新后的会话信息
	 */
	public SessionResult unarchiveSession(SessionId sessionId, WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		Session session = loadSessionOrThrow(sessionId);
		session.unarchive();
		sessionRepository.saveMeta(session);
		return SessionResult.from(session, workspace);
	}

	// ============ prompt admit + 事件流 ============

	/**
	 * 准入 prompt —— 同步返回 messageId，异步触发 chatStream。
	 * <p>
	 * 对齐 opencode 真两段式：
	 * </p>
	 * <ul>
	 * <li><b>同步段（admit）</b>：产出 PromptAdmitted 事件（分配 messageId + 校验通过），持久化 + 推送</li>
	 * <li><b>异步段（doStart）</b>：由 {@link ChatStreamOrchestrator} 在虚拟线程上执行，开头调用
	 * {@link Session#appendUserMessage} 产出 Prompted 事件（promote），再 buildContext + gateway
	 * + 订阅</li>
	 * </ul>
	 * <p>
	 * 繁忙直接拒绝：tryAcquireBusy 失败时抛
	 * {@link BusinessException}({@link AppError#SESSION_BUSY})。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param command prompt 命令
	 * @return AdmittedResult（含 messageId）
	 */
	public AdmittedResult admitPrompt(SessionId sessionId, AdmitPromptCommand command) {
		// 工作区由后端自行确定：以 session 归属的 workspaceId 为唯一事实源，忽略前端传入的 workspaceId，
		// 避免请求参数与 session 归属不一致导致 workspace/cwd/SSE 映射静默错乱（纵深防御）。
		Session session = loadSessionOrThrow(sessionId);
		Workspace workspace = loadWorkspaceOrThrow(session.workspaceId());
		// 解析 parts 为最终 prompt 文本（若 parts 非空），构造新 command 传给后续逻辑。
		// 必须在 session.admitPrompt 之前完成：PromptAdmitted 事件中的 prompt 必须是最终文本，
		// 与 doStart 中 appendUserMessage 写入对话历史的 prompt 保持一致。
		AdmitPromptCommand resolvedCommand = resolveParts(command, workspace);
		log.info("[admitPrompt] 收到用户输入 | sessionId={} | workspaceId={} | prompt={}", sessionId, session.workspaceId(),
				resolvedCommand.prompt());
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		// 兜底注册 session-workspace 映射（幂等）：前端可能跳过 getSession 直接发 prompt，
		// 此时映射可能缺失。
		eventBus.registerSession(session.id(), workspace.id());
		// 繁忙直接拒绝（不保留收件箱，后期再加投递功能）
		if (!entry.execution().tryAcquireBusy()) {
			throw new BusinessException(AppError.SESSION_BUSY, sessionId);
		}
		try {
			// 沙箱就绪检查：在 LLM 流启动前确保沙箱容器可用，失败直接报错不启动 LLM。
			// 沙箱 disabled 时跳过；enabled 时 ensureSandboxReady 会复用/重启/新建容器。
			// 失败（Docker 未启动/连接失败/容器创建失败）转 BusinessException(SANDBOX_UNAVAILABLE)，
			// 返回 HTTP 409 让前端弹框提示用户启动 Docker 后重试。
			SandboxStatusPort.SandboxStatus sandbox = sandboxStatusPort.status();
			if (sandbox.enabled()) {
				try {
					sandboxStatusPort.ensureSandboxReady(workspace.cwd());
				}
				catch (RuntimeException e) {
					throw new BusinessException(AppError.SANDBOX_UNAVAILABLE, e.getMessage());
				}
			}
			// admit 同步段：session.admitPrompt 直接返回 PromptAdmitted 事件（分配 messageId + 校验通过），
			// 调用方立即发布到 EventBus。
			PromptAdmitted admitted = session.admitPrompt(resolvedCommand.prompt());
			PromptMessageId messageId = admitted.promptMessageId();
			eventBus.publish(admitted, sessionId);

			// 异步触发 chatStream（promote → buildContext → gateway → subscribe）
			// doStart 开头产出 Prompted 事件，由 ChatStreamOrchestrator 负责
			chatStreamOrchestrator.start(session, resolvedCommand, messageId, workspace, entry);

			return new AdmittedResult(messageId);
		}
		catch (RuntimeException e) {
			// admit/publish 阶段异常：释放 busy，避免会话永久卡死
			// chatStreamOrchestrator.start 内部已有异常兜底释放 busy，但此处覆盖 start 之前的阶段
			entry.execution().releaseBusy();
			throw e;
		}
	}

	/**
	 * 解析结构化 parts 为最终 prompt 文本 + referencedSkills。
	 * <p>
	 * skill part 只取 name 拼到 prompt 文本（保持用户输入原貌，前端显示一致）， 不再注入 SkillDefinition.content
	 * 全文。同时提取 skill 名称列表到 referencedSkills， 供 MessageStore 在构建 LLM messages 时动态拼接提醒文本。
	 * </p>
	 * <p>
	 * text part 直接追加内容， command part 抛异常（当前版本前端拦截 /help，不发后端）。
	 * </p>
	 * <p>
	 * parts 为 null/空时走纯文本模式，校验 prompt 非空。
	 * </p>
	 * @param command 原始命令（可能含 parts）
	 * @param workspace 工作区聚合根（SkillRegistry.findByName 需要）
	 * @return 解析后的命令（prompt=含标记文本，parts=null，referencedSkills + skillDescriptions）
	 */
	private AdmitPromptCommand resolveParts(AdmitPromptCommand command, Workspace workspace) {
		List<MessagePart> parts = command.parts();
		if (parts == null || parts.isEmpty()) {
			// 纯文本模式：校验 prompt 非空（替代原 @NotBlank 注解，因 parts 模式下 prompt 可为空）
			if (command.prompt() == null || command.prompt().isBlank()) {
				throw new BusinessException(AppError.PARAM_MISSING, "prompt 和 parts 至少有一个非空");
			}
			return command;
		}
		// parts 模式：委托领域组件解析（text/skill/file/directory 保序拼接标记；文件/目录已被删除则跳过标记）
		PromptPartsResolver.Resolved resolved = PromptPartsResolver.resolve(parts, workspace, skillRegistry,
				p -> Files.exists(p));
		if (resolved.prompt().isEmpty()) {
			throw new BusinessException(AppError.BAD_REQUEST, "parts 解析后 prompt 文本为空");
		}
		return new AdmitPromptCommand(resolved.prompt(), null, resolved.referencedSkills(),
				resolved.skillDescriptions(), command.attachments(), command.inputMode());
	}

	/**
	 * 订阅全局事件流（durable + live 全量推送，跨所有 workspace/session） —— 委托给
	 * {@link EventBus#subscribeGlobal}。
	 * <p>
	 * 全局 SSE 架构：1 条全局 SSE 连接承载所有事件，envelope 顶层带 workspaceId 供前端按 (workspaceId, sessionId)
	 * 路由。 前端用 HTTP 快照做首屏基线（拿 cutoff seq），SSE 中 seq &gt; cutoff 的 durable 事件增量 apply，按 seq
	 * 去重。
	 * </p>
	 * <p>
	 * 前端应用启动即订阅，切换 session/workspace 不断开 SSE。 断线重连后对当前 session 补一次 HTTP 拉取即可。
	 * </p>
	 * @return 全量事件流 Flux（durable + live，跨所有 workspace/session）
	 */
	public Flux<EventEnvelope> subscribeGlobal() {
		// eventBus.subscribeGlobal 已返回 Reactor Flux（同层 Reactor 技术栈），直接透传，无需 Flow 中间态往返转换
		return eventBus.subscribeGlobal();
	}

	/**
	 * 拉取指定 session 的 durable 历史事件（供前端切回 session 时回灌）。
	 * <p>
	 * 设计 X（纯 live 管道）：SSE 只推 live 事件，durable 历史通过本 REST 端点按需拉取。 前端切回 session 时调用本方法 拉取
	 * afterVersion 之后的 durable 事件，重建 turn/消息视图。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param afterVersion 游标 version，null 或 &lt;=0 表示从头读取
	 * @param workspaceId 工作区 ID（仅校验存在）
	 * @return durable 事件信封列表（按 version 升序）
	 */
	public List<EventEnvelope> listEvents(SessionId sessionId, Long afterVersion, WorkspaceId workspaceId) {
		loadWorkspaceOrThrow(workspaceId);
		loadSessionOrThrow(sessionId);
		return eventStore.loadAfter(sessionId, afterVersion);
	}

	/**
	 * 拉取指定 session 的音频事件历史（独立音频事件流回放）。
	 * <p>
	 * 音频事件持久化在独立的 {@code <sessionId>.audio.jsonl}，与主对话事件流解耦（见设计文档 七）。前端重新打开会话时调用本方法重建每个
	 * step 的音频播放器，回放完全基于音频事件流， 不依赖主对话消息投影。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param afterVersion 游标 version，null 或 &lt;=0 表示从头读取
	 * @param workspaceId 工作区 ID（仅校验存在）
	 * @return 音频事件信封列表（按 version 升序）
	 */
	public List<EventEnvelope> listAudioEvents(SessionId sessionId, Long afterVersion, WorkspaceId workspaceId) {
		loadWorkspaceOrThrow(workspaceId);
		loadSessionOrThrow(sessionId);
		return eventStore.loadAudioAfter(sessionId, afterVersion);
	}

	/**
	 * 解析并校验音频文件绝对路径（历史回放用，含路径穿越防护）。
	 * <p>
	 * 前端按 {@code AudioEnded.meta.audioRef} 拉取实际音频字节时调用。 委托 {@link AudioFilePort} 解析，
	 * 保证解析后的文件位于该会话音频根目录之内，防止 {@code ../} 越界读取任意文件。
	 * </p>
	 * @param workspaceId 工作区 ID（校验存在 + 定位工作区 cwd）
	 * @param sessionId 会话 ID（定位会话音频目录）
	 * @param audioRef 音频文件相对路径（相对会话音频根目录）
	 * @return 解析并校验后的音频文件绝对路径
	 * @throws IllegalArgumentException audioRef 非法、越界或文件不存在
	 */
	public Path resolveAudioFilePath(WorkspaceId workspaceId, SessionId sessionId, String audioRef) {
		loadWorkspaceOrThrow(workspaceId);
		return audioFilePort.resolveAudioFile(workspaceId, sessionId, audioRef);
	}

	/**
	 * 中断当前 turn —— 取消正在执行的 LLM 调用并释放 busy。
	 * <p>
	 * 通过 dispose 订阅句柄取消上游 Flux，让 LLM gateway 停止产生事件。同时释放 busy 标记， 允许接受新 prompt。
	 * </p>
	 * <p>
	 * 连带终止 subagent：取消父 handle 后，级联取消该会话正在运行的所有子代理 handle（递归覆盖嵌套 subagent），子代理经
	 * {@code completion().get()} 异常完成走 failTurn 正常终止，避免父会话中断后遗留 孤儿子代理继续执行。
	 * </p>
	 * @param sessionId 会话 ID
	 */
	public void interrupt(SessionId sessionId) {
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getEntry(sessionId);
		if (entry == null) {
			return;
		}
		ChatStreamHandle handle = entry.execution().removeHandle();
		if (handle != null) {
			handle.cancel();
			log.info("[interrupt] 已取消 LLM 调用 | sessionId={}", sessionId);
		}
		// 级联终止整棵子代理树（回归本会话正在运行的 subagent）
		int cancelled = subagentHandleRegistry.cancelSubtree(sessionId);
		if (cancelled > 0) {
			log.info("[interrupt] 已级联终止子代理 | sessionId={} | cancelled={}", sessionId, cancelled);
		}
		entry.execution().releaseBusy();
	}

	// ============ 消息查询 ============

	/**
	 * 按 turn 查询对话流（turn=message 模型：一个 turn = 同 turnId 的所有 SessionMessage 聚合）。
	 * <p>
	 * 数据源双路径：
	 * </p>
	 * <ul>
	 * <li><b>turn 执行中</b>：从 turn 级容器的内存投影器分页（快，已通过 EventBus 同步订阅者实时更新）</li>
	 * <li><b>turn 空闲</b>：按需扫描 .events.jsonl 全量事件构建临时投影器分页（无常驻缓存，扫完即弃）</li>
	 * </ul>
	 * @param sessionId 会话 ID
	 * @param workspaceId 工作区 ID
	 * @param before 游标 turnId（不含），可为 null
	 * @param limit 分页大小
	 * @return turn 分页结果
	 */
	public TurnListResult listTurns(SessionId sessionId, WorkspaceId workspaceId, TurnId before, int limit) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		Session session = loadSessionOrThrow(sessionId);
		eventBus.registerSession(session.id(), workspace.id());
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		TurnScopedCache cache = entry.turnScopedCache();
		// defaultLimit/maxLimit 由 BusinessConfigHolder 启动时快速失败保证非 null
		var turn = businessConfigPort.current().chat().turn();
		if (cache != null) {
			// turn 执行中：从内存投影器读（快）
			SessionProjector projector = cache.projector();
			projector.finalizeOrphanTurns(sessionId, entry.execution().isBusy());
			TurnPage page = projector.paginateTurns(before, limit, turn.defaultLimit(), turn.maxLimit());
			return TurnListResult.from(page);
		}
		// turn 空闲：按需扫描 .events.jsonl 全量事件（临时投影器，扫完即弃）
		long start = System.currentTimeMillis();
		SessionProjector tempProjector = new SessionProjector();
		tempProjector.projectIncremental(eventStore.loadAfter(sessionId, 0L));
		TurnPage page = tempProjector.paginateTurns(before, limit, turn.defaultLimit(), turn.maxLimit());
		if (System.currentTimeMillis() - start > 500) {
			log.warn("[listTurns] 全量扫描超时 | sessionId={} | costMs={}", sessionId, System.currentTimeMillis() - start);
		}
		return TurnListResult.from(page);
	}

	// ============ 上下文信息查询（供前端 ContextPanel 展示） ============

	/**
	 * 查询当前 session 的上下文信息（结构化，供前端解析和显示）。
	 * <p>
	 * 双路径读取（与 {@link #listTurns} 一致）：
	 * </p>
	 * <ul>
	 * <li><b>turn 执行中</b>：直接复用 {@link TurnScopedCache} 内的 ChatContext（已注册订阅 + 已回放历史），
	 * 零额外开销</li>
	 * <li><b>turn 空闲</b>：临时构建 ChatContext + 调
	 * {@link ChatContextInitializer#replayHistory} 回放历史（含压缩基线处理），<b>不注册 EventBus
	 * 订阅</b>——避免 查询路径订阅泄漏（EventBus 无 per-subscriber 取消，临时 ChatContext 注册后会永久残留）。扫完即弃，不存入
	 * cache</li>
	 * </ul>
	 * <p>
	 * 转换为 {@link ContextResult}（含统计快照 + systemSections 元数据 + messages 摘要 + 工具白名单）。
	 * ChatContext 的「哪些消息进 LLM 上下文」逻辑（{@link CompactionEnded} 压缩基线处理）被完整复用，前端无需重复实现。
	 * </p>
	 * <p>
	 * 线程安全：turn 进行中复用的 ChatContext 由 volatile 引用持有（{@code TurnScopedCache} 字段），REST 线程读与
	 * chatStream 虚拟线程写之间通过 volatile 保证可见性。读取的 messages/systemSections 是不可变副本
	 * （{@code List.copyOf}），不会被并发写污染。
	 * </p>
	 * <p>
	 * <b>按模块拉取</b>：{@code sections} 指定只构建哪些模块，未请求的模块字段返回 null（统计快照始终构建）。 null 或包含全部三个
	 * {@link ChangedSection} 时全量构建。前端 ContextUpdated 收到统计快照后， 仅拉取对应模块以节省带宽（messages
	 * 摘要列表可能很大，频繁全量拉取浪费）。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param workspaceId 工作区 ID
	 * @param sections 指定拉取的模块集合，null 表示全量拉取
	 * @return 上下文信息（含真实快照数据，未请求的模块字段为 null）
	 */
	public ContextResult getContextInfo(SessionId sessionId, WorkspaceId workspaceId, Set<ChangedSection> sections) {
		// TODO: 这个方法必须要改，现在是per-step 获取一次太密集了，可以前端缓存，压缩裁剪的时候推，或者前端干脆不显示。
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		Session session = loadSessionOrThrow(sessionId);
		eventBus.registerSession(session.id(), workspace.id());
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		TurnScopedCache cache = entry.turnScopedCache();
		// turn 执行中直接复用容器内 ChatContext；turn 空闲按需临时构建（扫完即弃）
		ChatContext chatContext;
		ModelSelector modelSelector;
		if (cache != null) {
			chatContext = cache.chatContext();
			modelSelector = cache.runtime().modelSelector();
		}
		else {
			modelSelector = session.resolveOrThrowModel(null, null);
			AgentDefinition agent = agentResolver.resolve(session, null, workspace);
			ToolWhitelist toolWhitelist = ToolWhitelist.all(toolRegistry.allToolNames());
			chatContext = contextAssembler.initialize(sessionId, workspace, modelSelector, agent, toolWhitelist,
					SystemPromptContext.MAIN_SESSION_DEPTH, session.toolMode(), session.dynamicToolNames());
			// 仅回放历史（含压缩基线处理），不注册 EventBus 订阅——避免查询路径订阅泄漏
			chatContextInitializer.replayHistory(chatContext, sessionId);
		}
		Set<String> allowedNames = chatContext.allowedToolNames();
		ChatContextSnapshot snapshot = chatContext.snapshot(modelSelector);
		// sections 为 null 时全量构建；否则按请求的模块构建，未请求的返回 null
		boolean fetchAll = sections == null || sections.size() == ChangedSection.values().length;
		boolean fetchSystem = fetchAll || sections.contains(ChangedSection.SYSTEM);
		boolean fetchMessages = fetchAll || sections.contains(ChangedSection.MESSAGES);
		boolean fetchTools = fetchAll || sections.contains(ChangedSection.TOOLS);
		List<ContextResult.SectionInfo> sectionInfos = fetchSystem ? chatContext.systemSections()
			.stream()
			.map(s -> new ContextResult.SectionInfo(s.key().name(), s.text().length(), s.text()))
			.toList() : null;
		// 项目规则 user 消息分段（规则消息面板）：USER 通道全部三段（环境 + rules + Yuemo.md），对应上下文组装里
		// 合并为一条 user 消息的三类内容，面板按 key 分别展示；来源路径已内联进 rules/yuemo.md 的 text。
		// 随 SYSTEM 模块一并拉取（规则文件变更视为 SYSTEM 分区变化）。
		List<ContextResult.SectionInfo> ruleSections = fetchSystem ? chatContext.userSections()
			.stream()
			.map(s -> new ContextResult.SectionInfo(s.key().name(), s.text().length(), s.text()))
			.toList() : null;
		// 消息历史摘要使用 contextMessages()（完整组装后的 LLM 上下文：system 段 + 项目规则 + 对话历史 + 记忆 +
		// plan 附件），与 snapshot.messageCount 及实际发给 LLM 的整体上下文口径一致；
		// 而非仅 messages() 的 MessageStore 对话历史（不含 system/规则/记忆/附件）。
		List<ContextResult.MessageSummary> messageSummaries = fetchMessages
				? chatContext.contextMessages().stream().map(SessionApplicationService::toMessageSummary).toList()
				: null;
		// [诊断-临时] 定位前端只显示一条压缩消息的问题：打印空闲/运行时消息条数与角色分布
		if (fetchMessages) {
			log.info("[DIAG:getContextInfo] sessionId={} messagesSize={} roles={}", sessionId.value(),
					messageSummaries.size(),
					messageSummaries.stream().map(ContextResult.MessageSummary::role).toList());
		}
		List<ContextResult.ToolInfo> allowedTools = fetchTools ? toAllowedTools(allowedNames) : null;
		// 已加载工具：固定注入 ∪ 搜索模式动态装载（经 ToolStore.loadedToolNames），三模式下区别于白名单。
		// 动态装载随 turn 增长，ContextUpdated(TOOLS) SSE 事件驱动前端增量刷新。
		List<ContextResult.ToolInfo> loadedTools = fetchTools ? toLoadedTools(chatContext.loadedToolNames()) : null;
		return new ContextResult(snapshot.estimatedTokens(), snapshot.tokenThreshold(), snapshot.maxContextTokens(),
				snapshot.reservedOutputTokens(), snapshot.messageCount(), snapshot.lastCompactionMessageId(),
				snapshot.lastCompactionAt(), snapshot.percent(), sectionInfos, ruleSections, messageSummaries,
				allowedTools, loadedTools, resolveUsageSnapshot(sessionId, cache));
	}

	/**
	 * 查询会话的 token 用量账本快照（session 级 + turn 级 + step 级真实 token 消耗）。
	 * <p>
	 * turn 执行中直接读容器内实时 {@link SessionUsage}（已通过 EventBus 同步订阅累加 StepEnded 的真实
	 * input/output/cache tokens）；turn 空闲时加载持久化基线快照（由 turn 结束时 saveMeta 写入）， 无记录返回空账本。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param workspaceId 工作区 ID（仅校验存在）
	 * @return 不可变用量快照
	 */
	public UsageSnapshot getSessionUsage(SessionId sessionId, WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		Session session = loadSessionOrThrow(sessionId);
		eventBus.registerSession(session.id(), workspace.id());
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		return resolveUsageSnapshot(sessionId, entry.turnScopedCache());
	}

	/**
	 * 解析会话 token 用量账本快照（{@link #getContextInfo} 与 {@link #getSessionUsage} 共用）。
	 * <p>
	 * turn 执行中读容器内实时账本（已累加 StepEnded 的真实 tokens）；turn 空闲加载持久化基线， 无记录返回空账本。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param cache turn 执行中的容器缓存，turn 空闲为 null
	 * @return 不可变用量快照
	 */
	private UsageSnapshot resolveUsageSnapshot(SessionId sessionId, TurnScopedCache cache) {
		if (cache != null) {
			// turn 执行中直接读实时账本（同步订阅已累加 StepEnded）
			return cache.sessionUsage().snapshot();
		}
		// turn 空闲：加载持久化基线快照，无记录返回空账本
		return sessionRepository.loadUsageSnapshot(sessionId)
			.orElseGet(() -> SessionUsage.create(sessionId).snapshot());
	}

	/**
	 * 将允许工具名集合转换为含描述的 ToolInfo 列表。
	 * <p>
	 * ponytail: 从 {@link ToolRegistry#listToolDescriptions()} 拿全量工具描述后按允许名过滤。
	 * 允许名未匹配到的工具（理论上不应发生）保留为空描述，避免前端展示缺项。
	 * </p>
	 */
	private List<ContextResult.ToolInfo> toAllowedTools(Set<String> allowedNames) {
		return toolRegistry.listToolDescriptions()
			.stream()
			.filter(td -> allowedNames.contains(td.name()))
			.map(td -> new ContextResult.ToolInfo(td.name(), td.description()))
			.toList();
	}

	/**
	 * 将已加载工具名集合转换为含描述的 ToolInfo 列表。
	 * <p>
	 * <b>保序</b>：按 {@code loadedNames} 的迭代顺序（LinkedHashSet：固定在前 + 动态装载保序在后）输出， 与 tools
	 * 数组注入顺序一致。不能遍历 {@link ToolRegistry#listToolDescriptions()}（其默认实现按名称字母排序），否则会丢失装载顺序，
	 * 导致前端展示顺序与 LLM 请求的 tools 前缀不一致。description 从注册表描述按名映射，未注册的工具名 保留空描述避免前端缺项。
	 * </p>
	 */
	private List<ContextResult.ToolInfo> toLoadedTools(Set<String> loadedNames) {
		Map<String, String> descByName = toolRegistry.listToolDescriptions()
			.stream()
			.collect(Collectors.toMap(ToolDescription::name, ToolDescription::description, (a, b) -> a));
		return loadedNames.stream()
			.map(name -> new ContextResult.ToolInfo(name, descByName.getOrDefault(name, "")))
			.toList();
	}

	/**
	 * ChatContextMessage -> MessageSummary 转换（textPreview 截断前 100 字符）。
	 * <p>
	 * ponytail: 静态方法避免 lambda 捕获 this，简化编译。toolCalls/toolResponses 为 null 时计 0。
	 * </p>
	 * <p>
	 * 补全逻辑：tool 消息（{@link ChatContextMessage#tool}）和只含 toolCalls 的 assistant 消息
	 * （{@code MessageStore.appendAssistantToolCalls}）的 {@code text} 字段固定为空串， 真正内容在
	 * {@code toolResponses}/{@code toolCalls} 中。若直接用空 text 作为 preview/fullText，
	 * 前端上下文面板会显示空白。 这里从 toolCalls/toolResponses 提取工具名与参数/响应数据补全 preview/fullText。
	 * </p>
	 */
	private static ContextResult.MessageSummary toMessageSummary(ChatContextMessage m) {
		String text = m.text();
		int toolCallsCount = m.toolCalls() != null ? m.toolCalls().size() : 0;
		int toolResponsesCount = m.toolResponses() != null ? m.toolResponses().size() : 0;

		// text 为空时从 toolCalls/toolResponses 派生 preview/fullText，避免前端显示空白
		String previewSource = text;
		String fullSource = text;
		if (text.isEmpty()) {
			if (m.toolCalls() != null && !m.toolCalls().isEmpty()) {
				// assistant 只含 toolCalls 的消息：列出工具名作为 preview，工具名+参数作为 fullText
				String names = String.join(", ",
						m.toolCalls().stream().map(ChatContextMessage.ToolCallRef::name).distinct().toList());
				previewSource = "调用工具: " + names;
				fullSource = "调用工具: " + names + "\n" + String.join("\n",
						m.toolCalls().stream().map(c -> "- " + c.name() + "(" + c.arguments() + ")").toList());
			}
			else if (m.toolResponses() != null && !m.toolResponses().isEmpty()) {
				// tool 响应消息：列出工具名作为 preview，工具名+响应数据作为 fullText
				String names = String.join(", ",
						m.toolResponses().stream().map(ChatContextMessage.ToolResponseRef::name).distinct().toList());
				previewSource = "工具响应: " + names;
				fullSource = "工具响应: " + names + "\n" + String.join("\n",
						m.toolResponses().stream().map(r -> "- " + r.name() + ": " + r.responseData()).toList());
			}
		}

		String preview = previewSource.length() > 100 ? previewSource.substring(0, 100) : previewSource;
		return new ContextResult.MessageSummary(m.messageId(), m.role().name(), preview, fullSource, toolCallsCount,
				toolResponsesCount);
	}

	/**
	 * 手动压缩会话上下文（用户点击"压缩"按钮触发）。
	 * <p>
	 * 调用前先调 {@link #ensureRuntimeInitialized} 确保 per-session runtime 已初始化（首次访问触发，幂等），
	 * 随后委托给 {@link SessionCommandHandler#compact} 执行：busy 校验 → 调
	 * {@link ChatContext#compactManually} 统一压缩入口 → 发 CompactionEnded（压缩事件流独立闭合， 不包装为
	 * turn）。 压缩进度通过 SSE 事件流（CompactionStarted/CompactionEnded）实时推送给前端， 本方法同步阻塞直到压缩完成或失败。
	 * </p>
	 * <p>
	 * 失败语义：session 正在进行中（busy）时 {@link SessionCommandHandler#compact} 抛
	 * {@link IllegalStateException}，由 Controller 层异常处理器转换为 409；压缩内核异常被
	 * SessionCommandHandler 实现内部捕获并发 CompactionFailed 事件，前端通过 SSE 感知。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param workspaceId 工作区 ID
	 */
	public void compactSession(SessionId sessionId, WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		Session session = loadSessionOrThrow(sessionId);
		// 注册映射（幂等）；手动压缩由 SessionCommandHandler 内部临时构建 ChatContext，无需常驻运行时
		eventBus.registerSession(session.id(), workspace.id());
		sessionCommandHandler.compact(sessionId, workspace);
	}

	/**
	 * 删除指定 turn 的所有内容（用户消息 + 助手消息 + 工具调用等）。
	 * <p>
	 * 物理删除该 turnId 对应的所有事件行，剩余行的 version 从 1 重新连续编号。删除后需重建 per-session 运行时（projector /
	 * MessageStore / SessionUsage），使其与最新事件流一致。
	 * </p>
	 * <p>
	 * 繁忙直接拒绝：session 正在进行 turn 时抛
	 * {@link BusinessException}({@link AppError#SESSION_BUSY})，避免删除进行中的事件导致状态错乱。
	 * </p>
	 * <p>
	 * 不删除子 session 的事件（子 session 是独立 sessionId，由调用方按需 cascade）。 不回滚文件——"删除"语义只删
	 * 对话记录，不撤销已做的文件修改（与"回退"语义区分）。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param turnId turn ID
	 * @param workspaceId 工作区 ID
	 * @return 变更结果（含删除行数与变更后剩余 turn 数；{@code remainingTurns == 0} 表示会话已清空）
	 */
	public TurnMutationResult deleteTurn(SessionId sessionId, TurnId turnId, WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		Session session = loadSessionOrThrow(sessionId);
		eventBus.registerSession(session.id(), workspace.id());
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		if (!entry.execution().tryAcquireBusy()) {
			throw new BusinessException(AppError.SESSION_BUSY, sessionId);
		}
		try {
			int deleted = eventStore.deleteByTurn(sessionId, turnId);
			// turn 空闲时无常驻运行时；后续 listTurns/getContextInfo 按需扫描事件流，天然一致，无需重建
			long remainingTurns = countRemainingTurns(sessionId);
			log.info("[deleteTurn] sessionId={} turnId={} deleted={} remainingTurns={}", sessionId, turnId, deleted,
					remainingTurns);
			return new TurnMutationResult(deleted, remainingTurns);
		}
		finally {
			entry.execution().releaseBusy();
		}
	}

	/**
	 * 统计会话当前剩余 turn 总数（权威值，供删除/回退后判断会话是否已清空）。
	 * <p>
	 * 复用 {@link #listTurns} 空闲路径的按需扫描模式：从事件流构建临时投影器后按 turnId 去重统计。 调用方需持有 busy
	 * 锁，保证事件流在统计期间不被并发修改。
	 * </p>
	 * @param sessionId 会话 ID
	 * @return 剩余 turn 数
	 */
	private long countRemainingTurns(SessionId sessionId) {
		SessionProjector tempProjector = new SessionProjector();
		tempProjector.projectIncremental(eventStore.loadAfter(sessionId, 0L));
		return tempProjector.paginateTurns(null, 1).totalTurns();
	}

	/**
	 * 回退到指定 turn 之前（删除该 turn 及之后的所有 turn + 回滚这些 turn 修改的文件）。
	 * <p>
	 * 时间倒流 + 文件回滚：先截断事件流（EventStore.truncateAtTurn，物理删除该 turn 及之后的所有事件行）， 再按 rootTurnId
	 * 批量回滚文件快照（FileSnapshotPort.rollbackByRootTurn，级联到 Subagent 的快照）， 最后重建 per-session
	 * 运行时。
	 * </p>
	 * <p>
	 * 顺序选择理由：先截断事件流（可重试）后回滚文件（难恢复）。truncateAtTurn 失败时文件未被触碰，用户可重试； rollbackByRootTurn
	 * 失败时事件流已截断，snapshot 文件未删除，用户重试时 truncateAtTurn 返回 0（已截断）、 rollbackByRootTurn
	 * 继续回滚未成功的文件（幂等）。
	 * </p>
	 * <p>
	 * 繁忙直接拒绝：session 正在进行 turn 时抛
	 * {@link BusinessException}({@link AppError#SESSION_BUSY})，避免回退进行中的事件导致状态错乱。
	 * </p>
	 * <p>
	 * 文件回滚顺序：借鉴 opencode plan 函数首次获胜逻辑——按 timestamp 升序遍历该 rootTurnId 的所有快照，
	 * 同一文件首次遇到的快照（最早的版本，即 turn 开始前的状态）被执行回滚，后续同文件的快照跳过。 能级联到 Subagent 的快照 （Subagent 的快照
	 * rootTurnId 绑定到主 session 的 turnId）。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param turnId turn ID（主 session 的 turnId，作为 rootTurnId 传入）
	 * @param workspaceId 工作区 ID
	 * @return 变更结果（含删除行数与变更后剩余 turn 数；{@code remainingTurns == 0} 表示会话已清空）
	 */
	public TurnMutationResult rollbackToTurn(SessionId sessionId, TurnId turnId, WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		Session session = loadSessionOrThrow(sessionId);
		eventBus.registerSession(session.id(), workspace.id());
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		if (!entry.execution().tryAcquireBusy()) {
			throw new BusinessException(AppError.SESSION_BUSY, sessionId);
		}
		try {
			// 步骤1: 截断主 session 事件流（物理删除该 turn 及之后的所有事件行）。
			// 调换顺序：先截断事件流（可重试），后回滚文件（难恢复）。
			// truncateAtTurn 失败时文件未被触碰，用户可重试。
			int deleted = eventStore.truncateAtTurn(sessionId, turnId);
			// 步骤2: 按 rootTurnId 回滚文件快照（能级联到 Subagent 的快照）+ 清理 snapshot 文件。
			// rollbackByRootTurn 是幂等的：同一快照多次回滚结果一致。
			// 失败时用户可重试（snapshot 文件未删除，仍可找到）。
			int rolledBack = fileSnapshotPort.rollbackByRootTurn(turnId, workspace.id());
			// 步骤3: 统计变更后剩余 turn 数，供前端判断会话是否已清空（权威值，不受前端分页影响）。
			long remainingTurns = countRemainingTurns(sessionId);
			// turn 空闲时无常驻运行时；事件流已物理截断，后续 listTurns/getContextInfo 按需扫描即最新，无需重建
			// ponytail: 不截断子 session 事件流--Subagent 是一次性执行单元，回退后不再运行。
			// 子 session 事件流残留不影响功能（无 FileHistorySnapshotMessage 事件，无需 default 分支忽略）。
			// TODO: 如需清理子 session 事件流，在此处增加 truncateChildSessions 调用。
			log.info("[rollbackToTurn] sessionId={} turnId={} filesRolledBack={} eventsDeleted={} remainingTurns={}",
					sessionId, turnId, rolledBack, deleted, remainingTurns);
			return new TurnMutationResult(deleted, remainingTurns);
		}
		finally {
			entry.execution().releaseBusy();
		}
	}

	/**
	 * 重建 per-session 运行时（EventStore 物理修改后调用）。
	 * <p>
	 * 迁移后废弃：turn 空闲时无常驻运行时，listTurns/getContextInfo 按需扫描事件流天然一致，无需重建。
	 * </p>
	 */

	// ============ agent/model 切换 ============

	/**
	 * 切换 model。
	 * <p>
	 * 用 per-session {@code metaLock} 保护复合段，理由同 agent 切换。 同样通知 per-session ChatContext 重载
	 * runtime（model 变化），sections/toolWhitelist 不变（agent 未变）。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param provider 模型提供商
	 * @param model 模型名称
	 * @param workspaceId 工作区 ID
	 * @return 更新后的会话信息
	 */
	public SessionResult switchModel(SessionId sessionId, String provider, String model, WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		ensureSessionIdle(sessionId);
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		// Session 随 turn 进容器，turn 空闲时容器为 null：从 meta 加载最新 Session + switch +
		// saveMeta（metaLock 串行化）
		Session session = entry.metaLockRun(() -> {
			Session s = loadSessionOrThrow(sessionId);
			ModelSelector modelSelector = ModelSelector.of(provider, model);
			s.switchModel(modelSelector);
			saveMetaLocked(s);
			return s;
		});
		applyAgentOrModelSwitch(entry.turnScopedCache(), sessionId, session, workspace);
		return SessionResult.from(session, workspace);
	}

	/**
	 * 切换权限模式（纯元数据更新，不影响 ChatContext 组装）。
	 * <p>
	 * permissionMode 只在工具执行时由 PermissionEvaluator 读取，不参与 ChatContext 的
	 * sections/toolWhitelist/runtime 组装， 因此无需调用 {@link #applyAgentOrModelSwitch}
	 * 通知重载。其余链路与 switchModel 一致：用 per-session {@code metaLock} 保护复合段（loadMeta +
	 * switchPermissionMode + saveMeta），防止与 chatStream 的 StepEnded 互相覆盖。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param permissionMode 新的权限模式，null 时聚合根内回退 DEFAULT
	 * @param workspaceId 工作区 ID
	 * @return 更新后的会话信息
	 */
	public SessionResult switchPermissionMode(SessionId sessionId, PermissionMode permissionMode,
			WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		ensureSessionIdle(sessionId);
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		// Session 随 turn 进容器，turn 空闲时容器为 null：从 meta 加载最新 Session + switch +
		// saveMeta（metaLock 串行化）
		Session session = entry.metaLockRun(() -> {
			Session s = loadSessionOrThrow(sessionId);
			s.switchPermissionMode(permissionMode);
			saveMetaLocked(s);
			return s;
		});
		return SessionResult.from(session, workspace);
	}

	/**
	 * 切换工具管理模式（前端 InputBar 已有会话中途切换，二次确认后调用）。
	 * <p>
	 * toolMode 影响 ChatContext 组装（sections 的隐藏工具段、toolDefinitions、fixedToolNames 与 SEARCH
	 * 动态装载）， 但 ChatContext 为 turn 级容器、每个 turn 由 {@code Assembler.initialize} 重建——切换只在
	 * turn 间生效， 故本方法与 {@code switchPermissionMode} 同类（纯元数据更新），无需调用
	 * {@link #applyAgentOrModelSwitch}：下一 turn 组装 ChatContext 时从 meta 读到新 toolMode，
	 * 并按新模式重装工具，旧模式（SEARCH）已搜索装载的工具经 {@code Session.clearDynamicToolNames} 全量清空后不再预装载，
	 * 即用户所感知的「切换后原 k-v（工具）缓存全盘失效、需重新搜索」。
	 * </p>
	 * <p>
	 * 链路一致：用 per-session {@code metaLock} 保护复合段（loadMeta + switchToolMode +
	 * clearDynamicToolNames + saveMeta），防止与 chatStream 的 StepEnded 互相覆盖。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param toolMode 新的工具管理模式，null 时聚合根内回退 ALL
	 * @param workspaceId 工作区 ID
	 * @return 更新后的会话信息
	 */
	public SessionResult switchToolMode(SessionId sessionId, ToolMode toolMode, WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		ensureSessionIdle(sessionId);
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		Session session = entry.metaLockRun(() -> {
			Session s = loadSessionOrThrow(sessionId);
			ToolMode current = s.toolMode();
			s.switchToolMode(toolMode);
			// 目标模式与当前不同时，清空搜索模式已装载的动态工具名单（跨模式残留会导致新模式下工具泄漏 / tools 前缀漂移）
			if (current != s.toolMode()) {
				s.clearDynamicToolNames();
			}
			saveMetaLocked(s);
			return s;
		});
		return SessionResult.from(session, workspace);
	}

	/**
	 * 切换本会话 TTS 语音播报开关（纯元数据更新，不影响 ChatContext 组装）。
	 * <p>
	 * TTS 开关是 per-session 属性，是否合成播放由会话级状态决定，不参与 ChatContext 组装， 因此无需调用
	 * {@link #applyAgentOrModelSwitch} 通知重载。链路与 {@code switchPermissionMode} 一致：用
	 * per-session {@code metaLock} 保护复合段（loadMeta + switchTtsEnabled + saveMeta），防止与
	 * chatStream 的 StepEnded 互相覆盖。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param enabled 是否启用本会话 TTS
	 * @param workspaceId 工作区 ID
	 * @return 更新后的会话信息
	 */
	public SessionResult switchTtsEnabled(SessionId sessionId, boolean enabled, WorkspaceId workspaceId) {
		Workspace workspace = loadWorkspaceOrThrow(workspaceId);
		// ponytail: TTS 开关是纯元数据，不影响当前 turn 的 ChatContext 组装，busy 时切换无害
		// （本 turn 已用旧开关创建了 TtsRequester，下个 turn 生效）。因此不调用 ensureSessionIdle，
		// 否则 AI 正在回复时用户无法通过麦克风联动打开 TTS（语音打断场景会被阻断）。
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		Session session = entry.metaLockRun(() -> {
			Session s = loadSessionOrThrow(sessionId);
			s.switchTtsEnabled(enabled);
			saveMetaLocked(s);
			return s;
		});
		return SessionResult.from(session, workspace);
	}

	/**
	 * 通知 turn 级容器内的 ChatContext 重载非事件流组件（sections）。
	 * <p>
	 * 统一处理 switchModel 场景：从已切换的 session 反查当前 agent/model，调用
	 * {@link ChatContextAssembler#reloadForSwitch} 产出 {@link AgentOrModelSwitchContext}，
	 * 通知 ChatContext 更新 sections。runtime/toolWhitelist 随 turn 级容器生命周期管理，下个 turn 由
	 * beginTurnCache 从 meta 重建，切换时无需在容器内更新。
	 * </p>
	 * <p>
	 * cache 为 null（turn 空闲）或 chatContext 为 null（会话从未发起过 turn）直接跳过——首次 turn 时会用新
	 * agent/model 创建 ChatContext，无需在切换时提前重载。ToolWhitelist 统一为"全部允许"（与
	 * {@link ChatStreamOrchestrator#doStart} 保持一致）。
	 * </p>
	 * @param cache turn 级容器（turn 空闲时为 null）
	 * @param sessionId 会话 ID
	 * @param session 已完成切换的 session 实例（metaLock 内的最新 meta，从 meta 加载）
	 * @param workspace 工作区聚合根
	 */
	private void applyAgentOrModelSwitch(TurnScopedCache cache, SessionId sessionId, Session session,
			Workspace workspace) {
		if (cache == null || cache.chatContext() == null) {
			return;
		}
		// 从 session 反查当前 agent/model（agent/model 在 metaLock 内已被切换）
		AgentDefinition agent = session.agent() != null
				? agentRegistry.findByName(session.agent(), workspace).orElse(null) : null;
		ToolWhitelist newToolWhitelist = ToolWhitelist.all(toolRegistry.allToolNames());
		AgentOrModelSwitchContext switchCtx = contextAssembler.reloadForSwitch(sessionId, workspace, session.model(),
				agent, newToolWhitelist, session.toolMode());
		cache.chatContext().onAgentOrModelSwitch(switchCtx.sections());
	}

	/**
	 * 运行中拒绝切换校验：session 正在执行 turn 时抛
	 * {@link BusinessException}({@link AppError#SESSION_BUSY})， 由全局异常处理器转为 409。切换只在 turn
	 * 间生效，运行中前端不触发（UI 禁用），后端兜底拒绝。
	 */
	private void ensureSessionIdle(SessionId sessionId) {
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getEntry(sessionId);
		if (entry != null && entry.execution().isBusy()) {
			throw new BusinessException(AppError.SESSION_BUSY, sessionId);
		}
	}

	// ============ 模型/agent/工具查询 ============

	/**
	 * 查询所有可用模型（按 provider 分组）。
	 */
	public List<ModelRegistry.ProviderModels> listModels() {
		return modelRegistry.listAvailableModels();
	}

	/**
	 * 查询默认模型。
	 */
	public ModelRegistry.DefaultModel defaultModel() {
		return modelRegistry.defaultModel();
	}

	// ============ 私有辅助方法 ============

	/**
	 * 加载 Workspace 聚合根，不存在抛 BusinessException(WORKSPACE_NOT_FOUND)（由全局异常处理器翻译为 404）
	 */
	private Workspace loadWorkspaceOrThrow(WorkspaceId workspaceId) {
		return workspaceRepository.findById(workspaceId)
			.orElseThrow(() -> new BusinessException(AppError.WORKSPACE_NOT_FOUND, workspaceId));
	}

	/**
	 * 加载 Session 聚合根，不存在抛 BusinessException(SESSION_NOT_FOUND)（由全局异常处理器翻译为 404）
	 */
	private Session loadSessionOrThrow(SessionId sessionId) {
		return sessionRepository.loadMeta(sessionId)
			.orElseThrow(() -> new BusinessException(AppError.SESSION_NOT_FOUND, sessionId));
	}

	/**
	 * 持久化 session 元信息（switchModel/switchPermissionMode 等纯元数据变更复用）。
	 * <p>
	 * switchModel/switchPermissionMode 都是 void 命令方法，仅更新聚合根字段不产出事件， 故本方法只调
	 * saveMeta。admitPrompt 不走此路径：其注释明确"admitPrompt 不改 timestamps，无需 saveMeta"。
	 * </p>
	 * <p>
	 * 调用约定：本方法含 saveMeta，必须在调用方的 metaLockRun 内调用， 以保证 loadMeta+修改+saveMeta 复合段原子性，防止与
	 * chatStream StepEnded 的 cost 累加互相覆盖。 {@link ReentrantLock} 可重入，嵌套调用安全。
	 * </p>
	 */
	private void saveMetaLocked(Session session) {
		sessionRepository.saveMeta(session);
	}

}
