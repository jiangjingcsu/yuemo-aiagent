package com.yuemo.ai.chat.application.channel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import com.yuemo.ai.chat.application.result.WorkspaceResult;
import com.yuemo.ai.chat.application.service.WorkspaceApplicationService;
import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkFileRefResolver;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkReplyAggregator;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.PermissionAsked;
import com.yuemo.ai.chat.domain.model.session.event.PromptAdmitted;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.TextDelta;
import com.yuemo.ai.chat.domain.model.session.event.TextEnded;
import com.yuemo.ai.chat.domain.model.session.event.ToolFailed;
import com.yuemo.ai.chat.domain.model.session.event.ToolStarted;
import com.yuemo.ai.chat.domain.model.session.event.ToolSuccess;
import com.yuemo.ai.chat.domain.model.session.event.TurnEnded;
import com.yuemo.ai.chat.domain.model.session.event.TurnFailed;
import com.yuemo.ai.chat.domain.model.session.event.TurnStarted;
import com.yuemo.ai.chat.domain.model.session.event.UserQuestionAsked;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.channel.LarkBindingStore;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.domain.port.channel.LarkTransport;

import lombok.extern.slf4j.Slf4j;

/**
 * 飞书全局事件流镜像（应用层用例：把任意来源（飞书/前端）会话的事件，按 workspace 归属目录反向查会话绑定后推送到飞书）。
 * <p>
 * 订阅入口由 {@link LarkChannelService}
 * 建立（{@code subscribeGlobal().publishOn(feishuScheduler)}），本类只负责 消费单个事件信封
 * {@link #handleEnvelope} 并维护 per-turn 回复聚合状态；{@link LarkCardActionHandler} 通过
 * {@link #isMirroring} / {@link #updatePermissionButton} / {@link #resolveFilePath}
 * 与本类协作。
 * </p>
 * <p>
 * 按 <b>turn 一卡</b> 聚合：{@code TurnStarted}（main agent）建卡并回显用户消息，期间各 step 的事件
 * （工具调用/权限询问/流式文本）全部聚合到同一张卡，{@code TurnEnded/TurnFailed} 收尾销毁——消除按 step 逐张建卡导致的空卡片。仅当该
 * session 的项目目录已绑定到飞书会话时才会产生推送（{@link #startReply} 建立的 {@code sessionChatIds}
 * 命中），未绑定目录的会话事件被静默忽略。
 * </p>
 * <p>
 * 事件 -> 展示的转化矩阵（必要事件展示、不冗余）：工具调用只显示「名称 + 成败一行」进过程区（折叠面板），
 * 权限/提问询问进过程区，流式文本进正文区，其余内部管理事件（压缩、标题、上下文等）静默忽略。
 * </p>
 * <p>
 * <b>查看文件双源策略</b>：工具产出（{@code ToolSuccess.outputPaths}，绝对路径、一定存在）为权威源；正文正则
 * （{@link LarkFileRefResolver}）为兜底（LLM 自由文本格式不可控）。两源合并去重后统一过 {@code Files.isRegularFile}
 * 存在性过滤，为每个存在项追加「查看文件」按钮。
 * </p>
 */
@Slf4j
public final class LarkTurnMirror {

	private final LarkTransport transport;

	private final LarkBindingStore bindingStore;

	private final WorkspaceApplicationService workspaceService;

	private final LarkConfigStore configStore;

	/** 进行中的回复发送状态：key = sessionId + {@link #KEY_SEP} + chatId（同一 session 可镜像到多个会话）。 */
	private final Map<String, LarkReplyAggregator> replyStates = new ConcurrentHashMap<>();

	/** 已建立回复的 (session -> 目标会话列表)，TurnStarted 写入、turn 终结时清理。 */
	private final Map<SessionId, List<String>> sessionChatIds = new ConcurrentHashMap<>();

	/** 暂存 PromptAdmitted 的用户消息文本，供 TurnStarted 建卡时回显（按 sessionId 索引）。 */
	private final Map<SessionId, String> pendingPrompts = new ConcurrentHashMap<>();

	/** workspaceId -> 项目目录 惰性缓存（workspace 动态创建，miss 时查 workspaceService 后缓存）。 */
	private final Map<WorkspaceId, Optional<String>> workspaceDirectories = new ConcurrentHashMap<>();

