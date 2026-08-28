package com.yuemo.ai.chat.domain.model.session;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.InputMode;
import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.event.*;
import com.yuemo.ai.chat.domain.model.session.identity.AssistantMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.ReasoningId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TextId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.usage.Cost;
import com.yuemo.ai.chat.domain.model.session.usage.FinishReason;
import com.yuemo.ai.chat.domain.model.session.usage.TokenUsage;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.shared.Timestamps;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

import java.time.Instant;
import java.util.*;

/**
 * Session 聚合根 —— 会话生命周期与元数据管理的唯一入口。
 * <p>
 * 对齐 opencode 的 Session 概念。
 * </p>
 * <p>
 * 核心职责：
 * </p>
 * <ul>
 * <li>管理会话元信息（title/status/timestamps/workspaceId/agent/model）</li>
 * <li>提供命令方法产出 {@link SessionEvent}（仅元数据变更类事件），命令方法直接返回事件对象</li>
 * </ul>
 * <p>
 * 事件溯源原则：所有状态变化以 SessionEvent 形式产出，Repository 持久化事件，
 * 读取时通过 SessionProjector 重放事件流重建 Message 列表。
 * </p>
 * <p>
 * DDD 聚合根引用规则：Session 仅持有 {@link WorkspaceId}（值对象）作为对 Workspace 聚合根的引用，
 * 不持有整个 Workspace 实例——既符合"聚合根间只通过标识引用"的 DDD 原则，又避免 cwd 字符串散落。需要 cwd
 * 等运行时信息时，由应用层通过 WorkspaceRepository 加载 Workspace 派生。
 * </p>
 * <p>
 * 职责边界：Session 聚合根产出"会话级命令"事件（prompt 准入、agent/model 切换、压缩、回滚等）
 * 以及"step / tool 级状态变更"事件（StepStarted/Ended/Failed/Retrying、ToolStarted/Success/Failed/Truncated）。
 * 后者通过 {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks} 回调触发，
 * 由 infra 层 advisor / 工具监听器在 step / tool 边界调用，经 application 层
 * {@code OrchestratorStreamCallbacks} 分发到 Session 聚合根命令方法。
 * 流式文本 / 推理事件（TextDelta / ReasoningDelta 等）由 application 层
 * {@code MessageStreamHandler} 产出，不经过 Session 聚合根（不改聚合状态，属 LLM 输出的技术投影）。
 * 对话内容的视图投影（事件流 → SessionMessage 列表）由 {@code SessionProjector} 承担，
 * Session 不维护 turns 视图。
 * </p>
 * <p>
 * 命令流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant App as Application Service
 *     participant Sess as Session 聚合根
 *     participant Repo as Repository
 *     participant GW as SessionEventGateway
 *
 *     App->>Sess: admitPrompt(prompt)
 *     Sess-->>App: PromptAdmitted 事件
 *     App->>Repo: 持久化 prompt.admitted 事件
 *
 *     App->>Sess: appendUserMessage(messageId, text)
 *     Sess-->>App: Prompted 事件
 *     App->>Repo: 持久化 prompted 事件
 *
 *     App->>GW: chatStream(...)
 *     GW-->>App: StepStarted、Text系列、Tool系列、StepEnded 事件流
 *     App->>Repo: 持久化 durable 事件
 * ```
 * @formatter:on
 * <p>
 * <b>事件产出模式</b>：命令方法直接返回事件对象（而非入队共享队列），调用方拿到后立即发布到
 * {@code EventBus}。此模式天然线程安全——事件是命令方法的栈上返回值，归属调用方， 不存在共享队列的并发竞争。
 * </p>
 */
public class Session {

	private final SessionId id;

	private String title;

	private SessionStatus status;

	/**
	 * 所属工作区 ID（聚合根间引用，对齐 DDD "聚合根间只引用标识"原则）
	 */
	private final WorkspaceId workspaceId;

	private final String subpath;

	private String agent;

	private ModelSelector model;

	/**
	 * 当前权限模式（会话级状态机，控制工具执行时的权限检查行为）。
	 * <p>
	 * 对齐 claude code 的 PermissionMode 概念。持久化到 session.json，跨请求保持。 默认 DEFAULT，由
	 * {@link #switchPermissionMode} 切换。
	 * </p>
	 * <p>
	 * 与 agent 的 permissions 规则协同：agent permissions 定义"能用什么工具"， permissionMode
	 * 定义"工具调用时的权限检查行为"（如 PLAN 模式下修改类工具直接 deny）。
	 * </p>
	 */
	private PermissionMode permissionMode;

	/**
	 * 进入 plan 模式前的权限模式，退出 plan 模式时恢复。null 表示从未进入过 plan 模式或已退出。
	 */
	private PermissionMode prePlanMode;

	private Timestamps timestamps;

	private final RevertState revert;

	/**
	 * 父侧关系信息（子 session 指向父；主 session 为 null）。
	 * <p>
	 * 携带 parentSessionId / parentTurnId / parentStepId / rootTurnId / agentName / depth /
	 * task， 供 OrchestratorStreamCallbacks 查询 rootTurnId / parentSessionId 等——Spring AI
	 * gateway 与 ToolContext 不再透传领域 ID，callback 从 session.parentInfo() 自查。对齐 Claude Code 的
	 * subagents 设计。
	 * </p>
	 */
	private final ParentInfo parentInfo;

	/**
	 * 当前进行中的 turn 实体（命令侧状态机，非持久化运行时态）。
	 * <p>
	 * 封装 turnId / failed 标记 / parentInfo 状态与终结行为，{@link #startTurn} 创建、
	 * {@link #endTurn}/{@link #failTurn} 消费后置空。null 表示无进行中的 turn。
	 * </p>
	 */
	private Turn activeTurn;

	/**
	 * 最后一次 CompactionEnded 事件的位点（持久化到会话元信息）。
	 * <p>
	 * 供 ChatContext 初始化时 LLM 视图按需加载——从 cursor.seq 位点开始读取事件流，避免全量扫描历史事件（P5 修复）。
	 * </p>
	 */
	private CompactionCursor lastCompactionCursor = CompactionCursor.NONE;

	/**
	 * 本会话 TTS 语音播报开关（per-session，默认关闭）。
	 * <p>
	 * 持久化到会话元信息，跨请求/重启保留。由 {@link #switchTtsEnabled} 切换， 与全局配置解耦——每个 session
	 * 独立控制是否合成并播放语音。
	 * </p>
	 */
	private boolean ttsEnabled = false;

