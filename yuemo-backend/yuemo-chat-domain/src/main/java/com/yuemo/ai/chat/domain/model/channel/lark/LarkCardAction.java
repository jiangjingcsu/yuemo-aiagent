package com.yuemo.ai.chat.domain.model.channel.lark;

/**
 * 飞书卡片按钮回调动作（领域值对象，Inbound 方向：卡片回调 -> Agent）。
 * <p>
 * 用户在交互卡片上点击按钮后，transport 收到 {@code card.action.trigger} 回调并转成本对象， 交由应用层按
 * {@link #actionType()} 分发处理。定位口径与 {@link LarkInboundMessage} 一致：chatId 决定目标会话， userId
 * 记录操作者。
 * </p>
 * <p>
 * 支持的卡片动作（见 {@code TYPE_*} 常量）：
 * </p>
 * <ul>
 * <li>{@code bind_workspace}：绑定引导卡片上点选工作区，完成「会话 -> 项目」绑定（携带 {@link #workspaceId()}）。</li>
 * <li>{@code switch_workspace}：切换卡片上点选工作区，切换会话激活工作区（携带 {@link #workspaceId()}）。</li>
 * <li>{@code switch_session}：切换卡片上点选会话，切换当前用户在当前工作区下绑定的会话（携带 {@link #sessionId()}）。</li>
 * <li>{@code permission}：权限确认按钮（允许/拒绝），唤醒阻塞的权限询问（携带 {@link #askId()} / {@link #callId()}
 * / {@link #decision()}，decision 为 {@code allow} / {@code deny}）。</li>
 * <li>{@code file_view}：正文「查看文件」按钮，按短引用 {@link #fileRef()} 读取本地文件并新发卡片展示（携带
 * {@link #fileRef()}）。</li>
 * </ul>
 *
 * @param chatId 卡片所在飞书会话 ID
 * @param userId 点击按钮的飞书用户 open_id
 * @param actionType 卡片动作类型（{@code TYPE_*} 常量之一）
 * @param workspaceId 按钮 value 携带的工作区 ID（bind/switch_workspace 用，可为 null）
 * @param sessionId 按钮 value 携带的会话 ID（switch_session/permission 用，可为 null）
 * @param askId 权限询问 ID（permission 用，可为 null）
 * @param toolName 工具名称（permission 用，可为 null）
 * @param callId 工具调用 ID（permission 用，可为 null）
 * @param decision 权限决策（permission 用，{@code allow}/{@code deny}，可为 null）
 * @param fileRef 本地文件短引用 ID（file_view 用，后端登记 fileRef→绝对路径，可为 null）
 * @param cardId 按钮所在卡片实体 ID（file_view 用，图片内嵌定位按钮所在卡片，可为 null）
 */
public record LarkCardAction(String chatId, String userId, String actionType, String workspaceId, String sessionId,
		String askId, String toolName, String callId, String decision, String fileRef, String cardId) {

	/** 绑定引导卡片动作：点选工作区完成会话绑定。 */
	public static final String TYPE_BIND_WORKSPACE = "bind_workspace";

	/** 切换卡片动作：点选工作区切换激活工作区。 */
	public static final String TYPE_SWITCH_WORKSPACE = "switch_workspace";

	/** 切换卡片动作：点选会话切换当前会话。 */
	public static final String TYPE_SWITCH_SESSION = "switch_session";

	/** 权限确认按钮动作：携带 askId + decision（allow/deny），用于权限按钮回调。 */
	public static final String TYPE_PERMISSION = "permission";

	/** 正文「查看文件」按钮动作：携带 fileRef，用于读取本地文件并新发卡片展示。 */
	public static final String TYPE_FILE_VIEW = "file_view";

	/** 切换卡片下拉动作：选中工作区切换激活工作区（联动的第一级，携带 workspaceId）。 */
	public static final String TYPE_SELECT_WORKSPACE = "select_workspace";

	/** 切换卡片下拉动作：选中会话切换当前会话（联动的第二级，携带 sessionId）。 */
	public static final String TYPE_SELECT_SESSION = "select_session";

	public LarkCardAction {
		if (chatId == null || chatId.isBlank()) {
			throw new IllegalArgumentException("飞书 chatId 不能为空");
		}
		if (userId == null || userId.isBlank()) {
			throw new IllegalArgumentException("飞书 userId 不能为空");
		}
		if (actionType == null || actionType.isBlank()) {
			throw new IllegalArgumentException("actionType 不能为空");
		}
	}

	/** 构造绑定引导卡片回调（bind_workspace）。 */
	public static LarkCardAction bindWorkspace(String chatId, String userId, String workspaceId) {
		return new LarkCardAction(chatId, userId, TYPE_BIND_WORKSPACE, workspaceId, null, null, null, null, null, null,
				null);
	}

	/** 构造切换工作区卡片回调（switch_workspace）。 */
	public static LarkCardAction switchWorkspace(String chatId, String userId, String workspaceId) {
		return new LarkCardAction(chatId, userId, TYPE_SWITCH_WORKSPACE, workspaceId, null, null, null, null, null,
				null, null);
	}

	/** 构造切换会话卡片回调（switch_session）。 */
	public static LarkCardAction switchSession(String chatId, String userId, String sessionId) {
		return new LarkCardAction(chatId, userId, TYPE_SWITCH_SESSION, null, sessionId, null, null, null, null, null,
				null);
	}

	/** 构造切换卡片工作区下拉回调（select_workspace）：选中工作区切换激活工作区。 */
	public static LarkCardAction selectWorkspace(String chatId, String userId, String workspaceId) {
		return new LarkCardAction(chatId, userId, TYPE_SELECT_WORKSPACE, workspaceId, null, null, null, null, null,
				null, null);
	}

	/** 构造切换卡片会话下拉回调（select_session）：选中会话切换当前会话。 */
	public static LarkCardAction selectSession(String chatId, String userId, String sessionId) {
		return new LarkCardAction(chatId, userId, TYPE_SELECT_SESSION, null, sessionId, null, null, null, null, null,
				null);
	}

	/** 构造权限确认按钮回调（permission）：携带 askId + sessionId + callId + decision。 */
	public static LarkCardAction permission(String chatId, String userId, String askId, String sessionId, String callId,
			String decision) {
		return new LarkCardAction(chatId, userId, TYPE_PERMISSION, null, sessionId, askId, null, callId, decision, null,
				null);
	}

	/** 构造正文「查看文件」按钮回调（file_view）：携带 fileRef 短引用 + 按钮所在卡片 cardId（图片内嵌定位用）。 */
	public static LarkCardAction fileView(String chatId, String userId, String cardId, String fileRef) {
		return new LarkCardAction(chatId, userId, TYPE_FILE_VIEW, null, null, null, null, null, null, fileRef, cardId);
	}

}
