package com.yuemo.ai.chat.interfaces.controller.core;

import java.util.List;
import java.util.Set;
import java.util.EnumSet;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.yuemo.ai.chat.application.command.CreateSessionCommand;
import com.yuemo.ai.chat.application.result.SessionResult;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.domain.enums.ChangedSection;
import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.usage.UsageSnapshot;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.dto.ContextInfoResponse;
import com.yuemo.ai.chat.interfaces.dto.CreateSessionRequest;
import com.yuemo.ai.chat.interfaces.dto.SessionInfoResponse;
import com.yuemo.ai.chat.interfaces.dto.SwitchPermissionModeRequest;
import com.yuemo.ai.chat.interfaces.dto.SwitchModelRequest;
import com.yuemo.ai.chat.interfaces.dto.SwitchToolModeRequest;
import com.yuemo.ai.chat.interfaces.dto.SwitchTtsEnabledRequest;
import jakarta.validation.Valid;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 会话管理控制器（REST）。
 * <p>
 * 提供会话的创建、查询、删除、归档接口。 会话文件按 workspaceId 隔离存储，所有查询接口需传 workspaceId 定位工作区。
 * </p>
 * <p>
 * 对齐 opencode 的 /api/session 端点设计：
 * </p>
 * <ul>
 * <li>POST /api/session — 创建会话</li>
 * <li>GET /api/session — 列出会话</li>
 * <li>GET /api/session/:id — 获取会话详情</li>
 * <li>GET /api/session/:id/context — 查询上下文信息（结构化，供前端 ContextPanel）</li>
 * <li>GET /api/session/:id/events — 拉取 durable 历史事件（设计 X：与 workspace SSE 互补）</li>
 * <li>DELETE /api/session/:id — 删除会话</li>
 * </ul>
 * <p>
 * 注意：agent/model 切换已改为 per-turn 覆盖（POST /api/session/:id/prompt 时传 provider/model/agent
 * 字段）， 不再提供 per-session 持久化切换端点。
 * </p>
 */
@RestController
@RequestMapping("/api/session")
public class SessionController {

	private final SessionApplicationService applicationService;

	public SessionController(SessionApplicationService applicationService) {
		this.applicationService = applicationService;
	}

	/** 创建会话 */
	@PostMapping
	public ResponseEntity<SessionInfoResponse> create(@Valid @RequestBody CreateSessionRequest request) {
		CreateSessionCommand command = request.toCommand();
		SessionResult result = applicationService.createSession(command);
		return ResponseEntity.status(HttpStatus.CREATED).body(SessionInfoResponse.from(result));
	}

	/** 列出会话（按 workspaceId 定位工作区） */
	@GetMapping
	public List<SessionInfoResponse> list(@RequestParam String workspaceId,
			@RequestParam(defaultValue = "false") boolean includeArchived) {
		return applicationService.listSessions(WorkspaceId.of(workspaceId), includeArchived)
			.stream()
			.map(SessionInfoResponse::from)
			.toList();
	}

	/** 查询会话详情（仅元信息，不含消息） */
	@GetMapping("/{id}")
	public SessionInfoResponse get(@PathVariable String id, @RequestParam String workspaceId) {
		return SessionInfoResponse.from(applicationService.getSession(SessionId.of(id), WorkspaceId.of(workspaceId)));
	}