	/**
	 * 本会话工具管理模式（per-session，默认全量）。
	 * <p>
	 * 持久化到会话元信息，跨请求/重启保留。创建时从全局配置继承初值（{@code SessionApplicationService.createSession} 调用
	 * {@link #switchToolMode}），创建后完全不可变——不提供 REST API 切换，前端只读显示。 三种模式：
	 * {@link ToolMode#ALL} 全量注入、{@link ToolMode#HIDDEN} 隐藏两步中转、{@link ToolMode#SEARCH}
	 * 搜索动态装载。
	 * </p>
	 */
	private ToolMode toolMode = ToolMode.ALL;

	/**
	 * 搜索模式已动态装载的工具名名单（per-session，默认空）。
	 * <p>
	 * <b>保序</b>：迭代顺序即装载顺序，与 tools 数组中动态工具追加到固定工具之后的顺序一致。仅 {@link ToolMode#SEARCH} 模式被
	 * {@code SearchToolsToolExecutor} 填充（ALL/HIDDEN 不注入 SearchTools、 恒为空）。
	 * 持久化到会话元信息（meta.json），重启后 ChatContext 初始化时预装载进 ToolStore —— 同一 session 无需重复搜索工具，
	 * 且按原装载顺序重建 tools 数组，保证 KV 缓存前缀稳定、命中高效。
	 * </p>
	 */
	private List<String> dynamicToolNames = List.of();

	/**
	 * 私有构造器：通过工厂方法 create 或 reconstitute 创建
	 */
	private Session(SessionId id, String title, SessionStatus status, WorkspaceId workspaceId, String subpath,
			String agent, ModelSelector model, PermissionMode permissionMode, PermissionMode prePlanMode,
			Timestamps timestamps, RevertState revert, ParentInfo parentInfo, boolean ttsEnabled, ToolMode toolMode,
			List<String> dynamicToolNames) {
		if (id == null) {
			throw new IllegalArgumentException("会话 ID 不能为空");
		}
		if (status == null) {
			throw new IllegalArgumentException("会话状态不能为空");
		}
		if (workspaceId == null) {
			throw new IllegalArgumentException("工作区 ID 不能为空");
		}
		if (timestamps == null) {
			throw new IllegalArgumentException("会话时间戳不能为空");
		}
		this.id = id;
		this.title = title;
		this.status = status;
		this.workspaceId = workspaceId;
		this.subpath = subpath;
		this.agent = agent;
		this.model = model;
		this.permissionMode = permissionMode != null ? permissionMode : PermissionMode.DEFAULT;
		this.prePlanMode = prePlanMode;
		this.timestamps = timestamps;
		this.revert = revert;
		this.parentInfo = parentInfo;
		this.ttsEnabled = ttsEnabled;
		this.toolMode = toolMode != null ? toolMode : ToolMode.ALL;
		this.dynamicToolNames = dynamicToolNames != null ? List.copyOf(dynamicToolNames) : List.of();
	}

	/**
	 * 工厂方法：基于 Workspace 创建新会话。
	 * <p>
	 * 领域规则：从 Workspace 聚合根提取 {@link WorkspaceId} 作为 Session 对 Workspace 的引用。不派生 cwd
	 * 字符串，cwd 在需要时由应用层加载 Workspace 派生。
	 * </p>
	 * <p>
	 * title 固定为 null（未命名会话），由首条 prompt 后 {@code TitleGenerator} 异步生成并写回 meta。 用 null
	 * 而非哨兵字符串表示"未设置"，避免与用户真把标题改成某个特定字符串的语义混淆。
	 * </p>
	 * @param workspace 工作区聚合根（提供 workspaceId）
	 * @param agent 初始 agent，可为 null
	 * @param model 初始 model，可为 null
	 * @return 新创建的 Session（status=ACTIVE，title=null）
	 */
	public static Session create(Workspace workspace, String agent, ModelSelector model) {
		if (workspace == null) {
			throw new IllegalArgumentException("工作区不能为空");
		}
		SessionId id = SessionId.create();
		Timestamps timestamps = Timestamps.create();
		return new Session(id, null, SessionStatus.ACTIVE, workspace.id(), null, agent, model, null, null, timestamps,
				null, null, false, ToolMode.ALL, List.of());
	}

	/**
	 * 工厂方法：创建子 session（subagent 执行承载）。
	 * <p>
	 * 对齐 Claude Code 的 subagents 设计：子 session 复用父会话的 workspaceId，parentInfo 携带父侧关系信息。 子
	 * session 的事件持久化到父会话目录的 subagents/ 子目录下。
	 * </p>
	 * @param parentInfo 父侧关系信息（含 parentSessionId/parentTurnId/parentStepId/rootTurnId
	 * 等，非空）
	 * @param workspaceId 工作区 ID（取自父会话）
	 * @param agent 子 agent 名称
	 * @param model 子 agent 使用的模型
	 * @param permissionMode 权限模式（继承自父会话当前 permissionMode；null 时回退 DEFAULT）
	 * @param toolMode 工具管理模式（继承自父会话，保证主/子工具装配口径一致）
	 * @return 新创建的子 Session（status=ACTIVE，parentInfo 指向父侧关系）
	 */
	public static Session createSubagent(ParentInfo parentInfo, WorkspaceId workspaceId, String agent,
			ModelSelector model, PermissionMode permissionMode, ToolMode toolMode) {
		if (parentInfo == null) {
			throw new IllegalArgumentException("父侧关系信息 parentInfo 不能为空");
		}
		if (workspaceId == null) {
			throw new IllegalArgumentException("工作区 ID 不能为空");
		}
		SessionId id = SessionId.create();
		Timestamps timestamps = Timestamps.create();
		return new Session(id, null, SessionStatus.ACTIVE, workspaceId, null, agent, model, permissionMode, null,
				timestamps, null, parentInfo, false, toolMode, List.of());
	}

