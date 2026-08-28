package com.yuemo.ai.chat.application.channel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.application.command.AdmitPromptCommand;
import com.yuemo.ai.chat.application.command.CreateSessionCommand;
import com.yuemo.ai.chat.application.command.CreateWorkspaceCommand;
import com.yuemo.ai.chat.application.result.SessionResult;
import com.yuemo.ai.chat.application.result.WorkspaceResult;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.application.service.WorkspaceApplicationService;
import com.yuemo.ai.chat.domain.model.channel.lark.ChatWorkspaceBindings;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkBindOption;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkDirectoryResolver;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkSwitchCommand;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkWhitelistPolicy;
import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.channel.LarkBindingStore;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.domain.port.channel.LarkInboundMessage;
import com.yuemo.ai.chat.domain.port.channel.LarkTransport;

import lombok.extern.slf4j.Slf4j;

/**
 * 飞书入站消息处理器（应用层用例：白名单校验 -> {@code /yuemo} 通用命令或 prompt -> 目录解析 -> 确保会话 -> admitPrompt）。
 * <p>
 * 由 {@link LarkChannelService#start} 注册为 transport 的消息回调（{@link LarkTransport#start}）。
 * 回复推送不在此处建立订阅，统一走全局镜像订阅 {@link LarkTurnMirror#handleEnvelope}。
 * </p>
 * <p>
 * <b>{@code /yuemo} 通用指令</b>：带参数直接绑定目录，无参数按绑定状态推卡片（见 {@link #handleGeneralCommand}）。
 * <b>信任边界</b>：目录以本机路径为准且需真实存在，禁止通过消息文本越权覆盖到任意路径；目录不存在时拒绝绑定并提示。
 * </p>
 * <p>
 * <b>DDD 分层</b>：本类只做编排（入站消息 -> 调用应用服务），不承载领域逻辑。白名单（{@link LarkWhitelistPolicy}）、
 * {@code /yuemo} 通用命令协议（{@link LarkSwitchCommand}）、目录解析（{@link LarkDirectoryResolver}）均为
 * domain 无状态策略；目录存在性校验（IO）与路径规范化保留在本类编排内（对齐 domain 保持纯净的约定）。
 * </p>
 */
@Slf4j
public final class LarkInboundHandler {

	private final LarkTransport transport;

	private final LarkBindingStore bindingStore;

	private final LarkConfigStore configStore;

	private final WorkspaceApplicationService workspaceService;

	private final SessionApplicationService sessionService;

	/** 白名单规则（domain 领域策略，无状态，应用层直接持有）。 */
	private final LarkWhitelistPolicy whitelistPolicy = new LarkWhitelistPolicy();

	/** 目录解析规则（domain 领域策略，无状态，应用层直接持有）。 */
	private final LarkDirectoryResolver directoryResolver = new LarkDirectoryResolver();

	/** 切换工作区/会话卡片渲染器（{@code /yuemo} 命令与切换回调共用）。 */
	private final LarkSwitchCardSender switchCardSender;

	public LarkInboundHandler(LarkTransport transport, LarkBindingStore bindingStore, LarkConfigStore configStore,
			WorkspaceApplicationService workspaceService, SessionApplicationService sessionService,
			LarkSwitchCardSender switchCardSender) {
		this.transport = transport;
		this.bindingStore = bindingStore;
		this.configStore = configStore;
		this.workspaceService = workspaceService;
		this.sessionService = sessionService;
		this.switchCardSender = switchCardSender;
	}

	/**
	 * 处理一条入站消息（白名单校验 -> {@code /yuemo} 通用命令或 prompt -> 解析 -> 确保会话 -> admitPrompt）。
	 * @param message 入站消息
	 */
	public void onInboundMessage(LarkInboundMessage message) {
		LarkConfig config = configStore.current();
		if (!whitelistPolicy.isAllowed(config, message)) {
			log.info("[LarkChannel] 忽略未授权来源 | chatId={} | userId={}", message.chatId(), message.userId());
			return;
		}
		if (LarkSwitchCommand.isCommand(message.text())) {
			handleGeneralCommand(message);
			return;
		}
		Optional<String> directory = directoryResolver.resolve(message, config, bindingStore::directoryForChat);
		if (directory.isEmpty()) {
			sendBindingGuide(message.chatId());
			return;
		}
		WorkspaceResult workspace = resolveWorkspace(directory.get());
		SessionId sessionId = resolveSessionId(message.chatId(), message.userId(), workspace.id());
		try {
			sessionService.admitPrompt(sessionId, new AdmitPromptCommand(message.text(), null));
			log.info("[LarkChannel] 已受理 | chatId={} | userId={} | sessionId={}", message.chatId(), message.userId(),
					sessionId);
		}
		catch (RuntimeException e) {
			transport.sendError(message.chatId(), "受理失败：" + e.getMessage());
			log.warn("[LarkChannel] admitPrompt 失败 | sessionId={} | err={}", sessionId, e.getMessage());
		}
	}

