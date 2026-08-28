package com.yuemo.ai.chat.application.channel;

import java.nio.file.Path;
import java.util.Optional;

import com.yuemo.ai.chat.application.result.WorkspaceResult;
import com.yuemo.ai.chat.application.service.PermissionApplicationService;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.application.service.WorkspaceApplicationService;
import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.model.channel.lark.ChatWorkspaceBindings;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkCardAction;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkSwitchCardData;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkWhitelistPolicy;
import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.channel.LarkBindingStore;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.domain.port.channel.LarkTransport;

import lombok.extern.slf4j.Slf4j;

/**
 * 飞书卡片交互回调处理器（应用层用例：白名单校验后按 {@link LarkCardAction#actionType()} 分发）。
 * <p>
 * 由 {@link LarkChannelService#start} 注册为 transport
 * 的卡片回调（{@link LarkTransport#setOnCardAction}）。
 * 支持的卡片动作：绑定工作区（{@link #handleBindCardAction}）、切换工作区（{@link #handleSwitchWorkspaceAction}）、
 * 切换会话（{@link #handleSwitchSessionAction}）、权限确认（{@link #handlePermissionCardAction}）、
 * 查看文件（{@link #handleFileViewCardAction}）。
 * </p>
 * <p>
 * 权限按钮 / 查看文件回调依赖镜像侧状态（{@link LarkTurnMirror}），本类通过其只读协作方法访问，不直接触碰聚合器内部状态；
 * 切换工作区回调切换激活指针后需重发切换卡片，走共用渲染器 {@link LarkSwitchCardSender}。
 * </p>
 * <p>
 * <b>安全边界</b>：所有回调先过白名单；权限按钮还做归属校验（AskId 可顺序猜测，回调所属会话必须正在镜像该 session）， 阻止群成员枚举 askId
 * 越权处理其它会话的权限询问。
 * </p>
 */
@Slf4j
public final class LarkCardActionHandler {

	private final LarkTransport transport;

	private final LarkBindingStore bindingStore;

	private final LarkConfigStore configStore;

	private final WorkspaceApplicationService workspaceService;

	private final SessionApplicationService sessionService;

	/** 权限询问应用服务（权限按钮回调唤醒阻塞线程）。 */
	private final PermissionApplicationService permissionService;

	/** 白名单规则（domain 领域策略，无状态，应用层直接持有）。 */
	private final LarkWhitelistPolicy whitelistPolicy = new LarkWhitelistPolicy();

	/** 切换工作区/会话卡片渲染器（切换工作区回调重发刷新后的卡片）。 */
	private final LarkSwitchCardSender switchCardSender;

	/** 全局镜像（持有回复聚合状态与 fileRef 登记，供权限/查看文件回调协作）。 */
	private final LarkTurnMirror mirror;

	public LarkCardActionHandler(LarkTransport transport, LarkBindingStore bindingStore, LarkConfigStore configStore,
			WorkspaceApplicationService workspaceService, SessionApplicationService sessionService,
			PermissionApplicationService permissionService, LarkSwitchCardSender switchCardSender,
			LarkTurnMirror mirror) {
		this.transport = transport;
		this.bindingStore = bindingStore;
		this.configStore = configStore;
		this.workspaceService = workspaceService;
		this.sessionService = sessionService;
		this.permissionService = permissionService;
		this.switchCardSender = switchCardSender;
		this.mirror = mirror;
	}