	/**
	 * 从持久化数据重构会话（不产出领域事件）。 供仓储实现使用，恢复聚合根状态。
	 * @param id 会话 ID
	 * @param title 标题
	 * @param status 状态
	 * @param workspaceId 工作区 ID
	 * @param subpath 子路径，可 null
	 * @param agent 当前 agent，可 null
	 * @param model 当前 model，可 null
	 * @param permissionMode 权限模式，null 时回退 DEFAULT（兼容旧数据）
	 * @param prePlanMode 进入 plan 模式前的权限模式，可 null（从未进入过 plan 模式）
	 * @param timestamps 时间戳
	 * @param revert 回滚状态，可 null
	 * @param parentInfo 父侧关系信息（子 session 指向父；主 session 为 null）
	 * @param lastCompactionCursor 最后一次压缩位点，可 null（无历史压缩）
	 * @param ttsEnabled 会话 TTS 语音播报开关；null 视为 false（兼容旧数据）
	 * @param toolMode 会话工具管理模式；null 视为 ALL（兼容旧数据）
	 * @param dynamicToolNames 搜索模式已动态装载的工具名名单（保序）；null 视为空（兼容旧数据）
	 * @return 重构的 Session
	 */
	public static Session reconstitute(SessionId id, String title, SessionStatus status, WorkspaceId workspaceId,
			String subpath, String agent, ModelSelector model, PermissionMode permissionMode,
			PermissionMode prePlanMode, Timestamps timestamps, RevertState revert, ParentInfo parentInfo,
			CompactionCursor lastCompactionCursor, Boolean ttsEnabled, ToolMode toolMode,
			List<String> dynamicToolNames) {
		Session session = new Session(id, title, status, workspaceId, subpath, agent, model, permissionMode,
				prePlanMode, timestamps, revert, parentInfo, ttsEnabled != null && ttsEnabled, toolMode,
				dynamicToolNames);
		session.lastCompactionCursor = lastCompactionCursor != null ? lastCompactionCursor : CompactionCursor.NONE;
		return session;
	}

	/**
	 * 返回搜索模式已动态装载的工具名名单（不可变快照，迭代顺序 = 装载顺序）。
	 * @return 动态装载工具名名单；可能为空
	 */
	public List<String> dynamicToolNames() {
		return dynamicToolNames;
	}

	/**
	 * 以 ToolStore 产出的有序名单替换会话持久化的动态工具名单（含<b>并集兜底</b>）。
	 * <p>
	 * 去重、保序、是否已加载判定等规则<b>内聚在领域对象 ToolStore</b>，本方法以 ToolStore 产出的名单为整体替换输入；
	 * 同时做<b>并集兜底</b>：以本聚合根既有名单为主（在前、保序），再把新名单中缺失的工具追加到末尾——即使某轮未预装载 （seed
	 * 缺失）也不会丢历史。正常路径下既有名单 ⊆ 新名单，兜底为空，结果即 ToolStore 名单原序，重启后按原装载顺序 重建 tools 数组、KV 缓存前缀稳定。仅
	 * {@code ToolMode.SEARCH} 会被填充，其它模式恒为空。
	 * </p>
	 * @param toolNames ToolStore 产出的有序名单；null 视为空名单
	 * @return true 表示名单真实变化（调用方据此决定是否持久化会话元信息）
	 */
	public boolean replaceDynamicToolNames(List<String> toolNames) {
		List<String> normalized = toolNames != null ? List.copyOf(toolNames) : List.of();
		// 并集兜底：既有名单在前（保序），再追加新名单中缺失的工具（去重）。正常路径退化为 ToolStore 原序，
		// seed 缺失时以既有名单为基兜底、不丢历史
		List<String> merged = new ArrayList<>(dynamicToolNames);
		for (String name : normalized) {
			if (!merged.contains(name)) {
				merged.add(name);
			}
		}
		List<String> result = merged.isEmpty() ? List.of() : List.copyOf(merged);
		if (result.equals(dynamicToolNames)) {
			return false;
		}
		dynamicToolNames = result;
		return true;
	}

	/**
	 * 清空搜索模式动态装载的工具名名单（切换工具管理模式时调用）。
	 * <p>
	 * 与 {@link #replaceDynamicToolNames} 的<b>并集兜底</b>语义相反：后者以既有名单为基追加新名单（防 seed 丢失历史），
	 * 不能用于清空。切换 toolMode 后原模式（SEARCH）装载的已搜索工具名单不再适用，需<b>全量置空</b>，
	 * 避免新模式下残留旧模式的动态工具（loadedToolNames 注入 tools 数组导致工具泄漏 / tools 前缀漂移使 KV 缓存失效）， 下个 turn
	 * 按新模式重新搜索装载。
	 * </p>
	 * @return true 表示名单真实发生变化（调用方据此决定是否持久化会话元信息）
	 */
	public boolean clearDynamicToolNames() {
		if (dynamicToolNames.isEmpty()) {
			return false;
		}
		dynamicToolNames = List.of();
		return true;
	}

	// ============ 命令方法（产出 SessionEvent） ============

	/**
	 * 准入 prompt。 产出 {@link PromptAdmitted} 事件并返回，调用方负责发布到 EventBus。
	 * <p>
	 * 对齐 opencode 真两段式：admit 同步段仅分配 promptMessageId + 校验 + 产出 PromptAdmitted， 不产出
	 * Prompted（用户消息正式写入对话历史由异步段 doStart 开头调用 {@link #appendUserMessage} 完成）。
	 * </p>
	 * @param prompt 用户提问文本
	 * @return PromptAdmitted 事件（携带 promptMessageId，调用方可从事件取 ID）
	 */
	public PromptAdmitted admitPrompt(String prompt) {
		ensureActive();
		if (prompt == null || prompt.isBlank()) {
			throw new IllegalArgumentException("提问内容不能为空");
		}
		PromptMessageId promptMessageId = PromptMessageId.create();
		Instant now = Instant.now();
		return new PromptAdmitted(id, promptMessageId, prompt, now);
	}

	/**
	 * 追加用户消息。 产出 {@link Prompted} 事件并返回。
	 * <p>
	 * 对齐 opencode 真两段式：由异步段 doStart 开头调用（promote 阶段）， 将用户消息正式写入对话历史。与
	 * {@link #admitPrompt}（同步段产出 PromptAdmitted）分离。
	 * </p>
	 * <p>
	 * 本重载不携带图片附件，等价于 {@link #appendUserMessage(PromptMessageId, String, List, Map, List)}
	 * 传空 List。
	 * </p>
	 * @param promptMessageId admitPrompt 返回的 promptMessageId
	 * @param prompt 用户提问文本（含 {@code <skill name="xxx" />} 标记，前端显示用）
	 * @param referencedSkills 用户通过 / 引用的 skill 名称列表（空列表表示无引用）
	 * @param skillDescriptions skill name -> description 映射（空 Map 表示无引用）
	 * @return Prompted 事件
	 */
	public Prompted appendUserMessage(PromptMessageId promptMessageId, String prompt, List<String> referencedSkills,
			Map<String, String> skillDescriptions) {
		return appendUserMessage(promptMessageId, prompt, referencedSkills, skillDescriptions, List.of());
	}