	/**
	 * 查询当前 session 的上下文信息（结构化，供前端 ContextPanel 解析和显示）。
	 * <p>
	 * 返回 ChatContext 的结构化信息：统计快照（token 数/阈值/消息条数/压缩状态/百分比，始终返回）+ 系统提示词分段元数据 +
	 * 消息摘要列表（textPreview 截断前 100 字符）+ 工具白名单。 会话从未发起过 turn 时返回空快照。
	 * </p>
	 * <p>
	 * <b>按模块拉取</b>：可选 {@code sections} 查询参数（逗号分隔，值为 {@code system/messages/tools}），
	 * 指定时仅返回对应模块， 其他模块字段为 null（统计快照始终返回）。未指定时全量返回（兼容旧调用）。 前端收到 ContextChangedSignal 后根据
	 * changedSections 标记组装 sections 参数，仅拉取变化的模块以节省带宽。
	 * </p>
	 * @param id 会话 ID
	 * @param workspaceId 工作区 ID
	 * @param sections 可选，指定拉取的模块（逗号分隔，如 {@code "system,tools"}），未指定时全量拉取
	 * @return 上下文信息（未请求的模块字段为 null）
	 */
	@GetMapping("/{id}/context")
	public ContextInfoResponse getContext(@PathVariable String id, @RequestParam String workspaceId,
			@RequestParam(required = false) String sections) {
		Set<ChangedSection> parsed = parseSections(sections);
		return ContextInfoResponse
			.from(applicationService.getContextInfo(SessionId.of(id), WorkspaceId.of(workspaceId), parsed));
	}

	/**
	 * 解析 sections 查询参数为 ChangedSection 集合。
	 * <p>
	 * 输入 {@code null}/空串/全空白 → 返回 null（表示全量拉取）。 否则按逗号分隔解析，无效值忽略（不抛错，兼容前端误传）。
	 * </p>
	 * @param sections 逗号分隔的 sections 字符串（如 "system,messages"）
	 * @return 解析后的 ChangedSection 集合，null 表示全量拉取
	 */
	private Set<ChangedSection> parseSections(String sections) {
		if (sections == null || sections.isBlank()) {
			return null;
		}
		Set<ChangedSection> result = EnumSet.noneOf(ChangedSection.class);
		for (String token : sections.split(",")) {
			String trimmed = token.trim();
			if (trimmed.isEmpty()) {
				continue;
			}
			try {
				result.add(ChangedSection.fromCode(trimmed));
			}
			catch (IllegalArgumentException ignored) {
				// 无效值忽略，兼容前端误传
			}
		}
		return result.isEmpty() ? null : result;
	}

	/**
	 * 拉取指定 session 的 durable 历史事件（设计 X：与 workspace SSE 互补）。
	 * <p>
	 * 设计 X（纯 live 管道）：workspace SSE 只推 live 事件，durable 历史通过本 REST 端点按需拉取。 前端切回 session
	 * 时调用本方法 拉取 afterSeq 之后的 durable 事件，重建 turn/消息视图。 客户端断线重连时传入最后看到的 seq 作为 after 游标。
	 * </p>
	 * @param id 会话 ID
	 * @param workspaceId 工作区 ID（仅校验存在）
	 * @param after 游标 seq，null 或 -1 表示从头读取，&gt;=1 表示跳过前 after 个 durable 事件
	 * @return durable 事件信封列表（按 version 升序）
	 */
	@GetMapping("/{id}/events")
	public List<EventEnvelope> listEvents(@PathVariable String id, @RequestParam String workspaceId,
			@RequestParam(required = false) Long after) {
		// after=null 或 after=-1 视为从头读取（对齐 opencode 的 ?after=-1 语义）
		Long afterSeq = (after == null || after < 0) ? null : after;
		return applicationService.listEvents(SessionId.of(id), afterSeq, WorkspaceId.of(workspaceId));
	}

	/**
	 * 拉取指定 session 的音频事件历史（独立音频事件流回放）。
	 * <p>
	 * 音频事件（AudioStarted/AudioEnded/AudioFailed）持久化在独立的 {@code <sessionId>.audio.jsonl}，
	 * 与主对话事件流解耦（见设计文档 七）。前端重新打开会话时调用本端点重建每个 step 的音频播放器， 回放完全基于音频事件流，不依赖主对话消息投影。
	 * </p>
	 * @param id 会话 ID
	 * @param workspaceId 工作区 ID（仅校验存在）
	 * @param after 游标 seq，null 或 -1 表示从头读取，&gt;=1 表示跳过前 after 个音频 durable 事件
	 * @return 音频事件信封列表（按 version 升序）
	 */
	@GetMapping("/{id}/audio")
	public List<EventEnvelope> listAudioEvents(@PathVariable String id, @RequestParam String workspaceId,
			@RequestParam(required = false) Long after) {
		Long afterSeq = (after == null || after < 0) ? null : after;
		return applicationService.listAudioEvents(SessionId.of(id), afterSeq, WorkspaceId.of(workspaceId));
	}