	/**
	 * 处理卡片按钮回调：白名单校验后按 {@link LarkCardAction#actionType()} 分发。
	 * <ul>
	 * <li>{@code bind_workspace}：绑定引导卡片点选 -> 完成会话绑定（{@link #handleBindCardAction}）。</li>
	 * <li>{@code switch_workspace}：切换卡片点选工作区 ->
	 * 切换激活工作区（{@link #handleSwitchWorkspaceAction}）。</li>
	 * <li>{@code switch_session}：切换卡片点选会话 ->
	 * 切换当前会话（{@link #handleSwitchSessionAction}）。</li>
	 * <li>{@code select_workspace} /
	 * {@code select_session}：切换卡片下拉联动，返回最新切换卡数据供回调响应更新。</li>
	 * </ul>
	 * @param action 卡片回调（chatId / userId / actionType / 目标 ID）
	 * @return 新切换卡数据（下拉联动场景），其它场景 {@link Optional#empty()}
	 */
	public Optional<LarkSwitchCardData> onCardAction(LarkCardAction action) {
		LarkConfig config = configStore.current();
		if (!whitelistPolicy.isAllowed(config, action)) {
			log.info("[LarkChannel] 忽略未授权卡片回调 | chatId={} | userId={}", action.chatId(), action.userId());
			return Optional.empty();
		}
		return switch (action.actionType()) {
			case LarkCardAction.TYPE_SELECT_WORKSPACE -> handleSelectWorkspaceAction(action);
			case LarkCardAction.TYPE_SELECT_SESSION -> handleSelectSessionAction(action);
			default -> {
				handleOtherAction(action);
				yield Optional.empty();
			}
		};
	}

	/** 非下拉联动动作统一处理（无卡片更新需求，返回空）。 */
	private void handleOtherAction(LarkCardAction action) {
		switch (action.actionType()) {
			case LarkCardAction.TYPE_BIND_WORKSPACE -> handleBindCardAction(action);
			case LarkCardAction.TYPE_SWITCH_WORKSPACE -> handleSwitchWorkspaceAction(action);
			case LarkCardAction.TYPE_SWITCH_SESSION -> handleSwitchSessionAction(action);
			case LarkCardAction.TYPE_PERMISSION -> handlePermissionCardAction(action);
			case LarkCardAction.TYPE_FILE_VIEW -> handleFileViewCardAction(action);
			default ->
				log.warn("[LarkChannel] 未知卡片动作 | chatId={} | actionType={}", action.chatId(), action.actionType());
		}
	}

	/**
	 * 「查看文件」按钮回调：按 fileRef 短引用解析本地文件绝对路径（镜像侧登记），图片优先内嵌到按钮所在卡片
	 * （{@code appendCardImage}，正文一体、点击放大），非图片/内嵌失败降级为新发消息展示（markdown 代码块 / 提示）。 fileRef
	 * 未登记或文件不存在时提示。
	 */
	private void handleFileViewCardAction(LarkCardAction action) {
		String fileRef = action.fileRef();
		if (fileRef == null || fileRef.isBlank()) {
			log.warn("[LarkChannel] 查看文件回调缺 fileRef，忽略 | chatId={}", action.chatId());
			return;
		}
		Optional<String> path = mirror.resolveFilePath(fileRef);
		if (path.isEmpty()) {
			transport.sendError(action.chatId(), "该文件入口已失效，请重新对话获取。");
			return;
		}
		String absPath = path.get();
		String fileName = Path.of(absPath).getFileName() != null ? Path.of(absPath).getFileName().toString() : absPath;
		// 图片优先内嵌到按钮所在卡片（需回调携带 cardId）；非图片或无 cardId 时降级为新发消息展示
		String cardId = action.cardId();
		if (cardId != null && !cardId.isBlank()) {
			String imgElementId = transport.appendCardImage(cardId, absPath, fileName);
			if (imgElementId != null) {
				return;
			}
		}
		transport.sendFileViewContent(action.chatId(), absPath, fileName);
	}