	/**
	 * 追加用户消息（携带图片附件）。 产出 {@link Prompted} 事件并返回。
	 * <p>
	 * 携带 {@link MediaRef} 列表的多模态重载，供 ChatStreamOrchestrator 把前端上传的图片 URL 透传到对话历史。 media 由
	 * {@link Prompted} 事件持久化，MessageStore 回放时透传到
	 * {@code ChatContextMessage.user(messageId, text, media)}。
	 * </p>
	 * @param promptMessageId admitPrompt 返回的 promptMessageId
	 * @param prompt 用户提问文本（含 {@code <skill name="xxx" />} 标记，前端显示用）
	 * @param referencedSkills 用户通过 / 引用的 skill 名称列表（空列表表示无引用）
	 * @param skillDescriptions skill name -> description 映射（空 Map 表示无引用）
	 * @param media 用户消息图片附件列表（{@link MediaRef}），空 List 表示无附件
	 * @return Prompted 事件
	 */
	public Prompted appendUserMessage(PromptMessageId promptMessageId, String prompt, List<String> referencedSkills,
			Map<String, String> skillDescriptions, List<MediaRef> media) {
		return appendUserMessage(promptMessageId, prompt, referencedSkills, skillDescriptions, media, InputMode.TEXT);
	}

	/**
	 * 追加用户消息（携带图片附件与输入来源）。
	 * <p>
	 * 完整重载：{@code inputMode} 标记用户输入来源（打字/语音转写），由 ChatStreamOrchestrator 从
	 * {@code AdmitPromptCommand} 透传。prompt 字段存转写原文；voice 来源的消息在 MessageStore 构建 LLM
	 * 视图时才动态包装语音上下文（存储与 LLM 视图分离，历史/显示不受包装污染）。
	 * </p>
	 * @param promptMessageId admitPrompt 返回的 promptMessageId
	 * @param prompt 用户提问文本（含 {@code <skill name="xxx" />} 标记，前端显示用）
	 * @param referencedSkills 用户通过 / 引用的 skill 名称列表（空列表表示无引用）
	 * @param skillDescriptions skill name -> description 映射（空 Map 表示无引用）
	 * @param media 用户消息图片附件列表（{@link MediaRef}），空 List 表示无附件
	 * @param inputMode 用户输入来源（null 视为 {@link InputMode#TEXT}）
	 * @return Prompted 事件
	 */
	public Prompted appendUserMessage(PromptMessageId promptMessageId, String prompt, List<String> referencedSkills,
			Map<String, String> skillDescriptions, List<MediaRef> media, InputMode inputMode) {
		ensureActive();
		if (promptMessageId == null) {
			throw new IllegalArgumentException("消息 ID 不能为空");
		}
		Instant now = Instant.now();
		// turnId 由 startTurn 预先设置到 activeTurn，此处取出填入 Prompted 事件
		// 让 UserMessage 在投影时能直接从事件获取 turnId，无需反查
		TurnId turnId = this.activeTurn != null ? this.activeTurn.turnId() : null;
		Prompted event = new Prompted(id, turnId, promptMessageId, prompt,
				referencedSkills != null ? referencedSkills : List.of(),
				skillDescriptions != null ? skillDescriptions : Map.of(), media != null ? media : List.of(),
				inputMode != null ? inputMode : InputMode.TEXT, now);
		this.timestamps = timestamps.touch();
		return event;
	}

	/**
	 * 更新会话标题，产出 {@link SessionTitleUpdated} 事件并返回。
	 * <p>
	 * 与 {@link #switchModel} 不同——标题更新是用户可感知的会话级变更（侧边栏/列表实时刷新）， 需要 SSE 推送给前端， 故产出 durable
	 * 事件走事件流路径，而非仅更新 session.json 元数据。
	 * </p>
	 * @param title 新标题（非空非 blank，由调用方保证已清理截断）
	 * @return SessionTitleUpdated 事件
	 */
	public SessionTitleUpdated updateTitle(String title) {
		ensureActive();
		if (title == null || title.isBlank()) {
			throw new IllegalArgumentException("标题不能为空");
		}
		this.title = title;
		this.timestamps = timestamps.touch();
		return new SessionTitleUpdated(id, title, Instant.now());
	}

	/**
	 * 解析当前 turn 使用的 agent 名称。
	 * <p>
	 * 领域规则：command 覆盖优先（非空时取 trim 后的 command），未指定时回落到 session 持有的 {@link #agent}
	 * （SSOT——会话创建时写入此字段，下个 turn 应继承而非走默认 agent）。返回 null 表示 session 也未配置 agent， 由调用方决定是否走
	 * {@code agentRegistry.defaultAgent()}。
	 * </p>
	 * <p>
	 * 只返回名称字符串，不查 registry —— registry 查找是应用层职责，避免 Session 依赖 AgentRegistry 端口。
	 * </p>
	 * @param commandAgent command 携带的 agent 名称覆盖，可为 null
	 * @return 解析出的 agent 名称，可能为 null
	 */
	public String resolveAgentName(String commandAgent) {
		return (commandAgent != null && !commandAgent.isBlank()) ? commandAgent.trim() : this.agent;
	}

	// ============ turn 生命周期管理（turn=message 模型，turnId 独立生成与 messageId 解耦） ============

	/**
	 * 开启新 turn（主签名，接收完整 {@link AgentSnapshot}）。
	 * <p>
	 * 领域规则：独立生成 turnId（turn_ 前缀）和 assistantMessageId（amsg_ 前缀），产出 TurnStarted 事件（携带
	 * userMessageId + assistantMessageId + parentInfo）并返回，调用方可从事件取 turnId。 内部以
	 * {@link Turn} 实体记录 turnId、{@link AgentSnapshot}、failed 标记和 parentInfo 供后续 step 命令与
	 * {@link #endTurn}/{@link #failTurn} 使用，failed 状态初始化为 false。
	 * </p>
	 * <p>
	 * 对齐设计文档 3.4 节：turn 启动时从 AgentRegistry 读取 AgentDefinition，构造 AgentSnapshot 注入 Turn，
	 * turn 内配置不变。AgentSnapshot 驱动 step 数上限检查（{@link Turn#startStep}）与 TTS 编排配置（应用层
	 * MessageStreamHandler 据此创建 TtsTriggerPolicy/TtsRequester）。
	 * </p>
	 * <p>
	 * 调用约束：一次只能有一个进行中的 turn，重复调用会抛 IllegalStateException（说明上次未正常终结）。
	 * </p>
	 * @param userMessageId 触发该 turn 的用户消息 ID
	 * @param agentSnapshot turn 启动时注入的 agent 配置快照（非空，含 maxSteps/toolPermissions）
	 * @param modelSelector turn 使用的 model（前端展示 + LLM 调用用，可被 command 覆盖于
	 * AgentSnapshot.modelId）
	 * @param parentInfo subagent 父侧关系信息，main agent 传 null
	 * @return TurnStarted 事件（携带 turnId，调用方可从事件取）
	 */
	public TurnStarted startTurn(PromptMessageId userMessageId, AgentSnapshot agentSnapshot,
			ModelSelector modelSelector, ParentInfo parentInfo) {
		ensureActive();
		if (userMessageId == null) {
			throw new IllegalArgumentException("userMessageId 不能为空");
		}
		if (agentSnapshot == null) {
			throw new IllegalArgumentException("agentSnapshot 不能为空");
		}
		if (this.activeTurn != null) {
			throw new IllegalStateException("已有未终结的 turn: " + this.activeTurn.turnId());
		}
		TurnId turnId = TurnId.create();
		AssistantMessageId assistantMessageId = AssistantMessageId.create();
		this.activeTurn = new Turn(turnId, agentSnapshot, parentInfo);
		return new TurnStarted(id, turnId, userMessageId, assistantMessageId, agentSnapshot.agentName(), modelSelector,
				Instant.now(), parentInfo);
	}