	/**
	 * 处理「/yuemo」通用指令：带参数直接绑定目录，无参数按绑定状态推卡片。
	 * <p>
	 * <b>带参数（{@code /yuemo <项目目录>}）</b>：把当前会话绑定到指定项目目录（覆盖式绑定，保留其它已绑定项目）。 这是信任
	 * 边界：目录以本机路径为准且需真实存在，禁止通过消息文本越权覆盖到任意路径；目录不存在时拒绝绑定并提示。
	 * </p>
	 * <p>
	 * <b>无参数（{@code /yuemo}）</b>：智能入口 —— 会话已绑定项目时推送「一卡两区块」切换卡片（上区可切换工作区按钮 + 下区
	 * 当前工作区会话按钮），未绑定任何项目时退化为绑定引导卡（与未绑定 prompt 同口径）。
	 * </p>
	 */
	private void handleGeneralCommand(LarkInboundMessage message) {
		Optional<String> argument = LarkSwitchCommand.parseArgument(message.text());
		if (argument.isPresent()) {
			bindDirectory(message, argument.get());
			return;
		}
		Optional<ChatWorkspaceBindings> bindings = bindingStore.workspaceBindingsForChat(message.chatId());
		if (bindings.isEmpty()) {
			sendBindingGuide(message.chatId());
			return;
		}
		switchCardSender.sendSwitchCard(message.chatId(), message.userId());
		log.info("[LarkChannel] 已发送切换卡片 | chatId={} | activeWorkspace={} | userId={}", message.chatId(),
				bindings.get().activeWorkspaceId(), message.userId());
	}

	/**
	 * 把当前会话绑定到指定项目目录（覆盖式绑定，保留其它已绑定项目）。
	 * <p>
	 * 信任边界：目录以本机路径为准且需真实存在，目录不存在时拒绝绑定并提示，避免把飞书会话绑到一个无效项目上。 目录存在性校验（IO） 与路径规范化在此编排（对齐
	 * domain 保持纯净的约定）。
	 * </p>
	 * @param message 入站消息（chatId 为目标会话）
	 * @param raw 待绑定的原始目录串（尚未校验/规范化）
	 */
	private void bindDirectory(LarkInboundMessage message, String raw) {
		Path path = Path.of(raw);
		if (!Files.isDirectory(path)) {
			transport.sendError(message.chatId(), "目录不存在：'" + raw + "'，请确认路径正确后可再试。");
			return;
		}
		String directory = path.toAbsolutePath().normalize().toString();
		WorkspaceResult workspace = resolveWorkspace(directory);
		bindingStore.bindWorkspace(message.chatId(), workspace.id().value().toString(), directory, workspace.name());
		transport.sendError(message.chatId(), "已绑定当前会话到项目：" + directory);
		log.info("[LarkChannel] 会话已绑定项目 | chatId={} | workspaceId={} | directory={}", message.chatId(),
				workspace.id().value(), directory);
	}

	/**
	 * 发送项目绑定引导卡片：列出现有 workspace 供用户点选绑定。
	 * <p>
	 * 无可选 workspace（前端尚未创建任何项目）时退化为纯文本提示，引导用户先去前端创建项目或使用 {@code /yuemo <项目目录>} 直接绑定。
	 * </p>
	 */
	private void sendBindingGuide(String chatId) {
		List<LarkBindOption> options = workspaceService.listWorkspaces()
			.stream()
			.map(w -> new LarkBindOption(w.id().value().toString(), w.name()))
			.toList();
		if (options.isEmpty()) {
			transport.sendError(chatId, "当前还没有可绑定的项目，请先在客户端创建项目后回到本会话，或使用 /yuemo <项目目录> 直接绑定。");
			return;
		}
		transport.sendBindGuideCard(chatId, options);
		log.info("[LarkChannel] 已发送项目绑定引导卡片 | chatId={} | optionCount={}", chatId, options.size());
	}

	/**
	 * 目录 -> WorkspaceResult（返回结果同时带 id 与展示名供绑定；同一 cwd 的复用由
	 * {@link WorkspaceApplicationService#createWorkspace} 幂等兜底，此处不再重复查重）。
	 */
	private WorkspaceResult resolveWorkspace(String directory) {
		String name = Optional.ofNullable(Path.of(directory).getFileName()).map(Path::toString).orElse(directory);
		return workspaceService.createWorkspace(new CreateWorkspaceCommand(name, directory));
	}

	/**
	 * {@code (chatId, workspaceId, userId)} -> SessionId（已绑定复用，否则在目标 workspace
	 * 下创建会话并落盘绑定）。
	 * <p>
	 * 会话映射按工作区隔离：同一用户在同一会话的<b>不同工作区</b>下各自拥有独立上下文，切换工作区后首次 prompt 自动创建新会话。
	 * </p>
	 */
	private SessionId resolveSessionId(String chatId, String userId, WorkspaceId workspaceId) {
		Optional<String> bound = bindingStore.sessionIdFor(chatId, workspaceId.value().toString(), userId);
		if (bound.isPresent()) {
			return SessionId.of(bound.get());
		}
		SessionResult created = sessionService
			.createSession(new CreateSessionCommand(workspaceId, null, null, null, null, null, null));
		bindingStore.bindSession(chatId, workspaceId.value().toString(), userId, created.id().value());
		return created.id();
	}

}