	/**
	 * 权限按钮回调：按 decision（allow/deny）唤醒阻塞的权限询问线程，并把按钮组件级更新为已处理状态。
	 * <p>
	 * 按钮 value 可能缺 askId/sessionId（端口签名未携带），此时仅记录日志并忽略，不改变既有行为。 归属校验：AskId
	 * 可顺序猜测，回调所属会话必须正在镜像该 session（{@link LarkTurnMirror#isMirroring}）才放行， 阻止群成员枚举 askId
	 * 越权处理其它会话的权限询问。
	 * </p>
	 */
	private void handlePermissionCardAction(LarkCardAction action) {
		if (action.askId() == null || action.callId() == null || action.sessionId() == null
				|| action.decision() == null) {
			log.warn("[LarkChannel] 权限按钮回调缺字段，忽略 | chatId={}", action.chatId());
			return;
		}
		AskId askId = AskId.of(action.askId());
		PermissionEffect effect = "allow".equals(action.decision()) ? PermissionEffect.ALLOW : PermissionEffect.DENY;
		SessionId sessionId = SessionId.of(action.sessionId());
		if (!mirror.isMirroring(sessionId, action.chatId())) {
			log.warn("[LarkChannel] 权限按钮回调所属会话未在镜像该会话，拒绝 | chatId={} | sessionId={}", action.chatId(),
					action.sessionId());
			return;
		}
		boolean resolved = permissionService.resolvePermission(askId, effect, false);
		// 组件级更新按钮；若不可用（UnsupportedOperationException）则聚合器内部降级为过程区文本
		mirror.updatePermissionButton(sessionId, action.chatId(), action.callId(), resolved ? effect : null);
	}

	/**
	 * 绑定引导卡片回调：把当前会话绑定到用户点选的 workspace 项目目录。
	 * <p>
	 * 这是信任边界，与 {@link LarkInboundHandler#bindDirectory} 同口径：目录以本机已存在的 workspace
	 * 为准（不允许消息文本夹带 路径覆盖）。绑定成功后发送确认提示；workspace 已被删除（列表查不到）时提示无效。
	 * </p>
	 * @param action 卡片回调（chatId / userId / 所选 workspaceId）
	 */
	private void handleBindCardAction(LarkCardAction action) {
		Optional<WorkspaceResult> selected = workspaceService.listWorkspaces()
			.stream()
			.filter(w -> w.id().value().toString().equals(action.workspaceId()))
			.findFirst();
		if (selected.isEmpty()) {
			transport.sendError(action.chatId(), "所选项目已不存在，请重新选择。");
			log.info("[LarkChannel] 卡片回调选中无效 workspace | chatId={} | workspaceId={}", action.chatId(),
					action.workspaceId());
			return;
		}
		WorkspaceResult workspace = selected.get();
		bindingStore.bindWorkspace(action.chatId(), workspace.id().value().toString(), workspace.cwd(),
				workspace.name());
		transport.sendError(action.chatId(), "已绑定当前会话到项目：" + workspace.name() + "，现在可以开始对话了。");
		log.info("[LarkChannel] 会话已通过卡片回调绑定项目 | chatId={} | workspaceId={} | directory={}", action.chatId(),
				workspace.id().value(), workspace.cwd());
	}

	/**
	 * 切换工作区卡片回调：移动会话激活指针到目标工作区，并重新推送切换卡片（下区会话列表随之刷新）。
	 * <p>
	 * 目标工作区必须已绑定到当前会话（否则拒绝），切换仅移动 active 指针、保留其它绑定。
	 * </p>
	 */
	private void handleSwitchWorkspaceAction(LarkCardAction action) {
		Optional<ChatWorkspaceBindings> bindings = bindingStore.workspaceBindingsForChat(action.chatId());
		if (bindings.isEmpty() || !bindings.get().workspaces().containsKey(action.workspaceId())) {
			transport.sendError(action.chatId(), "目标项目未绑定，无法切换，请先绑定。");
			log.info("[LarkChannel] 切换卡片选中未绑定 workspace | chatId={} | workspaceId={}", action.chatId(),
					action.workspaceId());
			return;
		}
		bindingStore.switchActiveWorkspace(action.chatId(), action.workspaceId());
		switchCardSender.sendSwitchCard(action.chatId(), action.userId());
		String name = bindings.get().nameOf(action.workspaceId()).orElse(action.workspaceId());
		transport.sendError(action.chatId(), "已切换到项目：" + name + "，后续消息将使用该项目上下文。");
		log.info("[LarkChannel] 会话已切换激活工作区 | chatId={} | workspaceId={}", action.chatId(), action.workspaceId());
	}