	/**
	 * 获取当前进行中的 turn ID。
	 * <p>
	 * turnId 已由 {@link #startTurn} 持久化在 session 状态中，外部不应再持有局部副本。
	 * </p>
	 * @return 当前 turnId，无进行中的 turn 时返回 null
	 */
	public TurnId currentTurnId() {
		return activeTurn != null ? activeTurn.turnId() : null;
	}

	/**
	 * 获取当前进行中的 step ID。
	 * <p>
	 * 委托 {@link Turn#currentStepId()} 查询，供工具 / application 层经
	 * {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks#currentStepId} 端口获取，
	 * 替代原 advisor context / ToolContext 的 turnId 透传。无进行中的 step 时返回 null。
	 * </p>
	 * @return 当前 stepId，无进行中的 step 时返回 null
	 */
	public StepId currentStepId() {
		return activeTurn != null ? activeTurn.currentStepId() : null;
	}

	// ============ Step / Tool 命令方法 ============
	// 由 StreamCallbacks 回调触发，聚合根产出事件并维护不变式。
	// 替代原 infra 层 advisor 直接 new 事件的模式，实现"事件产生权归聚合根"。

	/**
	 * 开启新 step（每轮 LLM 调用前触发）。 委托 {@link Turn#startStep} 创建 {@link Step} 实体并产出
	 * {@link StepStarted} 事件，返回 {@link StepStartOutcome}（含事件与本次开启触发的 turn 终结原因）。
	 * <p>
	 * 由 {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks#onStepStart} 回调触发。
	 * 聚合根内部校验不变式（activeTurn 非空）。
	 * </p>
	 * @param agent 当前 Agent 标识，可 null
	 * @param model 使用的模型选择器，可 null
	 * @return {@link StepStartOutcome}：含 StepStarted 事件（含分配的 stepId）与 step 开启时触发的 turn
	 * 终结原因（正常开启为 null，达到 step 上限时为 {@link TurnEndReason#STEP_LIMIT_REACHED}）
	 */
	public StepStartOutcome startStep(String agent, ModelSelector model) {
		ensureActive();
		if (this.activeTurn == null) {
			throw new IllegalStateException("无进行中的 turn，无法开启 step");
		}
		return activeTurn.startStep(id, agent, model, Instant.now());
	}

	/**
	 * 标记当前 turn 因输出截断而终结（transient 状态，不产出事件）。
	 * <p>
	 * 由 {@code OrchestratorStreamCallbacks} 在 {@code onOutputTruncated} 回调中调用， 委托
	 * {@link Turn#markOutputTruncated} 置 endReason=OUTPUT_TRUNCATED， turn 终结时
	 * {@link Turn#finish} 以该 reason 产出 TurnEnded。
	 * </p>
	 */
	public void markOutputTruncated() {
		ensureActive();
		if (this.activeTurn == null) {
			throw new IllegalStateException("无进行中的 turn，无法标记输出截断");
		}
		activeTurn.markOutputTruncated();
	}

	/**
	 * 正常结束 step。 委托 {@link Turn#endStep} 产出 {@link StepEnded} 事件并返回。
	 * <p>
	 * 无工具调用轮由 advisor.doAfterStream 回调，有工具调用轮由 ParallelToolCallingManager 回调。
	 * </p>
	 * @param stepId 由 {@link #startStep} 返回的 stepId
	 * @param finish 结束原因
	 * @param cost 费用，可 null
	 * @param tokens Token 用量，可 null
	 * @param files 本 Step 触及的文件列表，可 null / 空列表
	 * @return StepEnded 事件
	 */
	public StepEnded endStep(StepId stepId, FinishReason finish, Cost cost, TokenUsage tokens, List<String> files) {
		ensureActive();
		if (this.activeTurn == null) {
			throw new IllegalStateException("无进行中的 turn，无法结束 step");
		}
		return activeTurn.endStep(id, stepId, finish, cost, tokens, files, Instant.now());
	}

	/**
	 * step 失败（不可重试错误 / 可重试错误超过重试次数）。 委托 {@link Turn#failStep} 产出 {@link StepFailed} 事件并标记
	 * turn 失败，后续 {@link #endTurn} 据此产出 {@link TurnFailed}。
	 * <p>
	 * 替代原 {@code onStepFailed()} 方法——事件产出与 turn 失败标记内聚到同一命令方法。
	 * </p>
	 * @param stepId 失败的 step 标识
	 * @param error 错误信息
	 * @return StepFailed 事件
	 */
	public StepFailed failStep(StepId stepId, ErrorInfo error) {
		ensureActive();
		if (this.activeTurn == null) {
			throw new IllegalStateException("无进行中的 turn，无法标记 step 失败");
		}
		return activeTurn.failStep(id, stepId, error, Instant.now());
	}

	/**
	 * step 重试（可重试错误，未超重试次数）。 委托 {@link Turn#retryStep} 产出 {@link StepRetrying} 事件。
	 * @param stepId 重试的 step 标识
	 * @param attempt 第几次重试（从 1 开始，由 {@link Step#retry} 校验 ≥ 1）
	 * @param error 触发重试的错误信息
	 * @return StepRetrying 事件
	 */
	public StepRetrying retryStep(StepId stepId, int attempt, ErrorInfo error) {
		ensureActive();
		if (this.activeTurn == null) {
			throw new IllegalStateException("无进行中的 turn，无法重试 step");
		}
		return activeTurn.retryStep(id, stepId, attempt, error, Instant.now());
	}