	/**
	 * 拉取指定 session 的历史音频文件字节（历史回放用）。
	 * <p>
	 * 前端按 {@code AudioEnded.meta.audioRef} 调用本端点获取实际音频字节（AudioDelta 为 live 不落盘，
	 * 回放只靠已持久化的音频文件）。audioRef 为相对该会话音频根目录的相对路径，由 application 层委托 {@code AudioFilePort}
	 * 解析并做路径穿越防护。
	 * </p>
	 * @param id 会话 ID
	 * @param workspaceId 工作区 ID
	 * @param ref 音频文件相对路径（如 {@code {turnId}/{stepId}/seg_1.mp3}）
	 * @return 音频文件字节（Content-Type 按扩展名探测，探测失败回退 octet-stream）
	 */
	@GetMapping("/{id}/audio/file")
	public ResponseEntity<Resource> getAudioFile(@PathVariable String id, @RequestParam String workspaceId,
			@RequestParam String ref) {
		Path audioFile = applicationService.resolveAudioFilePath(WorkspaceId.of(workspaceId), SessionId.of(id), ref);
		MediaType contentType = probeMediaType(audioFile);
		return ResponseEntity.ok().contentType(contentType).body(new FileSystemResource(audioFile));
	}

	/**
	 * 按文件扩展名探测 Content-Type（WebFlux 不自动探测本地文件类型）。
	 * <p>
	 * 探测失败回退 {@code application/octet-stream}，保证二进制可下。
	 * </p>
	 * @param file 音频文件路径
	 * @return 探测到的 MediaType
	 */
	private MediaType probeMediaType(Path file) {
		try {
			String mime = Files.probeContentType(file);
			if (mime != null) {
				return MediaType.parseMediaType(mime);
			}
		}
		catch (IOException e) {
			// 探测失败回退 octet-stream，不影响返回
		}
		return MediaType.APPLICATION_OCTET_STREAM;
	}

	/**
	 * 查询会话的 token 用量账本（session 级 + turn 级 + step 级真实 token 消耗）。
	 * <p>
	 * 返回由 LLM 调用返回的真实 usage 累计的不可变快照，供前端 ContextPanel 用量区块展示。 turn 空闲时返回持久化基线；turn
	 * 执行中返回实时（含进行中 turn 已累计的 step 明细）。
	 * </p>
	 * @param id 会话 ID
	 * @param workspaceId 工作区 ID
	 * @return 用量快照（sessionTotals + 各 turn 明细含 step）
	 */
	@GetMapping("/{id}/usage")
	public UsageSnapshot getUsage(@PathVariable String id, @RequestParam String workspaceId) {
		return applicationService.getSessionUsage(SessionId.of(id), WorkspaceId.of(workspaceId));
	}

	/**
	 * 手动压缩上下文（用户点击"压缩"按钮触发）。
	 * <p>
	 * 同步阻塞直到压缩完成。压缩进度通过 SSE 事件流（CompactionStarted/CompactionEnded） 实时推送给前端。session
	 * 正在进行中（busy）时抛 IllegalStateException，由全局异常处理器转换为 500。
	 * </p>
	 * <p>
	 * 线程模型：压缩链路内部（SpringAiHiddenAgentExecutor）会对 LLM 调 {@code blockLast()} 同步阻塞， 禁止在
	 * Netty eventloop 线程上执行。返回 {@link Mono} 并用 {@link Schedulers#boundedElastic}
	 * 切换线程，避免阻塞 reactor-http-nio 线程（对齐
	 * ImageUploadController/AudioUploadController/MediaController 惯例）。{@code then()} 保证
	 * 压缩完成后返回 200 空响应，行为与同步 void 版本一致。
	 * </p>
	 */
	@PostMapping("/{id}/compact")
	public Mono<Void> compact(@PathVariable String id, @RequestParam String workspaceId) {
		return Mono.fromRunnable(() -> applicationService.compactSession(SessionId.of(id), WorkspaceId.of(workspaceId)))
			.subscribeOn(Schedulers.boundedElastic())
			.then();
	}