	/**
	 * 切换会话卡片回调：把当前用户在当前激活工作区下绑定的会话改为目标会话。
	 * <p>
	 * 目标会话必须属于当前激活工作区（从 session 列表校验），切换后该用户后续 prompt 走新会话上下文。
	 * </p>
	 */
	private void handleSwitchSessionAction(LarkCardAction action) {
		Optional<ChatWorkspaceBindings> bindings = bindingStore.workspaceBindingsForChat(action.chatId());
		if (bindings.isEmpty()) {
			transport.sendError(action.chatId(), "当前会话未绑定项目，无法切换会话。");
			return;
		}
		String workspaceId = bindings.get().activeWorkspaceId();
		boolean valid = sessionService.listSessions(WorkspaceId.of(workspaceId), false)
			.stream()
			.anyMatch(s -> s.id().value().equals(action.sessionId()));
		if (!valid) {
			transport.sendError(action.chatId(), "所选会话已不存在，请重新选择。");
			log.info("[LarkChannel] 切换会话选中无效 session | chatId={} | sessionId={}", action.chatId(), action.sessionId());
			return;
		}
		bindingStore.bindSession(action.chatId(), workspaceId, action.userId(), action.sessionId());
		transport.sendError(action.chatId(), "已切换会话，后续消息将使用该会话上下文。");
		log.info("[LarkChannel] 会话内用户已切换会话 | chatId={} | workspaceId={} | userId={} | sessionId={}", action.chatId(),
				workspaceId, action.userId(), action.sessionId());
	}

	/**
	 * 工作区下拉回调：把当前会话<b>重新绑定/切换</b>到所选工作区，并返回最新切换卡数据供<b>回调响应</b>更新卡片（下区会话下拉选项联动刷新，不新增卡片）。
	 * <p>
	 * 下拉选项为<b>全部已存在工作区</b>（来自 {@link WorkspaceApplicationService#listWorkspaces}，非仅已绑定），
	 * 因此选中任意工作区即为替换绑定：{@link LarkBindingStore#bindWorkspace} 覆盖式绑定并设为激活。
	 * 工作区已被删除（列表查不到）时拒绝。与 {@link #handleSwitchWorkspaceAction}（按钮路径，仅限已绑定）不同，
	 * 下拉路径支持重新绑定到未绑定工作区；联动更新走回调响应（transport 随 {@code card.action.trigger} 响应返回新卡），
	 * 避免在交互回调期间调用卡片更新接口（飞书限制，错误码 200810）。
	 * </p>
	 */
	private Optional<LarkSwitchCardData> handleSelectWorkspaceAction(LarkCardAction action) {
		Optional<WorkspaceResult> selected = workspaceService.listWorkspaces()
			.stream()
			.filter(w -> w.id().value().toString().equals(action.workspaceId()))
			.findFirst();
		if (selected.isEmpty()) {
			transport.sendError(action.chatId(), "所选项目已不存在，请重新选择。");
			log.info("[LarkChannel] 工作区下拉选中无效 workspace | chatId={} | workspaceId={}", action.chatId(),
					action.workspaceId());
			return Optional.empty();
		}
		WorkspaceResult workspace = selected.get();
		// 覆盖式绑定并设为激活（重新绑定到所选工作区）
		bindingStore.bindWorkspace(action.chatId(), workspace.id().value().toString(), workspace.cwd(),
				workspace.name());
		transport.sendError(action.chatId(), "已切换到项目：" + workspace.name() + "，后续消息将使用该项目上下文。");
		log.info("[LarkChannel] 工作区下拉已重新绑定工作区 | chatId={} | workspaceId={}", action.chatId(), action.workspaceId());
		// 返回最新切换卡数据（会话下拉刷新为新工作区会话），随回调响应更新当前卡片
		return switchCardSender.buildLatestSwitchCard(action.chatId(), action.userId());
	}

	/**
	 * 会话下拉回调：把当前用户在当前激活工作区下绑定的会话改为目标会话（与按钮路径同语义，复用
	 * {@link #handleSwitchSessionAction}），并返回最新切换卡数据供回调响应更新。
	 */
	private Optional<LarkSwitchCardData> handleSelectSessionAction(LarkCardAction action) {
		handleSwitchSessionAction(action);
		return switchCardSender.buildLatestSwitchCard(action.chatId(), action.userId());
	}

}