	/**
	 * 工具调用开始。 委托 {@link Turn#startToolCall} 产出 {@link ToolStarted} 事件并返回。
	 * @param stepId 当前 step 标识
	 * @param callId 工具调用 ID（LLM tool_call.id 原值）
	 * @param tool 工具名称
	 * @param input 解析后的工具入参 Map
	 * @param provider 提供商标识，可 null
	 * @return ToolStarted 事件
	 */
	public ToolStarted startToolCall(StepId stepId, ToolCallId callId, String tool, Map<String, Object> input,
			String provider) {
		ensureActive();
		if (this.activeTurn == null) {
			throw new IllegalStateException("无进行中的 turn，无法开始工具调用");
		}
		return activeTurn.startToolCall(id, stepId, callId, tool, input, provider, Instant.now());
	}

	/**
	 * 工具调用成功。 委托 {@link Turn#finishToolCall} 产出 {@link ToolSuccess} 事件并返回。
	 * @param stepId 当前 step 标识
	 * @param callId 工具调用 ID
	 * @param tool 工具名称
	 * @param result 工具执行结果
	 * @param provider 提供商标识，可 null
	 * @return ToolSuccess 事件
	 */
	public ToolSuccess finishToolCall(StepId stepId, ToolCallId callId, String tool, ToolResult result,
			String provider) {
		ensureActive();
		if (this.activeTurn == null) {
			throw new IllegalStateException("无进行中的 turn，无法完成工具调用");
		}
		return activeTurn.finishToolCall(id, stepId, callId, tool, result, provider, Instant.now());
	}

	/**
	 * 工具调用失败。 委托 {@link Turn#failToolCall} 产出 {@link ToolFailed} 事件并返回。
	 * @param stepId 当前 step 标识
	 * @param callId 工具调用 ID
	 * @param tool 工具名称
	 * @param error 错误信息
	 * @param provider 提供商标识，可 null
	 * @return ToolFailed 事件
	 */
	public ToolFailed failToolCall(StepId stepId, ToolCallId callId, String tool, ErrorInfo error, String provider) {
		ensureActive();
		if (this.activeTurn == null) {
			throw new IllegalStateException("无进行中的 turn，无法标记工具调用失败");
		}
		return activeTurn.failToolCall(id, stepId, callId, tool, error, provider, Instant.now());
	}

	/**
	 * 工具调用被 LLM 输出截断。 委托 {@link Turn#truncateToolCall} 产出 {@link ToolTruncated} 事件并返回。
	 * <p>
	 * 残缺 tool call（arguments 空串或非合法 JSON）被过滤后，对每个残缺 tool call 产出此事件。 落盘但不进入
	 * ChatContext（避免下一轮 LLM 请求 400）。
	 * </p>
	 * @param stepId 当前 step 标识
	 * @param callId 被截断的 tool call ID
	 * @param toolName 被截断的工具名
	 * @param arguments 被截断的原始 arguments
	 * @param finishReason 触发截断的原始 finish_reason
	 * @param reasonDesc 面向用户的中文描述
	 * @return ToolTruncated 事件
	 */
	public ToolTruncated truncateToolCall(StepId stepId, ToolCallId callId, String toolName, String arguments,
			String finishReason, String reasonDesc) {
		ensureActive();
		if (this.activeTurn == null) {
			throw new IllegalStateException("无进行中的 turn，无法标记工具调用截断");
		}
		return activeTurn.truncateToolCall(id, stepId, callId, toolName, arguments, finishReason, reasonDesc,
				Instant.now());
	}

	// ============ 完整事实命令（durable 事件产出，对齐设计文档 3.1 / 5.4 节） ============
	// 由应用层 MessageStreamHandler 在流式输出完成时调用，领域层只接收"完整事实"，不感知流式状态。
	// 与 startStep/endStep 等 step 边界命令并列，但语义是"step 内完整内容产出"而非"step 生命周期变更"。

	/**
	 * 文本流结束，产出 {@link TextEnded} 事件（携带完整文本，durable 持久化）并返回。
	 * <p>
	 * 由 {@code MessageStreamHandler.completeText()} 在 LLM 文本输出结束时调用。 完整文本经本命令持久化，投影重建时直接从
	 * {@code TextEnded.text} 恢复 AssistantMessage 文本内容块。
	 * </p>
	 * @param stepId 当前 step 标识
	 * @param textId 文本流 ID（由 Handler 生成，非空）
	 * @param text 完整文本（允许空字符串，但不允许 null）
	 * @return TextEnded 事件
	 */
	public TextEnded completeText(StepId stepId, TextId textId, String text) {
		ensureActiveTurn();
		return activeTurn.completeText(stepId, textId, text, id(), Instant.now());
	}

	/**
	 * 推理流结束，产出 {@link ReasoningEnded} 事件（携带完整推理文本，durable 持久化）并返回。
	 * @param stepId 当前 step 标识
	 * @param reasoningId 推理流 ID（由 Handler 生成，非空）
	 * @param reasoningKey 从 metadata 解析推理内容时命中的 key（可为 null，老数据场景）
	 * @param text 完整推理文本（允许空字符串，但不允许 null）
	 * @return ReasoningEnded 事件
	 */
	public ReasoningEnded completeReasoning(StepId stepId, ReasoningId reasoningId, String reasoningKey, String text) {
		ensureActiveTurn();
		return activeTurn.completeReasoning(stepId, reasoningId, reasoningKey, text, id(), Instant.now());
	}

	/**
	 * 终结当前 turn（正常路径）。
	 * <p>
	 * 领域规则：委托 {@link Turn#finish} 按 failed 标记产出 TurnEnded 或 TurnFailed 事件（互斥）并返回，
	 * 调用方负责发布到 EventBus。前端投影器据此 finalize turn builder 为一条 AssistantMessage。事件产出后清空 turn
	 * 状态。
	 * </p>
	 * @return TurnEnded 或 TurnFailed 事件（按 failed 标记二选一）；无进行中的 turn 时返回 null
	 */
	public SessionEvent endTurn() {
		if (this.activeTurn == null) {
			return null;
		}
		Turn turn = this.activeTurn;
		this.activeTurn = null;
		return turn.finish(id, Instant.now());
	}

