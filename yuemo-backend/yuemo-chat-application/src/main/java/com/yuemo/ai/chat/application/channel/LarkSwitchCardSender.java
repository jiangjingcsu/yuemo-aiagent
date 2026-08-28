package com.yuemo.ai.chat.application.channel;

import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.application.result.SessionResult;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.application.service.WorkspaceApplicationService;
import com.yuemo.ai.chat.domain.model.channel.lark.ChatWorkspaceBindings;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkBindOption;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkSessionOption;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkSwitchCardData;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.channel.LarkBindingStore;
import com.yuemo.ai.chat.domain.port.channel.LarkTransport;

import lombok.extern.slf4j.Slf4j;

/**
 * 飞书「切换工作区/会话」卡片渲染器（应用层用例：组装一卡双下拉联动切换卡片数据）。
 * <p>
 * 被两条交互路径共用：{@code /yuemo} 通用命令（{@link LarkInboundHandler}）发送切换卡片；工作区下拉回调
 * （{@link LarkCardActionHandler}）重新绑定激活工作区后，返回最新组装数据供 transport 放进<b>回调响应</b>更新卡片
 * （会话下拉选项随之联动刷新，不新增卡片、不调用更新接口——飞书交互回调期间禁止卡片更新接口，错误码 200810）。 抽成独立组件避免两条路径重复组装逻辑。
 * </p>
 * <p>
 * 卡片内容为两级联动下拉：上区块为<b>全部已存在工作区</b>下拉（选中即把当前会话重新绑定/切换到该工作区，含当前激活——下拉需展示当前值供识别）；
 * 下区块为当前激活工作区下的会话下拉（选中即切换会话）。每次交互后应用层重新组装数据，随回调响应返回（工作区替换后下区块会话列表随之刷新）。
 * </p>
 * <p>
 * 工作区下拉数据源为 {@link WorkspaceApplicationService#listWorkspaces}（读 workspaces.json
 * 配置，不扫目录）， 而非「已绑定工作区」——这样用户可在卡片上直接选择任意工作区完成重新绑定，无需先手动绑定。
 * </p>
 */
@Slf4j
public final class LarkSwitchCardSender {

	private final LarkTransport transport;

	private final LarkBindingStore bindingStore;

	private final WorkspaceApplicationService workspaceService;

	private final SessionApplicationService sessionService;

	public LarkSwitchCardSender(LarkTransport transport, LarkBindingStore bindingStore,
			WorkspaceApplicationService workspaceService, SessionApplicationService sessionService) {
		this.transport = transport;
		this.bindingStore = bindingStore;
		this.workspaceService = workspaceService;
		this.sessionService = sessionService;
	}

	/**
	 * 组装并发送「切换工作区/会话」卡片：上区全部工作区下拉 + 下区当前工作区会话下拉。
	 * @param chatId 目标会话
	 * @param userId 操作者（用于定位其当前激活会话，卡片下区高亮/展示）
	 */
	public void sendSwitchCard(String chatId, String userId) {
		LarkSwitchCardData data = buildCardData(chatId, userId);
		transport.sendSwitchCard(chatId, data);
	}

	/**
	 * 组装某会话的「切换工作区/会话」卡片最新数据（下拉联动：工作区替换后会话下拉刷新）。
	 * <p>
	 * 由 {@link LarkCardActionHandler} 在工作区/会话下拉回调后调用，返回值随 {@code card.action.trigger}
	 * 回调响应返回，由飞书在响应时更新当前卡片。
	 * </p>
	 * @param chatId 目标会话
	 * @param userId 操作者
	 * @return 最新切换卡片数据
	 */
	public Optional<LarkSwitchCardData> buildLatestSwitchCard(String chatId, String userId) {
		try {
			return Optional.of(buildCardData(chatId, userId));
		}
		catch (RuntimeException e) {
			log.warn("[LarkChannel] 组装切换卡数据失败 | chatId={} | err={}", chatId, e.getMessage());
			return Optional.empty();
		}
	}

	/** 组装切换卡片数据（全部工作区下拉 + 当前激活工作区会话下拉）。 */
	private LarkSwitchCardData buildCardData(String chatId, String userId) {
		ChatWorkspaceBindings binding = bindingStore.workspaceBindingsForChat(chatId).orElseThrow();
		// 上区块：全部已存在工作区下拉选项（含当前激活工作区——下拉需展示当前值供用户识别，选中即重新绑定/切换）
		List<LarkBindOption> workspaceOptions = workspaceService.listWorkspaces()
			.stream()
			.map(w -> new LarkBindOption(w.id().value().toString(), w.name()))
			.toList();
		// 下区块：当前激活工作区下的会话下拉选项
		WorkspaceId activeWorkspaceId = WorkspaceId.of(binding.activeWorkspaceId());
		List<LarkSessionOption> sessionOptions = sessionService.listSessions(activeWorkspaceId, false)
			.stream()
			.map(s -> new LarkSessionOption(s.id().value(), sessionTitle(s)))
			.toList();
		// 当前激活会话：当前用户在此工作区下绑定的会话
		Optional<String> activeSessionId = bindingStore.sessionIdFor(chatId, binding.activeWorkspaceId(), userId);
		String activeSessionName = activeSessionId
			.flatMap(id -> sessionOptions.stream().filter(o -> o.sessionId().equals(id)).findFirst())
			.map(LarkSessionOption::name)
			.orElse(null);
		// 打印组装数据，用于真机验证：切换工作区后会话下拉是否跟随为新的工作区会话
		log.info("[LarkChannel] 组装切换卡数据 | chatId={} | activeWorkspaceId={} | workspaceOptions={} | sessionOptions={}",
				chatId, binding.activeWorkspaceId(),
				workspaceOptions.stream().map(LarkBindOption::workspaceId).toList(),
				sessionOptions.stream().map(LarkSessionOption::sessionId).toList());
		return new LarkSwitchCardData(binding.activeWorkspaceId(),
				binding.nameOf(binding.activeWorkspaceId()).orElse(binding.activeWorkspaceId()), workspaceOptions,
				activeSessionId.orElse(null), activeSessionName, sessionOptions);
	}

	/** 会话展示名：标题为空时退化为「会话 + ID 末 8 位」。 */
	private static String sessionTitle(SessionResult s) {
		String title = s.title();
		if (title != null && !title.isBlank()) {
			return title;
		}
		String id = s.id().value();
		return "会话 " + id.substring(Math.max(0, id.length() - 8));
	}

}