	/** 正文「查看文件」路径识别策略（domain 规则，无状态）。 */
	private final LarkFileRefResolver fileRefResolver = new LarkFileRefResolver();

	/** fileRef -> 本地文件绝对路径（短引用登记，避免把长路径塞进按钮回调 value）。 */
	private final Map<String, String> fileRefs = new ConcurrentHashMap<>();

	/** fileRef 自增序号（生成唯一短引用）。 */
	private final AtomicLong fileRefSeq = new AtomicLong();

	/**
	 * turn 期间工具真实产出的文件路径（per-session，ToolSuccess.outputPaths 收集，turn 结束合并到查看文件入口）。 key =
	 * sessionId；value = 工具产出绝对路径集合（去重）。
	 */
	private final Map<SessionId, Set<String>> toolOutputPaths = new ConcurrentHashMap<>();

	/** ReplyState 组合键分隔符。 */
	private static final String KEY_SEP = "::";

	public LarkTurnMirror(LarkTransport transport, LarkBindingStore bindingStore, LarkConfigStore configStore,
			WorkspaceApplicationService workspaceService) {
		this.transport = transport;
		this.bindingStore = bindingStore;
		this.configStore = configStore;
		this.workspaceService = workspaceService;
	}

	/**
	 * 全局事件流镜像处理：把任意来源（飞书/前端）会话的事件，按 workspace 归属目录反向查会话绑定后推送到飞书。
	 * @param envelope 事件信封（workspaceId 由 EventBus 在推送全局流前填充）
	 */
	public void handleEnvelope(EventEnvelope envelope) {
		SessionEvent event = envelope.data();
		SessionId sessionId = event.sessionId();
		// workspaceId 缺失（理论上 SSE 推送前已填充）或 sessionId 缺失时防御性跳过
		if (sessionId == null || envelope.workspaceId() == null) {
			return;
		}
		// PromptAdmitted：暂存用户消息文本，供 TurnStarted 建卡时回显
		if (event instanceof PromptAdmitted p) {
			pendingPrompts.put(sessionId, p.prompt());
			return;
		}
		// TurnStarted：main agent 建卡；subagent 委派行合并进父卡（不建新卡）
		if (event instanceof TurnStarted t) {
			if (t.parentInfo() != null) {
				appendToParentProcess(t.parentInfo().parentSessionId(), "🤖 委派子agent：" + t.parentInfo().agentName());
			}
			else {
				startReply(sessionId, envelope.workspaceId(), pendingPrompts.remove(sessionId));
			}
			return;
		}
		List<String> chatIds = sessionChatIds.get(sessionId);
		if (chatIds == null || chatIds.isEmpty()) {
			// 该 session 无飞书镜像目标（项目目录未绑定任何会话），跳过
			return;
		}
		boolean terminal = event instanceof TurnEnded || event instanceof TurnFailed;
		for (String chatId : chatIds) {
			LarkReplyAggregator aggregator = replyStates.get(key(sessionId, chatId));
			if (aggregator == null) {
				continue;
			}
			if (event instanceof TextDelta d) {
				aggregator.appendAndMaybePatch(d.delta(), configStore.current().patchThrottleMillis());
			}
			else if (event instanceof TextEnded) {
				aggregator.flush();
			}
			else if (event instanceof ToolStarted t) {
				aggregator.appendProcessStart(t.callId().value(), t.tool());
			}
			else if (event instanceof ToolSuccess t) {
				aggregator.appendProcessEnd(t.callId().value(), t.tool(), true, null);
				// 收集工具真实产出的外置文件路径（权威信号源，turn 结束合并到查看文件入口）
				if (t.result() != null && t.result().outputPaths() != null && !t.result().outputPaths().isEmpty()) {
					toolOutputPaths.computeIfAbsent(sessionId, k -> new HashSet<>()).addAll(t.result().outputPaths());
				}
			}
			else if (event instanceof ToolFailed t) {
				aggregator.appendProcessEnd(t.callId().value(), t.tool(), false, t.error().message());
			}
			else if (event instanceof PermissionAsked t) {
				appendPermissionButton(aggregator, t);
				aggregator.appendProcess("⚠️ 等待权限确认：" + t.toolName());
			}
			else if (event instanceof UserQuestionAsked) {
				aggregator.appendProcess("❓ 正在向你提问");
			}
			else if (terminal) {
				aggregator.flush();
				// turn 收尾：合并「工具真实产出」+「正文正则识别」两类文件路径，为存在项追加「查看文件」按钮（main turn 才做）
				if (!parentTurnOf(event)) {
					appendFileViewButtons(envelope.workspaceId(), aggregator, toolOutputPaths.remove(sessionId));
				}
				replyStates.remove(key(sessionId, chatId));
			}
		}
		if (terminal) {
			sessionChatIds.remove(sessionId);
		}
	}