	/**
	 * 终结当前 turn（ErrorInfo 便捷重载）。
	 * <p>
	 * 调用方已通过
	 * {@link com.yuemo.ai.chat.infrastructure.ai.chat.gateway.LlmStreamErrorClassifier#classify}
	 * 构造好完整 ErrorInfo（含 message/code/details/retryable）时使用，避免重复构造。 适用于
	 * ChatStreamOrchestrator 的 doOnError 路径——advisor 链外的 LLM 错误兜底。
	 * </p>
	 * @param errorInfo 已构造好的错误信息
	 * @return TurnFailed 事件
	 */
	public TurnFailed failTurn(ErrorInfo errorInfo) {
		TurnId turnId = this.activeTurn != null ? this.activeTurn.turnId() : TurnId.create();
		ParentInfo parentInfo = this.activeTurn != null ? this.activeTurn.parentInfo() : null;
		this.activeTurn = null;
		return new TurnFailed(id, turnId, errorInfo, Instant.now(), parentInfo);
	}

	/**
	 * 用户取消终结 turn —— 产出 TurnEnded(USER_CANCELLED)。
	 * <p>
	 * 由应用层 {@code ChatStreamOrchestrator} 在 completion 异常为
	 * {@link java.util.concurrent.CancellationException}（用户点击停止/主动中断）时调用，产出可控终结事件
	 * （reason=USER_CANCELLED）， 前端据此最终化 turn builder 为一条 cancelled 的 AssistantMessage。
	 * 修复缺口 G2：此前 USER_CANCELLED 已定义但全代码库无人产出。
	 * </p>
	 * @return TurnEnded 事件（reason=USER_CANCELLED）
	 */
	public SessionEvent endTurnWithUserCancelled() {
		ensureActiveTurn();
		Instant now = Instant.now();
		SessionEvent turnEnded = activeTurn.finishWithReason(id(), TurnEndReason.USER_CANCELLED, "用户取消", now);
		this.activeTurn = null;
		return turnEnded;
	}

	/**
	 * 切换 model（纯元数据更新，不产出 SessionEvent，不投影为消息）。
	 * <p>
	 * 语义：仅更新聚合根 model 字段 + 时间戳，由 {@code publishEventsAndSaveMeta}
	 * 持久化到会话元信息。用户切换模型应同时更新用户级配置文件默认模型 + session 元数据中的 model 字段。
	 * </p>
	 * @param model 新的 model
	 */
	public void switchModel(ModelSelector model) {
		ensureActive();
		if (model == null) {
			throw new IllegalArgumentException("model 不能为空");
		}
		this.model = model;
		this.timestamps = timestamps.touch();
	}

	/**
	 * 切换权限模式（纯元数据更新，不产出 SessionEvent，不投影为消息）。
	 * <p>
	 * 语义同 {@link #switchModel}：仅更新聚合根 permissionMode 字段 + 时间戳， 由
	 * {@code publishEventsAndSaveMeta} 持久化到会话元信息。
	 * </p>
	 * <p>
	 * 调用方：PlanEnter/ExitPlanMode 工具（进入/退出 PLAN 模式）、前端 PermissionMode 切换 API、 未来可能的
	 * acceptEdits 切换入口。
	 * </p>
	 * @param permissionMode 新的权限模式，null 时回退 DEFAULT
	 */
	public void switchPermissionMode(PermissionMode permissionMode) {
		ensureActive();
		this.permissionMode = permissionMode != null ? permissionMode : PermissionMode.DEFAULT;
		this.timestamps = timestamps.touch();
	}

	/**
	 * 切换本会话 TTS 语音播报开关（纯元数据更新，不产出 SessionEvent）。
	 * <p>
	 * 语义同 {@link #switchModel}/{@link #switchPermissionMode}：仅更新聚合根 ttsEnabled 字段 + 时间戳，
	 * 由应用层 {@code saveMeta} 持久化到会话元信息。每个 session 独立控制 TTS 合成播放，默认关闭。
	 * </p>
	 * @param enabled 是否启用本会话 TTS
	 */
	public void switchTtsEnabled(boolean enabled) {
		ensureActive();
		this.ttsEnabled = enabled;
		this.timestamps = timestamps.touch();
	}

	/**
	 * 本会话 TTS 语音播报开关是否开启。
	 * @return true 表示本会话启用 TTS 合成播放
	 */
	public boolean ttsEnabled() {
		return ttsEnabled;
	}

	/**
	 * 设置本会话工具管理模式（仅创建时由应用层从全局配置继承初值，创建后不可变）。
	 * <p>
	 * 纯元数据更新，不产出 SessionEvent：工具管理模式是会话创建期一次性决策， 创建后不提供 REST API 切换，故不引入 SessionEvent（对齐
	 * switchTtsEnabled 的纯元数据语义）。
	 * </p>
	 * @param toolMode 工具管理模式
	 */
	public void switchToolMode(ToolMode toolMode) {
		ensureActive();
		this.toolMode = toolMode != null ? toolMode : ToolMode.ALL;
		this.timestamps = timestamps.touch();
	}

	/**
	 * 本会话工具管理模式。
	 * @return 工具管理模式（ALL/HIDDEN/SEARCH）
	 */
	public ToolMode toolMode() {
		return toolMode;
	}

	/**
	 * 进入 plan 模式：保存当前权限模式为 prePlanMode，切换到 PLAN。
	 * <p>
	 * 如果当前已经是 PLAN 模式，不做任何操作（防重复进入）。
	 * </p>
	 */
	public void enterPlanMode() {
		ensureActive();
		if (this.permissionMode == PermissionMode.PLAN) {
			return;
		}
		this.prePlanMode = this.permissionMode;
		this.permissionMode = PermissionMode.PLAN;
		this.timestamps = timestamps.touch();
	}

	/**
	 * 退出 plan 模式：恢复到 prePlanMode。
	 * <p>
	 * 安全回退：如果 prePlanMode 为 null 或本身就是 PLAN，恢复到 DEFAULT。
	 * </p>
	 */
	public void exitPlanMode() {
		ensureActive();
		PermissionMode restore = (this.prePlanMode != null && this.prePlanMode != PermissionMode.PLAN)
				? this.prePlanMode : PermissionMode.DEFAULT;
		this.permissionMode = restore;
		this.prePlanMode = null;
		this.timestamps = timestamps.touch();
	}

	/** 获取进入 plan 模式前的权限模式（用于退出时恢复） */
	public PermissionMode prePlanMode() {
		return prePlanMode;
	}