	/** 删除会话 */
	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@PathVariable String id, @RequestParam String workspaceId) {
		applicationService.deleteSession(SessionId.of(id), WorkspaceId.of(workspaceId));
	}

	/** 归档会话 */
	@PostMapping("/{id}/archive")
	public SessionInfoResponse archive(@PathVariable String id, @RequestParam String workspaceId) {
		return SessionInfoResponse
			.from(applicationService.archiveSession(SessionId.of(id), WorkspaceId.of(workspaceId)));
	}

	/** 恢复归档会话（status: ARCHIVED -> ACTIVE） */
	@PostMapping("/{id}/unarchive")
	public SessionInfoResponse unarchive(@PathVariable String id, @RequestParam String workspaceId) {
		return SessionInfoResponse
			.from(applicationService.unarchiveSession(SessionId.of(id), WorkspaceId.of(workspaceId)));
	}

	/**
	 * 切换会话权限模式。
	 * <p>
	 * 持久化到 session.json（与 switchModel 一致），控制工具执行时的权限检查行为。 前端已有会话切换模式时调用； 草稿态在
	 * createSession 时传初始 permissionMode，无需调本端点。
	 * </p>
	 */
	@PutMapping("/{id}/permission-mode")
	public SessionInfoResponse switchPermissionMode(@PathVariable String id, @RequestParam String workspaceId,
			@Valid @RequestBody SwitchPermissionModeRequest request) {
		PermissionMode mode = request.permissionMode();
		return SessionInfoResponse
			.from(applicationService.switchPermissionMode(SessionId.of(id), mode, WorkspaceId.of(workspaceId)));
	}

	/**
	 * 切换工具管理模式。
	 * <p>
	 * 持久化到 session.json，控制工具暴露给 LLM 的策略。前端 InputBar 已有会话中途切换前经二次确认 后调用；草稿态在 createSession
	 * 时传初始 toolMode，无需调本端点。切换清空搜索模式已装载的动态工具名单， 使原工具 k-v 缓存失效、下一 turn 按新模式重装。
	 * </p>
	 */
	@PutMapping("/{id}/tool-mode")
	public SessionInfoResponse switchToolMode(@PathVariable String id, @RequestParam String workspaceId,
			@Valid @RequestBody SwitchToolModeRequest request) {
		ToolMode mode = request.toolMode();
		return SessionInfoResponse
			.from(applicationService.switchToolMode(SessionId.of(id), mode, WorkspaceId.of(workspaceId)));
	}

	/**
	 * 切换会话模型（改 session meta，一次发送一次）。
	 * <p>
	 * 模型是 session 属性，由前端修改 session meta 持久化，不走 per-turn prompt 覆盖。 session 进行中（busy）时抛
	 * 409。
	 * </p>
	 */
	@PutMapping("/{id}/model")
	public SessionInfoResponse switchModel(@PathVariable String id, @RequestParam String workspaceId,
			@Valid @RequestBody SwitchModelRequest request) {
		return SessionInfoResponse.from(applicationService.switchModel(SessionId.of(id), request.provider(),
				request.model(), WorkspaceId.of(workspaceId)));
	}

	/**
	 * 切换会话 TTS 播报开关（改 session meta，per-session）。
	 * <p>
	 * TTS 开关是 session 属性，由前端 InputBar 喇叭按钮 / 麦克风联动修改 session meta 持久化， 不修改全局
	 * settings.json。session 进行中（busy）时抛 409。
	 * </p>
	 */
	@PutMapping("/{id}/tts-enabled")
	public SessionInfoResponse switchTtsEnabled(@PathVariable String id, @RequestParam String workspaceId,
			@Valid @RequestBody SwitchTtsEnabledRequest request) {
		return SessionInfoResponse.from(applicationService.switchTtsEnabled(SessionId.of(id),
				Boolean.TRUE.equals(request.enabled()), WorkspaceId.of(workspaceId)));
	}

}