	/**
	 * TurnStarted（main agent）：按 workspace 反向查会话绑定，为每个目标会话建立发送状态并发送占位卡。
	 * <p>
	 * 一个 turn 只建一张卡（卡片含折叠面板过程区 + 正文区占位）；{@code prompt} 经
	 * {@link LarkReplyAggregator#attachUserInput} 补发到卡片顶部的用户输入独立元素，确保会话内消息归属清晰。后续 step
	 * 的文本/工具/询问事件全部聚合到这张卡，{@code TurnEnded/TurnFailed} 时销毁。
	 * </p>
	 */
	private void startReply(SessionId sessionId, WorkspaceId workspaceId, String prompt) {
		List<String> chatIds = resolveChatIds(workspaceId);
		if (chatIds.isEmpty()) {
			return;
		}
		sessionChatIds.put(sessionId, chatIds);
		for (String chatId : chatIds) {
			LarkReplyAggregator aggregator = new LarkReplyAggregator(chatId, transport);
			replyStates.put(key(sessionId, chatId), aggregator);
			// 先发送空白占位卡，再回显用户输入到独立元素
			aggregator.attach(transport.sendText(chatId, ""));
			aggregator.attachUserInput(prompt);
		}
	}

	/**
	 * TurnEnded/TurnFailed 是否属于 subagent（parentInfo 非 null 为子会话 turn，不追加正文文件入口—— 子会话正文
	 * 已合并进父卡，入口应在父卡正文扫描时统一生成）。
	 */
	private static boolean parentTurnOf(SessionEvent event) {
		if (event instanceof TurnEnded t) {
			return t.parentInfo() != null;
		}
		if (event instanceof TurnFailed t) {
			return t.parentInfo() != null;
		}
		return false;
	}

	/**
	 * 合并「工具真实产出」+「正文正则识别」两类本地文件路径，为每个存在项追加「查看文件」按钮。
	 * @param workspaceId 工作区 ID（正文相对路径解析基准）
	 * @param aggregator 回复累加器（取最终正文 + messageId）
	 * @param toolPaths 工具真实产出的文件路径集合（可为 null/空）
	 */
	private void appendFileViewButtons(WorkspaceId workspaceId, LarkReplyAggregator aggregator, Set<String> toolPaths) {
		LinkedHashSet<String> candidates = new LinkedHashSet<>();
		if (toolPaths != null) {
			candidates.addAll(toolPaths);
		}
		String body = aggregator.text();
		if (body != null && !body.isBlank()) {
			String cwd = lookupDirectory(workspaceId).orElse(null);
			candidates.addAll(fileRefResolver.extractCandidates(body, cwd));
		}
		if (candidates.isEmpty()) {
			return;
		}
		for (String absPath : candidates) {
			if (!Files.isRegularFile(Path.of(absPath))) {
				continue;
			}
			String fileRef = registerFileRef(absPath);
			String fileName = Path.of(absPath).getFileName().toString();
			try {
				transport.appendFileViewButton(aggregator.messageId(), fileRef, fileName);
			}
			catch (UnsupportedOperationException e) {
				log.info("[LarkChannel] 组件级查看文件按钮不可用，跳过 | file={} | err={}", fileName, e.getMessage());
			}
		}
	}

	/** 登记 fileRef → 绝对路径（短引用，避免把长路径塞进按钮回调 value）。 */
	private String registerFileRef(String absPath) {
		String ref = "f" + fileRefSeq.incrementAndGet();
		fileRefs.put(ref, absPath);
		return ref;
	}

	/** 组装回复累加器组合键（sessionId + 分隔符 + chatId）。 */
	private String key(SessionId sessionId, String chatId) {
		return sessionId.value() + KEY_SEP + chatId;
	}