	/**
	 * 解析当前 turn 使用的模型。
	 * <p>
	 * 领域规则：command 覆盖优先（provider+model 任一非空时按 command 构造），未指定时回落到 session 持有的
	 * {@link #model}。可能返回 null（session.model 未配置且未传 command 覆盖），由调用方决定是否抛友好错误。
	 * </p>
	 * <p>
	 * 与 {@link #switchModel} 对称：switchModel 是写入，resolveModel 是读取（带 command 覆盖）。
	 * </p>
	 * @param provider 模型提供商覆盖，可为 null
	 * @param model 模型名称覆盖，可为 null
	 * @return 解析出的 ModelSelector，可能为 null
	 */
	public ModelSelector resolveModel(String provider, String model) {
		return ModelSelector.ofIfPresent(provider, model).orElse(this.model);
	}

	/**
	 * 解析当前 turn 使用的模型，null 时直接抛领域异常（不依赖调用方记得校验）。
	 * <p>
	 * 领域规则：开启 turn 必须有有效 model，session.model 未配置且未传 command 覆盖时为非法状态。 下沉校验避免每个调用方 都得记得写
	 * {@code if (modelSelector == null) throw ...} 样板。
	 * </p>
	 * <p>
	 * 异常类型选 {@link IllegalStateException}：model 为 null 反映"会话状态未就绪"（未配置 model 就尝试开
	 * turn），属状态非法而非参数非法。异常被编排器 catch 块捕获转为 TurnFailed 事件推送前端。
	 * </p>
	 * @param provider 模型提供商覆盖，可为 null
	 * @param model 模型名称覆盖，可为 null
	 * @return 解析出的 ModelSelector，保证非 null
	 * @throws IllegalStateException 未配置模型时抛出，错误信息面向用户可读
	 */
	public ModelSelector resolveOrThrowModel(String provider, String model) {
		ModelSelector resolved = resolveModel(provider, model);
		if (resolved == null) {
			throw new IllegalStateException("未配置模型提供商(provider)和模型名称(model)，请在设置中配置或创建会话时指定");
		}
		return resolved;
	}

	// ============ 元数据更新方法（不产出 SessionEvent，仅更新会话元信息） ============

	/**
	 * 归档会话。 仅更新 status，不产出 SessionEvent（status 变更直接覆盖会话元信息）。
	 */
	public void archive() {
		if (status != SessionStatus.ACTIVE) {
			throw new BusinessException(AppError.SESSION_NOT_ACTIVE, status.desc());
		}
		this.status = SessionStatus.ARCHIVED;
		this.timestamps = timestamps.touch();
	}

	/**
	 * 恢复归档会话（unarchive）。仅更新 status，不产出 SessionEvent。
	 */
	public void unarchive() {
		if (status != SessionStatus.ARCHIVED) {
			throw new BusinessException(AppError.SESSION_NOT_ACTIVE, status.desc());
		}
		this.status = SessionStatus.ACTIVE;
		this.timestamps = timestamps.touch();
	}

	// ============ 状态谓词（封装状态判定规则，避免外部伸手进 status 枚举比较） ============

	/**
	 * 是否活跃会话（可执行命令操作）
	 */
	public boolean isActive() {
		return status == SessionStatus.ACTIVE;
	}

	/**
	 * 是否已归档（listSessions 过滤场景使用，避免应用层拿 status 枚举比较）
	 */
	public boolean isArchived() {
		return status == SessionStatus.ARCHIVED;
	}

	/**
	 * 获取最后压缩位点（供 Initializer LLM 视图按需加载）
	 */
	public CompactionCursor lastCompactionCursor() {
		return lastCompactionCursor;
	}

	// ============ 私有校验方法 ============

	private void ensureActive() {
		if (status != SessionStatus.ACTIVE) {
			throw new BusinessException(AppError.SESSION_NOT_ACTIVE, status.desc());
		}
	}

	/**
	 * 校验会话活跃且存在进行中的 turn。
	 * <p>
	 * 封装完整事实命令（{@link #completeText}/{@link #completeReasoning}/{@link #completeAudio}/
	 * {@link #failAudio}/{@link #markOutputTruncated}）的公共前置不变式：会话必须 ACTIVE 且 activeTurn
	 * 非空。 这些命令由应用层在 step/turn 进行中调用，无 turn 时属非法状态，fast-fail 暴露调用时序错误。
	 * </p>
	 */
	private void ensureActiveTurn() {
		ensureActive();
		if (this.activeTurn == null) {
			throw new IllegalStateException("无进行中的 turn，无法执行 step 级命令");
		}
	}

	// ============ Getter ============

	public SessionId id() {
		return id;
	}

	public String title() {
		return title;
	}

	public SessionStatus status() {
		return status;
	}

	/**
	 * 所属工作区 ID。
	 * <p>
	 * 对齐 DDD "聚合根间只引用标识"原则——Session 只持有 WorkspaceId 而不持有 Workspace 实例， cwd 等运行时信息由应用层通过
	 * WorkspaceRepository 加载 Workspace 后派生。
	 * </p>
	 */
	public WorkspaceId workspaceId() {
		return workspaceId;
	}

	public String subpath() {
		return subpath;
	}

	public String agent() {
		return agent;
	}

	public ModelSelector model() {
		return model;
	}

	/**
	 * 当前权限模式。
	 * <p>
	 * 会话级状态机，控制工具执行时的权限检查行为。默认 DEFAULT，由 {@link #switchPermissionMode} 切换。
	 * </p>
	 * @return 当前权限模式，保证非 null
	 */
	public PermissionMode permissionMode() {
		return permissionMode;
	}

	public Timestamps timestamps() {
		return timestamps;
	}

	public RevertState revert() {
		return revert;
	}

	/**
	 * 父侧关系信息（子 session 指向父；主 session 为 null）。
	 * <p>
	 * 携带 parentSessionId / parentTurnId / parentStepId / rootTurnId / agentName / depth /
	 * task， 供 OrchestratorStreamCallbacks 查询 rootTurnId / parentSessionId 等——Spring AI
	 * gateway 与 ToolContext 不再透传领域 ID，callback 从 session.parentInfo() 自查。
	 * </p>
	 */
	public ParentInfo parentInfo() {
		return parentInfo;
	}

	/**
	 * 父会话 ID（便捷访问器，从 parentInfo 派生；主 session 为 null）。
	 * <p>
	 * 供 SessionPathCache / YuemoJsonlSessionRepository 等仅需 parentSessionId 做路径定位的场景使用，
	 * 避免调用方判空 parentInfo 后再取 parentSessionId。
	 * </p>
	 */
	public SessionId parentSessionId() {
		return parentInfo != null ? parentInfo.parentSessionId() : null;
	}

}