	/**
	 * 为一次权限询问在过程区下方追加权限确认按钮并登记元素 id。
	 * <p>
	 * 组件级新增按钮不可用（{@link UnsupportedOperationException}）或尚未建卡时静默跳过，仅保留后续文本行兜底。
	 * </p>
	 */
	private void appendPermissionButton(LarkReplyAggregator aggregator, PermissionAsked asked) {
		if (aggregator.messageId() == null) {
			return;
		}
		String callId = asked.callId().value();
		try {
			String elementId = transport.appendPermissionButton(aggregator.messageId(), callId, asked.toolName(),
					asked.askId().value(), asked.sessionId().value());
			aggregator.recordPermissionButton(callId, elementId);
		}
		catch (UnsupportedOperationException e) {
			// SDK 无法组件级新增按钮时降级为仅文本提示（业务语义不受影响）
			log.info("[LarkChannel] 组件级权限按钮新增不可用，降级为文本提示 | callId={} | err={}", callId, e.getMessage());
		}
	}

	/**
	 * subagent 委派行合并：把「🤖 委派子agent」状态行追加到父 session 的主卡过程区（不单独建卡）， 避免会话内卡片数量随子会话膨胀。父卡不存在（主
	 * turn 尚未建卡）时静默忽略。
	 */
	private void appendToParentProcess(SessionId parentSessionId, String line) {
		List<String> chatIds = sessionChatIds.get(parentSessionId);
		if (chatIds == null || chatIds.isEmpty()) {
			return;
		}
		for (String chatId : chatIds) {
			LarkReplyAggregator aggregator = replyStates.get(key(parentSessionId, chatId));
			if (aggregator != null) {
				aggregator.appendProcess(line);
			}
		}
	}

	/**
	 * workspaceId -> 绑定到其目录的所有会话 chat_id（反向查询，未绑定返回空列表）。
	 * <p>
	 * 目录解析带惰性缓存：workspace 动态创建（前端新建项目），miss 时查 workspaceService 后缓存。
	 * </p>
	 */
	private List<String> resolveChatIds(WorkspaceId workspaceId) {
		Optional<String> directory = workspaceDirectories.computeIfAbsent(workspaceId, this::lookupDirectory);
		return directory.map(bindingStore::chatIdsForDirectory).orElseGet(List::of);
	}

	/** workspaceId -> 项目目录（查不到返回 empty，如 workspace 已删除）。 */
	private Optional<String> lookupDirectory(WorkspaceId workspaceId) {
		return workspaceService.listWorkspaces()
			.stream()
			.filter(w -> workspaceId.equals(w.id()))
			.findFirst()
			.map(WorkspaceResult::cwd);
	}

	/** 会话是否正被指定飞书会话镜像（权限按钮回调的归属校验）。 */
	public boolean isMirroring(SessionId sessionId, String chatId) {
		List<String> activeChats = sessionChatIds.get(sessionId);
		return activeChats != null && activeChats.contains(chatId);
	}

	/**
	 * 权限按钮回调：组件级更新对应询问按钮为已处理状态（聚合器不存在时静默忽略；组件级 update 不可用时聚合器内部降级为过程区文本）。
	 * @param sessionId 会话 id
	 * @param chatId 目标会话
	 * @param callId 工具调用 id（定位按钮元素）
	 * @param effect 权限决策（ALLOW/DENY；null 表示未真正 resolve，不更新）
	 */
	public void updatePermissionButton(SessionId sessionId, String chatId, String callId, PermissionEffect effect) {
		LarkReplyAggregator aggregator = replyStates.get(key(sessionId, chatId));
		if (aggregator != null) {
			aggregator.updatePermissionButton(callId, effect);
		}
	}

	/** fileRef -> 本地文件绝对路径（「查看文件」回调定位；未登记返回 empty）。 */
	public Optional<String> resolveFilePath(String fileRef) {
		return Optional.ofNullable(fileRefs.get(fileRef));
	}

	/** 停止镜像：清空所有 per-turn 聚合状态（由 {@link LarkChannelService#stop} 调用）。 */
	public void stop() {
		sessionChatIds.clear();
		replyStates.clear();
		pendingPrompts.clear();
		toolOutputPaths.clear();
	}

}
