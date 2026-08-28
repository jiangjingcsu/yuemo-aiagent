package com.yuemo.ai.chat.infrastructure.channel.lark;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.lark.oapi.core.enums.BaseUrlEnum;
import com.lark.oapi.event.EventDispatcher;
import com.lark.oapi.event.cardcallback.P2CardActionTriggerHandler;
import com.lark.oapi.event.cardcallback.model.CallBackAction;
import com.lark.oapi.event.cardcallback.model.CallBackCard;
import com.lark.oapi.event.cardcallback.model.CallBackContext;
import com.lark.oapi.event.cardcallback.model.CallBackOperator;
import com.lark.oapi.event.cardcallback.model.P2CardActionTrigger;
import com.lark.oapi.event.cardcallback.model.P2CardActionTriggerData;
import com.lark.oapi.event.cardcallback.model.P2CardActionTriggerResponse;
import com.lark.oapi.service.cardkit.v1.model.ContentCardElementReq;
import com.lark.oapi.service.cardkit.v1.model.ContentCardElementReqBody;
import com.lark.oapi.service.cardkit.v1.model.CreateCardElementReq;
import com.lark.oapi.service.cardkit.v1.model.CreateCardElementReqBody;
import com.lark.oapi.service.cardkit.v1.model.CreateCardReq;
import com.lark.oapi.service.cardkit.v1.model.CreateCardReqBody;
import com.lark.oapi.service.cardkit.v1.model.CreateCardResp;
import com.lark.oapi.service.cardkit.v1.model.UpdateCardElementReq;
import com.lark.oapi.service.cardkit.v1.model.UpdateCardElementReqBody;
import com.lark.oapi.service.im.ImService;
import com.lark.oapi.service.im.v1.model.CreateImageReq;
import com.lark.oapi.service.im.v1.model.CreateImageReqBody;
import com.lark.oapi.service.im.v1.model.CreateImageResp;
import com.lark.oapi.service.im.v1.model.CreateImageRespBody;
import com.lark.oapi.service.im.v1.model.CreateMessageReq;
import com.lark.oapi.service.im.v1.model.CreateMessageReqBody;
import com.lark.oapi.service.im.v1.model.CreateMessageResp;
import com.lark.oapi.service.im.v1.model.EventMessage;
import com.lark.oapi.service.im.v1.model.EventSender;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1Data;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkBindOption;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkCardAction;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkSwitchCardData;
import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.domain.port.channel.LarkInboundMessage;
import com.yuemo.ai.chat.domain.port.channel.LarkTransport;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * 飞书传输适配器真实实现（基于官方 {@code oapi-sdk}）。
 * <p>
 * 实现 domain 端口 {@link LarkTransport}：入站走官方 WebSocket 长连接（事件订阅 {@code im.message.receive_v1}），
 * 出站走 CardKit 卡片实体流式回复（先 createCard 建卡 -> im message 关联发卡返回 cardId -> 按 sequence 走
 * 元素级「流式更新文本」接口增量渲染正文，形成"打字机"效果）。REST 与长连接的凭据均取运行期 {@link LarkConfigStore}
 * （settings.json 的
 * {@code lark} 段），支持前端运行时改配置后重建连接。
 * </p>
 * <p>
 * <b>出站返回的 messageId 语义</b>：本实现返回的是 CardKit 的 {@code card_id}（供 {@link #patchText} 做卡片
 * update），而非 IM 消息 ID；对 {@code LarkChannelService} 来说这只是一个不透明的令牌，符合端口"sendText 返回值供
 * patchText 复用"的约定。
 * </p>
 * <p>
 * <b>物理状态不设防</b>：凭据缺失、连接超时、REST 失败均只记录日志并跳过，不向应用层抛异常阻塞启动（对齐端口注释）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["start(onMessage)"] --> B["读 LarkConfig + 建 REST Client / ws Client"]
 *     B --> C["订阅 im.message.receive_v1"]
 *     A --> D["sendText(chatId,text)": cardkit create + im create"]
 *     D --> E["返回 card_id"]
 *     E --> F["patchText(card_id,text)": cardkit 元素 content(sequence++)"]
 * ```
 * @formatter:on
 */
@Slf4j
public class FeishuTransport implements LarkTransport {

	/** CardKit 卡片消息类型（创建卡片实体与更新时均用 {@code card_json}） */
	private static final String CARD_TYPE = "card_json";

	/** 发送 IM 消息时，第三方卡片（CardKit 实体）的 msg_type */
	private static final String MSG_TYPE_CARD = "interactive";

	/** 纯文本消息的 msg_type（sendError 用） */
	private static final String MSG_TYPE_TEXT = "text";

	/** 图片消息的 msg_type（查看文件-图片用，content 为 {"image_key":...}） */
	private static final String MSG_TYPE_IMAGE = "image";

	/** 长连接客户端 ready 等待上限（毫秒），超时不阻塞，仅告警 */
	private static final long WS_READY_TIMEOUT_MILLIS = 3000L;

	/** 卡片正文 markdown 元素的固定 element_id（JSON 2.0 要求字母开头且 ≤20 字符，供流式更新/组件定位） */
	private static final String MD_ELEMENT_ID = "yuemo_md_root";

	/** 卡片过程区 markdown 元素的固定 element_id（折叠面板内，工具调用/权限询问等状态行） */
	private static final String PROCESS_MD_ELEMENT_ID = "yuemo_md_proc";

	/** 折叠面板标题（过程区头部文案）。 */
	private static final String PROCESS_PANEL_TITLE = "**🛠 执行过程**";

	/**
	 * 折叠面板标题右侧的折叠箭头图标 token（飞书 standard_icon 图标库；收起朝下↓，展开时按 header.icon_expanded_angle
	 * 旋转朝上↑）
	 */
	private static final String PROCESS_PANEL_ICON_TOKEN = "down-small-ccm_outlined";

	/**
	 * 卡片「用户输入」markdown 元素的固定 element_id（建卡时随 {@link #sendText} 首发，由聚合器经
	 * {@link #patchUserInput} 补发用户消息）
	 */
	private static final String USER_INPUT_ELEMENT_ID = "yuemo_user";

	/** 群聊里 @ 机器人等 mention 占位符（形如 {@code @_user_xxx}），入站时剥离去噪 */
	private static final Pattern MENTION_PATTERN = Pattern.compile("^@_user_[\\w.-]+\\s+?");

	private final LarkConfigStore configStore;

	private final ObjectMapper objectMapper;

	/** REST 客户端（com.lark.oapi.Client），start 时按当前凭据构建 */
	private volatile com.lark.oapi.Client client;

	/**
	 * WebSocket 长连接客户端。 ponytail：SDK 里 {@code com.lark.oapi.ws.Client} 与
	 * {@code com.lark.oapi.Client} 同名， Java 无法用 import 别名区分，故此处以全限定名书写最冷门的 ws 侧（仅
	 * start/stop 用到），REST 侧用 import 简化。
	 */
	private volatile com.lark.oapi.ws.Client wsClient;

	/** CardKit 元素 content 流式更新的单调递增 sequence（防并发乱序/重复） */
	private final AtomicLong sequence = new AtomicLong();

	/** 是否已启动（凭据/连接就绪） */
	private volatile boolean started;

	/**
	 * 卡片交互回调（引导卡片按钮/下拉点击等），由应用层在 start 前通过 {@link #setOnCardAction} 注册。
	 * 返回新切换卡片数据（下拉联动场景），transport 渲染后随回调响应返回，由飞书响应时更新当前卡片。
	 */
	private volatile Function<LarkCardAction, Optional<LarkSwitchCardData>> onCardAction;

	/** 卡片按钮 value 中工作区 ID 的键名（回调时原样带回） */
	private static final String VALUE_KEY_WORKSPACE_ID = "workspaceId";

	/** 卡片按钮 value 中动作类型的键名（区分 bind/switch_workspace/switch_session） */
	private static final String VALUE_KEY_ACTION_TYPE = "actionType";

	/** 卡片按钮 value 中会话 ID 的键名（switch_session/permission 回调时带回） */
	private static final String VALUE_KEY_SESSION_ID = "sessionId";

	/** 卡片按钮 value 中权限询问 ID 的键名（permission 回调时带回，供 resolve 权限询问） */
	private static final String VALUE_KEY_ASK_ID = "askId";

	/** 卡片按钮 value 中工具调用 ID 的键名（permission 回调时带回） */
	private static final String VALUE_KEY_CALL_ID = "callId";

	/** 卡片按钮 value 中权限决策的键名（permission 回调时带回，allow/deny） */
	private static final String VALUE_KEY_DECISION = "decision";

	/** 卡片按钮 value 中「查看文件」短引用 ID 的键名（file_view 回调时原样带回） */
	private static final String VALUE_KEY_FILE_REF = "fileRef";

	/** 卡片按钮 value 中卡片实体 ID 的键名（file_view 回调时带回，供图片内嵌定位按钮所在卡片） */
	private static final String VALUE_KEY_CARD_ID = "cardId";

	/** 权限按钮元素 id 前缀（卡片元素 id 需字母开头且 ≤20 字符，perm_ 前缀天然满足）。 */
	private static final String PERM_ELEMENT_PREFIX = "perm_";

	/** 权限按钮容器插入位置：过程区元素之后。 */
	private static final String PERM_INSERT_AFTER_ELEMENT_ID = "yuemo_md_proc";

	/** 权限按钮容器追加方式：在目标元素之后插入。 */
	private static final String PERM_TYPE_INSERT_AFTER = "insert_after";

	/**
	 * 启停互斥锁（start/stop 串行化，防并发启停竞态）。
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：运行在虚拟线程池上，{@code synchronized}
	 * 持锁阻塞时会 <b>pin</b> 虚拟线程到载体线程；{@link ReentrantLock} 不触发 pinning。
	 * </p>
	 */
	private final ReentrantLock lifecycleLock = new ReentrantLock();

	public FeishuTransport(LarkConfigStore configStore, ObjectMapper objectMapper) {
		this.configStore = configStore;
		this.objectMapper = objectMapper;
	}

	@Override
	public void start(Consumer<LarkInboundMessage> onMessage) {
		lifecycleLock.lock();
		try {
			if (started) {
				return;
			}
			LarkConfig config = configStore.current();
			if (!config.enabled()) {
				log.info("[Feishu] 飞书通道未启用，跳过长连接");
				return;
			}
			if (config.appId().isBlank() || config.appSecret().isBlank()) {
				log.error("[Feishu] appId/appSecret 为空，无法建立长连接");
				return;
			}
			this.client = com.lark.oapi.Client.newBuilder(config.appId(), config.appSecret())
				.openBaseUrl(BaseUrlEnum.FeiShu)
				.build();
			EventDispatcher dispatcher = EventDispatcher.newBuilder("", "")
				.onP2MessageReceiveV1(new ImService.P2MessageReceiveV1Handler() {
					@Override
					public void handle(P2MessageReceiveV1 event) {
						onReceiveEvent(event, onMessage);
					}
				})
				.onP2CardActionTrigger(new P2CardActionTriggerHandler() {
					@Override
					public P2CardActionTriggerResponse handle(P2CardActionTrigger event) throws Exception {
						return onCardActionEvent(event);
					}
				})
				.build();
			this.wsClient = new com.lark.oapi.ws.Client.Builder(config.appId(), config.appSecret())
				.eventHandler(dispatcher)
				.domain(BaseUrlEnum.FeiShu.getUrl())
				.autoReconnect(true)
				.build();
			this.started = true;
			wsClient.start();
			try {
				wsClient.awaitReady(WS_READY_TIMEOUT_MILLIS);
				log.info("[Feishu] 长连接已建立 | connect=open | appId={}", mask(config.appId()));
			}
			catch (Exception e) {
				log.warn("[Feishu] 长连接建立超时/失败，将依赖 SDK 自动重连 | err={}", e.getMessage());
			}
		}
		finally {
			lifecycleLock.unlock();
		}
	}

	@Override
	public void setOnCardAction(Function<LarkCardAction, Optional<LarkSwitchCardData>> onCardAction) {
		this.onCardAction = onCardAction;
	}

	@Override
	public void stop() {
		lifecycleLock.lock();
		try {
			if (!started) {
				return;
			}
			if (wsClient != null) {
				wsClient.close();
				wsClient = null;
			}
			client = null;
			started = false;
			log.info("[Feishu] 长连接已关闭");
		}
		finally {
			lifecycleLock.unlock();
		}
	}

	@Override
	public String sendText(String chatId, String text) {
		com.lark.oapi.Client rest = client;
		if (rest == null) {
			log.warn("[Feishu] 传输未就绪，放弃发卡 | chatId={}", chatId);
			return null;
		}
		String cardId;
		try {
			CreateCardResp resp = rest.cardkit()
				.v1()
				.card()
				.create(CreateCardReq.newBuilder()
					.createCardReqBody(CreateCardReqBody.newBuilder().type(CARD_TYPE).data(cardJson(text)).build())
					.build());
			cardId = checkData(resp).getCardId();
		}
		catch (Exception e) {
			log.warn("[Feishu] 创建卡片实体失败 | chatId={} | err={}", chatId, e.getMessage());
			return null;
		}
		try {
			CreateMessageResp sent = rest.im()
				.v1()
				.message()
				.create(CreateMessageReq.newBuilder()
					.receiveIdType("chat_id")
					.createMessageReqBody(CreateMessageReqBody.newBuilder()
						.receiveId(chatId)
						.msgType(MSG_TYPE_CARD)
						.content(cardContentJson(cardId))
						.build())
					.build());
			if (!sent.success()) {
				log.warn("[Feishu] 卡片消息发送失败 | chatId={} | code={} | msg={}", chatId, sent.getCode(), sent.getMsg());
				return null;
			}
			return cardId;
		}
		catch (Exception e) {
			log.warn("[Feishu] 卡片消息发送异常 | chatId={} | err={}", chatId, e.getMessage());
			return null;
		}
	}

	/**
	 * 元素级「流式更新正文」：按固定元素 {@link #MD_ELEMENT_ID} 全量替换正文（content 需为旧文本前缀），平台自动
	 * 计算增量并以打字机效果渲染。相比整卡 {@code cardkit.card.update}，请求体只含 content + sequence，更轻。
	 */
	@Override
	public void patchText(String cardId, String text) {
		restCardElementContent(cardId, MD_ELEMENT_ID, text);
	}

	/**
	 * 元素级「流式更新过程区」：按固定元素 {@link #PROCESS_MD_ELEMENT_ID}（折叠面板内 markdown）全量替换过程状态文本。
	 * <p>
	 * 与 {@link #patchText} 走同一 {@code cardkit.cardElement.content} 接口、同一 sequence 递增，保证并发
	 * 下两区更新不乱序。
	 * </p>
	 */
	@Override
	public void patchProcess(String cardId, String processText) {
		restCardElementContent(cardId, PROCESS_MD_ELEMENT_ID, processText);
	}

	/**
	 * 覆盖式更新卡片「用户输入」独立元素（{@link #USER_INPUT_ELEMENT_ID}）。 建卡时随 {@link #sendText} 首发（留空
	 * content），由聚合器补发用户消息。
	 */
	@Override
	public void patchUserInput(String cardId, String userInput) {
		restCardElementContent(cardId, USER_INPUT_ELEMENT_ID, userInput);
	}

	/**
	 * 元素级「流式更新文本」统一入口：按 element_id 全量替换某元素的 content。
	 * <p>
	 * 供 {@link #patchText}/{@link #patchProcess}/{@link #patchUserInput} 复用，省去各方法重复的
	 * {@link ContentCardElementReq} 组装；传输未就绪或失败仅告警不抛异常。
	 * </p>
	 * @param cardId 卡片实体 id
	 * @param elementId 目标元素固定 element_id
	 * @param content 最新的完整元素内容
	 */
	private void restCardElementContent(String cardId, String elementId, String content) {
		com.lark.oapi.Client rest = client;
		if (rest == null) {
			log.warn("[Feishu] 传输未就绪，放弃更新元素 | cardId={} | elementId={}", cardId, elementId);
			return;
		}
		try {
			rest.cardkit()
				.v1()
				.cardElement()
				.content(ContentCardElementReq.newBuilder()
					.cardId(cardId)
					.elementId(elementId)
					.contentCardElementReqBody(
							ContentCardElementReqBody.newBuilder().content(content).sequence(innerSequence()).build())
					.build());
		}
		catch (Exception e) {
			log.warn("[Feishu] 更新元素失败 | cardId={} | elementId={} | err={}", cardId, elementId, e.getMessage());
		}
	}

	/**
	 * 权限按钮元素 id：perm_ + callId，非法字符替换为下划线、总长截断 ≤20（首字符天然字母）。
	 * <p>
	 * 卡片元素 id 约束：仅字母/数字/下划线、字母开头、≤20 字符。callId 来自 LLM 的 tool_call.id 格式不可控， 故净化后截断，保证合法。
	 * </p>
	 */
	private String permElementId(String callId) {
		String raw = callId == null ? "" : callId;
		StringBuilder sb = new StringBuilder(PERM_ELEMENT_PREFIX);
		int budget = 20 - PERM_ELEMENT_PREFIX.length();
		raw.chars()
			.map(c -> (Character.isLetterOrDigit(c) || c == '_') ? c : '_')
			.limit(budget)
			.forEach(cp -> sb.appendCodePoint(cp));
		return sb.toString();
	}

	/**
	 * 组件级新增权限确认按钮：在过程区下方（{@code insert_after} {@link #PERM_INSERT_AFTER_ELEMENT_ID}）插入一个
	 * {@code div} 容器（element_id = perm_+callId），内含「✅ 允许」「❌ 拒绝」两钮，value 携带
	 * actionType/askId/sessionId/callId/decision 供回调定位。走
	 * {@code cardkit.cardElement.create}。
	 * <p>
	 * 传输未就绪仅告警并返回计算出的 element_id（供聚合器登记定位）；组件级 create 失败抛
	 * {@link UnsupportedOperationException}，由应用层降级为过程区文本兜底（避免真机上静默吞掉后用户无可点按钮却无反馈）。
	 * </p>
	 */
	@Override
	public String appendPermissionButton(String cardId, String callId, String tool, String askId, String sessionId) {
		String elementId = permElementId(callId);
		com.lark.oapi.Client rest = client;
		if (rest == null) {
			log.warn("[Feishu] 传输未就绪，放弃追加权限按钮 | cardId={}", cardId);
			return elementId;
		}
		try {
			rest.cardkit()
				.v1()
				.cardElement()
				.create(CreateCardElementReq.newBuilder()
					.cardId(cardId)
					.createCardElementReqBody(CreateCardElementReqBody.newBuilder()
						.type(PERM_TYPE_INSERT_AFTER)
						.targetElementId(PERM_INSERT_AFTER_ELEMENT_ID)
						.elements(permissionButtonsJson(callId, askId, sessionId))
						.sequence(innerSequence())
						.build())
					.build());
		}
		catch (Exception e) {
			throw new UnsupportedOperationException("CardKit cardElement.create 失败: " + e.getMessage(), e);
		}
		return elementId;
	}

	/**
	 * 组件级更新权限按钮为已处理静态文本（把 {@code perm_+callId} 容器替换为「✅ 已允许/❌ 已拒绝」markdown 元素）。 走
	 * {@code cardkit.cardElement.update}（PUT cards/:card_id/elements/:element_id）。
	 * <p>
	 * 传输未就绪仅告警跳过；组件级 update 失败抛 {@link UnsupportedOperationException}，由聚合器降级为过程区文本 （「✅
	 * 已允许/❌ 已拒绝」追加进过程区）。
	 * </p>
	 */
	@Override
	public void updatePermissionButton(String cardId, String elementId, boolean allowed) {
		String text = allowed ? "✅ 已允许" : "❌ 已拒绝";
		com.lark.oapi.Client rest = client;
		if (rest == null) {
			log.warn("[Feishu] 传输未就绪，放弃更新权限按钮 | cardId={} | elementId={}", cardId, elementId);
			return;
		}
		try {
			rest.cardkit()
				.v1()
				.cardElement()
				.update(UpdateCardElementReq.newBuilder()
					.cardId(cardId)
					.elementId(elementId)
					.updateCardElementReqBody(UpdateCardElementReqBody.newBuilder()
						.element(permissionResultJson(elementId, text))
						.sequence(innerSequence())
						.build())
					.build());
		}
		catch (Exception e) {
			throw new UnsupportedOperationException("CardKit cardElement.update 失败: " + e.getMessage(), e);
		}
	}

	/** 「查看文件」按钮元素 id 前缀（卡片元素 id 需字母开头且 ≤20 字符，file_ 前缀天然满足）。 */
	private static final String FILE_ELEMENT_PREFIX = "file_";

	/** 从 fileRef 派生按钮元素 id（file_ + fileRef 净化截断 ≤20，同 {@link #permElementId} 口径）。 */
	private String fileElementId(String fileRef) {
		String raw = fileRef == null ? "" : fileRef;
		StringBuilder sb = new StringBuilder(FILE_ELEMENT_PREFIX);
		int budget = 20 - FILE_ELEMENT_PREFIX.length();
		raw.chars()
			.map(c -> (Character.isLetterOrDigit(c) || c == '_') ? c : '_')
			.limit(budget)
			.forEach(cp -> sb.appendCodePoint(cp));
		return sb.toString();
	}

	/**
	 * 在卡片正文下方追加「查看文件」按钮（正文里识别的本地文件/图片路径查看入口）。
	 * <p>
	 * 走 {@code cardkit.cardElement.create}（同权限按钮），在正文 markdown 元素后插入一个含单个按钮的 {@code div}
	 * 容器；按钮 value 携带 {@code actionType=file_view} + {@code fileRef} 短引用 +
	 * {@code cardId}（图片内嵌定位按钮 所在卡片用）。传输未就绪仅告警并返回计算出的元素 id；真实 create 失败抛
	 * {@link UnsupportedOperationException} 由应用层降级（仅提示不展示入口）。
	 * </p>
	 */
	@Override
	public String appendFileViewButton(String cardId, String fileRef, String displayName) {
		String elementId = fileElementId(fileRef);
		com.lark.oapi.Client rest = client;
		if (rest == null) {
			log.warn("[Feishu] 传输未就绪，放弃追加查看文件按钮 | cardId={}", cardId);
			return elementId;
		}
		try {
			rest.cardkit()
				.v1()
				.cardElement()
				.create(CreateCardElementReq.newBuilder()
					.cardId(cardId)
					.createCardElementReqBody(CreateCardElementReqBody.newBuilder()
						.type(PERM_TYPE_INSERT_AFTER)
						.targetElementId(MD_ELEMENT_ID)
						.elements(fileViewButtonsJson(cardId, fileRef, displayName))
						.sequence(innerSequence())
						.build())
					.build());
		}
		catch (Exception e) {
			throw new UnsupportedOperationException("CardKit cardElement.create 失败: " + e.getMessage(), e);
		}
		return elementId;
	}

	/** 组装「查看文件」按钮容器的组元素 JSON（create 的 elements 字段，含一个 div：📎 文件名 + 查看按钮）。 */
	private String fileViewButtonsJson(String cardId, String fileRef, String displayName) {
		Map<String, Object> div = new LinkedHashMap<>();
		div.put("tag", "div");
		div.put("element_id", fileElementId(fileRef));
		div.put("elements", List.of(fileViewButton(cardId, fileRef, displayName)));
		return objectMapper.writeValueAsString(List.of(div));
	}

	/** 组装单个「查看文件」按钮（text/name/value，value 携带 actionType + fileRef + cardId）。 */
	private Map<String, Object> fileViewButton(String cardId, String fileRef, String displayName) {
		Map<String, Object> text = new LinkedHashMap<>();
		text.put("tag", "plain_text");
		text.put("content", "📎 " + displayName + " 查看");

		Map<String, String> value = new LinkedHashMap<>();
		value.put(VALUE_KEY_ACTION_TYPE, LarkCardAction.TYPE_FILE_VIEW);
		value.put(VALUE_KEY_FILE_REF, fileRef);
		value.put(VALUE_KEY_CARD_ID, cardId);

		Map<String, Object> button = new LinkedHashMap<>();
		button.put("tag", "button");
		button.put("text", text);
		button.put("type", "primary");
		button.put("name", "file_view_" + fileElementId(fileRef));
		button.put("value", value);
		return button;
	}

	/** 图片扩展名（大小写不敏感，用于判断「查看文件」走图片消息）。 */
	private static final java.util.Set<String> IMAGE_EXTENSIONS = java.util.Set.of("png", "jpg", "jpeg", "gif", "webp",
			"bmp", "ico", "svg");

	/** 文本扩展名（大小写不敏感，用于判断「查看文件」走 markdown 代码块卡片）。 */
	private static final java.util.Set<String> TEXT_EXTENSIONS = java.util.Set.of("txt", "md", "markdown", "json",
			"yaml", "yml", "xml", "csv", "java", "kt", "py", "js", "ts", "tsx", "jsx", "vue", "css", "scss", "html",
			"go", "rs", "c", "h", "cpp", "sh", "bash", "bat", "sql", "toml", "properties", "ini", "log");

	/**
	 * 把本地文件内容展示为一条新的飞书消息（「查看文件」按钮点击后调用）。
	 * <p>
	 * 分派：图片（扩展名命中 {@link #IMAGE_EXTENSIONS}）上传飞书拿 {@code img_key} 后以图片消息渲染大图； 文本（命中
	 * {@link #TEXT_EXTENSIONS}）读取内容以 markdown 代码块卡片展示；其它二进制提示「请在桌面端打开」。
	 * 文件不存在/读取失败/上传失败均发送提示文本。此为 best-effort，失败不抛异常（物理状态不可控）。
	 * </p>
	 */
	@Override
	public void sendFileViewContent(String chatId, String path, String fileName) {
		com.lark.oapi.Client rest = client;
		if (rest == null) {
			log.warn("[Feishu] 传输未就绪，放弃展示文件 | chatId={} | file={}", chatId, fileName);
			return;
		}
		java.nio.file.Path p = java.nio.file.Path.of(path);
		String ext = extOf(fileName);
		try {
			if (!java.nio.file.Files.exists(p)) {
				sendError(chatId, "文件不存在或已被移动：" + fileName);
				return;
			}
			if (IMAGE_EXTENSIONS.contains(ext)) {
				sendImageMessage(rest, chatId, p);
			}
			else if (TEXT_EXTENSIONS.contains(ext)) {
				String content = java.nio.file.Files.readString(p);
				String body = "**📄 " + fileName + "**\n```\n" + truncate(content, MAX_FILE_VIEW_CHARS) + "\n```";
				sendError(chatId, body);
			}
			else {
				sendError(chatId, "该文件类型（." + ext + "）暂不支持在飞书内查看，请在桌面端打开：" + fileName);
			}
		}
		catch (Exception e) {
			log.warn("[Feishu] 展示文件失败 | chatId={} | file={} | err={}", chatId, fileName, e.getMessage());
			sendError(chatId, "文件读取失败：" + fileName);
		}
	}

	/** 文件查看文本内容最大展示字符数（防超长卡爆炸）。 */
	private static final int MAX_FILE_VIEW_CHARS = 8000;

	/**
	 * 在指定卡片内嵌一张本地图片：上传拿 {@code img_key} 后通过 {@code cardElement.create} 追加 {@code img}
	 * 组件（{@code preview=true} 点击放大）。非图片返回 {@code null}（应用层降级到
	 * {@link #sendFileViewContent}）。
	 * <p>
	 * 注意：交互回调期间不能调用卡片更新接口（飞书错误码 200810），因此本方法应由<b>回调处理完成之后</b>的异步线程调用
	 * （图片上传通常耗时），或由应用层确认不违反该限制的时机调用。
	 * </p>
	 */
	@Override
	public String appendCardImage(String cardId, String path, String displayName) {
		String ext = extOf(displayName);
		if (!IMAGE_EXTENSIONS.contains(ext)) {
			log.info("[Feishu] 非图片文件，跳过卡片内嵌 img | file={}", displayName);
			return null;
		}
		com.lark.oapi.Client rest = client;
		java.nio.file.Path p = java.nio.file.Path.of(path);
		if (rest == null) {
			log.warn("[Feishu] 传输未就绪，放弃内嵌图片 | cardId={} | file={}", cardId, displayName);
			return null;
		}
		String imgKey = uploadImageKey(rest, p);
		if (imgKey == null || imgKey.isBlank()) {
			log.warn("[Feishu] 图片上传失败，放弃内嵌 | file={}", displayName);
			return null;
		}
		String elementId = imgElementId(displayName);
		try {
			rest.cardkit()
				.v1()
				.cardElement()
				.create(CreateCardElementReq.newBuilder()
					.cardId(cardId)
					.createCardElementReqBody(CreateCardElementReqBody.newBuilder()
						.type(PERM_TYPE_INSERT_AFTER)
						.targetElementId(MD_ELEMENT_ID)
						.elements(cardImageJson(elementId, imgKey, displayName))
						.sequence(innerSequence())
						.build())
					.build());
			log.info("[Feishu] 已内嵌图片到卡片 | cardId={} | file={} | imgKey={} | elementId={}", cardId, displayName, imgKey,
					elementId);
			return elementId;
		}
		catch (Exception e) {
			log.warn("[Feishu] 卡片内嵌 img 失败 | cardId={} | file={} | err={}", cardId, displayName, e.getMessage());
			return null;
		}
	}

	/** img 元素 id 前缀（卡片元素 id 需字母开头且 ≤20 字符）。 */
	private static final String IMG_ELEMENT_PREFIX = "img_";

	/** 从展示名派生 img 元素 id（img_ + 净化截断 ≤20，同 {@link #fileElementId} 口径）。 */
	private String imgElementId(String displayName) {
		String raw = displayName == null ? "" : displayName;
		StringBuilder sb = new StringBuilder(IMG_ELEMENT_PREFIX);
		int budget = 20 - IMG_ELEMENT_PREFIX.length();
		raw.chars()
			.map(c -> (Character.isLetterOrDigit(c) || c == '_') ? c : '_')
			.limit(budget)
			.forEach(cp -> sb.appendCodePoint(cp));
		return sb.toString();
	}

	/** 组装卡片内嵌 img 组件的组元素 JSON（create 的 elements 字段，preview=true 点击放大）。 */
	private String cardImageJson(String elementId, String imgKey, String displayName) {
		Map<String, Object> img = new LinkedHashMap<>();
		img.put("tag", "img");
		img.put("element_id", elementId);
		img.put("img_key", imgKey);
		img.put("preview", true);
		Map<String, Object> alt = new LinkedHashMap<>();
		alt.put("tag", "plain_text");
		alt.put("content", displayName);
		img.put("alt", alt);
		return objectMapper.writeValueAsString(List.of(img));
	}

	/** 取文件名扩展名（小写，无点；无扩展名返回空串）。 */
	private static String extOf(String fileName) {
		int dot = fileName.lastIndexOf('.');
		return dot >= 0 && dot < fileName.length() - 1 ? fileName.substring(dot + 1).toLowerCase() : "";
	}

	/** 超长文本截断（保留头部 + 省略标记）。 */
	private static String truncate(String s, int max) {
		return s.length() <= max ? s : s.substring(0, max) + "\n…（已截断）";
	}

	/** 发送图片消息：上传飞书拿 img_key 后以图片消息发送（飞书图片查看器支持缩放/全屏）。 */
	private void sendImageMessage(com.lark.oapi.Client rest, String chatId, java.nio.file.Path p) {
		// 上传图片拿 img_key：im/v1/image/create（image_type=message），返回 image_key。
		// 具体 DTO 以 oapi-sdk 的 CreateImageReq/ImageService 为准（实现时对照 SDK 编译对齐）；
		// 上传失败降级为提示文本。
		String imgKey = uploadImageKey(rest, p);
		if (imgKey == null || imgKey.isBlank()) {
			sendError(chatId, "图片上传失败，请在桌面端打开：" + p.getFileName());
			return;
		}
		// 以图片消息发送（msg_type=image，content={"image_key":...}），飞书客户端展示大图可缩放。
		try {
			CreateMessageResp resp = rest.im()
				.v1()
				.message()
				.create(CreateMessageReq.newBuilder()
					.receiveIdType("chat_id")
					.createMessageReqBody(CreateMessageReqBody.newBuilder()
						.receiveId(chatId)
						.msgType(MSG_TYPE_IMAGE)
						.content(imageContentJson(imgKey))
						.build())
					.build());
			if (!resp.success()) {
				log.warn("[Feishu] 图片消息发送失败 | chatId={} | code={} | msg={}", chatId, resp.getCode(), resp.getMsg());
			}
		}
		catch (Exception e) {
			log.warn("[Feishu] 图片消息发送异常 | chatId={} | err={}", chatId, e.getMessage());
		}
	}

	/**
	 * 上传本地图片拿 img_key（im/v1/image/create，image_type=message）。
	 * <p>
	 * SDK 调用链：{@code client.im().v1().image().create(CreateImageReq)}，请求体带
	 * {@code image_type=message} + 图片 {@code java.io.File}；响应
	 * {@code getData().getImageKey()} 即卡片 {@code img} 所需 img_key。 上传失败返回
	 * null（由调用方降级为提示文本）。
	 * </p>
	 */
	private String uploadImageKey(com.lark.oapi.Client rest, java.nio.file.Path p) {
		try {
			CreateImageReqBody body = CreateImageReqBody.newBuilder().imageType("message").image(p.toFile()).build();
			CreateImageReq req = CreateImageReq.newBuilder().createImageReqBody(body).build();
			CreateImageResp resp = rest.im().v1().image().create(req);
			if (!resp.success()) {
				log.warn("[Feishu] 图片上传失败 | file={} | code={} | msg={}", p.getFileName(), resp.getCode(),
						resp.getMsg());
				return null;
			}
			CreateImageRespBody data = resp.getData();
			return data != null ? data.getImageKey() : null;
		}
		catch (Exception e) {
			log.warn("[Feishu] 图片上传异常 | file={} | err={}", p.getFileName(), e.getMessage());
			return null;
		}
	}

	/** 图片消息 content 字段（{"image_key":"..."}）。 */
	private String imageContentJson(String imgKey) {
		Map<String, String> m = new LinkedHashMap<>();
		m.put("image_key", imgKey);
		return objectMapper.writeValueAsString(m);
	}

	/**
	 * 组装权限按钮容器的组元素 JSON（create 的 {@code elements} 字段，含一个 {@code div}：允许/拒绝两钮）。
	 * <p>
	 * 按钮 value 携带回调定位所需字段：actionType/askId/sessionId/callId/decision；其中 askId 与 sessionId
	 * 真机点击回调时原样带回，用于 resolve 权限询问与定位回复聚合器。
	 * </p>
	 */
	private String permissionButtonsJson(String callId, String askId, String sessionId) {
		Map<String, Object> div = new LinkedHashMap<>();
		div.put("tag", "div");
		div.put("element_id", permElementId(callId));
		div.put("elements",
				List.of(permissionButton("✅ 允许", "primary", "perm_allow", callId, "allow", askId, sessionId),
						permissionButton("❌ 拒绝", "default", "perm_deny", callId, "deny", askId, sessionId)));
		return objectMapper.writeValueAsString(List.of(div));
	}

	/**
	 * 组装单个权限按钮（text/type/name/value，value 携带 actionType/askId/sessionId/callId/decision）。
	 */
	private Map<String, Object> permissionButton(String label, String type, String name, String callId, String decision,
			String askId, String sessionId) {
		Map<String, Object> text = new LinkedHashMap<>();
		text.put("tag", "plain_text");
		text.put("content", label);

		Map<String, String> value = new LinkedHashMap<>();
		value.put(VALUE_KEY_ACTION_TYPE, LarkCardAction.TYPE_PERMISSION);
		value.put(VALUE_KEY_ASK_ID, askId);
		value.put(VALUE_KEY_SESSION_ID, sessionId);
		value.put(VALUE_KEY_CALL_ID, callId);
		value.put(VALUE_KEY_DECISION, decision);

		Map<String, Object> button = new LinkedHashMap<>();
		button.put("tag", "button");
		button.put("text", text);
		button.put("type", type);
		button.put("name", name + "_" + callId);
		button.put("value", value);
		return button;
	}

	/** 组装权限已处理结果的 markdown 元素 JSON（update 的 {@code element} 字段，替换原按钮容器为静态文本）。 */
	private String permissionResultJson(String elementId, String text) {
		Map<String, Object> md = new LinkedHashMap<>();
		md.put("tag", "markdown");
		md.put("element_id", elementId);
		md.put("content", text);
		return objectMapper.writeValueAsString(md);
	}

	@Override
	public void sendError(String chatId, String text) {
		com.lark.oapi.Client rest = client;
		if (rest == null) {
			log.warn("[Feishu] 传输未就绪，放弃发送错误提示 | chatId={}", chatId);
			return;
		}
		try {
			CreateMessageResp resp = rest.im()
				.v1()
				.message()
				.create(CreateMessageReq.newBuilder()
					.receiveIdType("chat_id")
					.createMessageReqBody(CreateMessageReqBody.newBuilder()
						.receiveId(chatId)
						.msgType(MSG_TYPE_TEXT)
						.content(textContentJson(text))
						.build())
					.build());
			if (!resp.success()) {
				log.warn("[Feishu] 文本消息发送失败 | chatId={} | code={} | msg={}", chatId, resp.getCode(), resp.getMsg());
			}
		}
		catch (Exception e) {
			log.warn("[Feishu] 文本消息发送异常 | chatId={} | err={}", chatId, e.getMessage());
		}
	}

	@Override
	public void sendBindGuideCard(String chatId, List<LarkBindOption> options) {
		com.lark.oapi.Client rest = client;
		if (rest == null) {
			log.warn("[Feishu] 传输未就绪，放弃发送绑定引导卡片 | chatId={}", chatId);
			return;
		}
		String cardId;
		try {
			CreateCardResp resp = rest.cardkit()
				.v1()
				.card()
				.create(CreateCardReq.newBuilder()
					.createCardReqBody(
							CreateCardReqBody.newBuilder().type(CARD_TYPE).data(bindGuideCardJson(options)).build())
					.build());
			cardId = checkData(resp).getCardId();
		}
		catch (Exception e) {
			log.warn("[Feishu] 创建绑定引导卡片失败 | chatId={} | err={}", chatId, e.getMessage());
			return;
		}
		try {
			CreateMessageResp sent = rest.im()
				.v1()
				.message()
				.create(CreateMessageReq.newBuilder()
					.receiveIdType("chat_id")
					.createMessageReqBody(CreateMessageReqBody.newBuilder()
						.receiveId(chatId)
						.msgType(MSG_TYPE_CARD)
						.content(cardContentJson(cardId))
						.build())
					.build());
			if (!sent.success()) {
				log.warn("[Feishu] 绑定引导卡片发送失败 | chatId={} | code={} | msg={}", chatId, sent.getCode(), sent.getMsg());
			}
		}
		catch (Exception e) {
			log.warn("[Feishu] 绑定引导卡片发送异常 | chatId={} | err={}", chatId, e.getMessage());
		}
	}

	@Override
	public String sendSwitchCard(String chatId, LarkSwitchCardData data) {
		com.lark.oapi.Client rest = client;
		if (rest == null) {
			log.warn("[Feishu] 传输未就绪，放弃发送切换卡片 | chatId={}", chatId);
			return null;
		}
		String cardId;
		try {
			String cardJson = switchCardJson(data);
			// 打印发给飞书的切换卡片（含工作区/会话下拉 options），用于真机验证联动会话是否跟随工作区变化
			log.info("[Feishu] 发送切换卡片 | chatId={} | activeWorkspaceId={}\n{}", chatId, data.activeWorkspaceId(),
					prettyJson(cardJson));
			CreateCardResp resp = rest.cardkit()
				.v1()
				.card()
				.create(CreateCardReq.newBuilder()
					.createCardReqBody(CreateCardReqBody.newBuilder().type(CARD_TYPE).data(cardJson).build())
					.build());
			cardId = checkData(resp).getCardId();
		}
		catch (Exception e) {
			log.warn("[Feishu] 创建切换卡片失败 | chatId={} | err={}", chatId, e.getMessage());
			return null;
		}
		try {
			CreateMessageResp sent = rest.im()
				.v1()
				.message()
				.create(CreateMessageReq.newBuilder()
					.receiveIdType("chat_id")
					.createMessageReqBody(CreateMessageReqBody.newBuilder()
						.receiveId(chatId)
						.msgType(MSG_TYPE_CARD)
						.content(cardContentJson(cardId))
						.build())
					.build());
			if (!sent.success()) {
				log.warn("[Feishu] 切换卡片发送失败 | chatId={} | code={} | msg={}", chatId, sent.getCode(), sent.getMsg());
				return null;
			}
		}
		catch (Exception e) {
			log.warn("[Feishu] 切换卡片发送异常 | chatId={} | err={}", chatId, e.getMessage());
			return null;
		}
		return cardId;
	}

	/**
	 * 组装「切换工作区/会话」交互卡片（JSON 2.0，一卡两下拉，联动交互）。
	 * <p>
	 * 上区块：当前工作区标签 + 工作区下拉（{@code select_static}，options 为全部已存在工作区，含当前激活，
	 * 初始选中当前激活工作区，选中即切换激活工作区）； 下区块：当前会话标签 + 会话下拉（options 为当前工作区下会话，
	 * 初始选中当前激活会话，选中即切换当前会话）。 两个下拉通过固定 {@code name} 区分动作类型，选中项 value 经
	 * {@code action.option} 回调带回（见 {@link #toCardAction}）。动态文案（工作区名/会话名）由 Jackson 转义防注入。
	 * </p>
	 * <p>
	 * 关键：{@code select_static} 不能直接放在 {@code body.elements} 根节点（会静默丢弃交互、不可点击）， 必须嵌套在
	 * {@code interactive_container} 交互容器中（官方嵌套规则），故每个下拉各自包一层交互容器。
	 * </p>
	 * <p>
	 * 返回 {@link Map} 而非 JSON 字符串：创建卡片（序列化为字符串）与回调响应更新（直接传 Map 给 gson 序列化， 避免 JsonNode 被
	 * gson 错误序列化）共用此结构。
	 * </p>
	 * @param data 切换卡片数据
	 * @return 卡片 JSON 2.0 结构（Map）
	 */
	private Map<String, Object> switchCardMap(LarkSwitchCardData data) {
		Map<String, Object> title = new LinkedHashMap<>();
		title.put("tag", "plain_text");
		title.put("content", "切换工作区 / 会话");

		Map<String, Object> header = new LinkedHashMap<>();
		header.put("title", title);

		// 上区块：当前工作区标签
		Map<String, Object> wsLabel = new LinkedHashMap<>();
		wsLabel.put("tag", "markdown");
		wsLabel.put("content", "**当前工作区**：" + data.activeWorkspaceName());

		// 工作区下拉：name 固定为 select_workspace，选中项 value = workspaceId（经 action.option 回调带回）。
		// initial_index 指向当前激活工作区在 options 中的位置（1-based；未命中时为 0 即不展示初始选中）。
		// 必须包在 interactive_container 中才能交互（根节点直接放 select_static 不可点击）
		List<Map<String, Object>> wsOptions = data.workspaces()
			.stream()
			.map(opt -> option(opt.name(), opt.workspaceId()))
			.toList();
		Map<String, Object> wsSelect = new LinkedHashMap<>();
		wsSelect.put("tag", "select_static");
		wsSelect.put("name", LarkCardAction.TYPE_SELECT_WORKSPACE);
		wsSelect.put("placeholder", placeholder("选择工作区"));
		wsSelect.put("behaviors", List.of(behavior(LarkCardAction.TYPE_SELECT_WORKSPACE)));
		wsSelect.put("initial_index", indexOfOption(wsOptions, data.activeWorkspaceId()));
		wsSelect.put("options", wsOptions);
		Map<String, Object> wsContainer = interactiveContainer(wsSelect);

		// 下区块：当前会话标签
		String currentSession = data.activeSessionName() != null ? data.activeSessionName() : "(尚未选择会话)";
		Map<String, Object> sesLabel = new LinkedHashMap<>();
		sesLabel.put("tag", "markdown");
		sesLabel.put("content", "**当前会话**：" + currentSession);

		// 会话下拉：name 固定为 select_session，选中项 value = sessionId（经 action.option
		// 回调带回），同样包交互容器。initial_index 指向当前激活会话（若有绑定）。
		// 会话列表为空时（当前工作区无任何会话）降级为提示文本行——空 options 的 select_static 会渲染成禁用态不可点击。
		List<Map<String, Object>> sesOptions = data.sessions()
			.stream()
			.map(opt -> option(opt.name(), opt.sessionId()))
			.toList();
		Object sesContainer;
		if (sesOptions.isEmpty()) {
			Map<String, Object> noSessionHint = new LinkedHashMap<>();
			noSessionHint.put("tag", "markdown");
			noSessionHint.put("content", "当前工作区暂无会话，可直接发消息新建会话。");
			sesContainer = noSessionHint;
		}
		else {
			Map<String, Object> sesSelect = new LinkedHashMap<>();
			sesSelect.put("tag", "select_static");
			sesSelect.put("name", LarkCardAction.TYPE_SELECT_SESSION);
			sesSelect.put("placeholder", placeholder("选择会话"));
			sesSelect.put("behaviors", List.of(behavior(LarkCardAction.TYPE_SELECT_SESSION)));
			sesSelect.put("initial_index",
					data.activeSessionId() != null ? indexOfOption(sesOptions, data.activeSessionId()) : 0);
			sesSelect.put("options", sesOptions);
			sesContainer = interactiveContainer(sesSelect);
		}

		// 拼接 elements：工作区标签 + 工作区下拉容器 + 会话标签 + 会话下拉容器（或空会话提示）
		List<Object> elements = new java.util.ArrayList<>();
		elements.add(wsLabel);
		elements.add(wsContainer);
		elements.add(sesLabel);
		elements.add(sesContainer);

		Map<String, Object> body = new LinkedHashMap<>();
		body.put("elements", elements);

		Map<String, Object> card = new LinkedHashMap<>();
		card.put("schema", "2.0");
		card.put("header", header);
		card.put("body", body);
		return card;
	}

	/** 切换卡片的紧凑 JSON 字符串（创建卡片实体用）。 */
	private String switchCardJson(LarkSwitchCardData data) {
		return objectMapper.writeValueAsString(switchCardMap(data));
	}

	/**
	 * 计算目标值在 options 中的初始选中序号（{@code select_static} 的 initial_index，1-based）。
	 * @return 命中返回 1-based 位置；未命中返回 0（飞书语义：0 表示不展示初始选中项）
	 */
	private int indexOfOption(List<Map<String, Object>> options, String value) {
		for (int i = 0; i < options.size(); i++) {
			@SuppressWarnings("unchecked")
			Map<String, Object> opt = (Map<String, Object>) options.get(i);
			if (value != null && value.equals(opt.get("value"))) {
				return i + 1;
			}
		}
		return 0;
	}

	/**
	 * 把单行 JSON 字符串格式化为带缩进的换行形式（仅用于日志可读性，不影响发送用的紧凑 JSON）。
	 * @param json 单行 JSON
	 * @return 缩进格式化后的 JSON；解析失败时原样返回
	 */
	private String prettyJson(String json) {
		try {
			return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(objectMapper.readTree(json));
		}
		catch (Exception e) {
			return json;
		}
	}

	/**
	 * 组装交互容器（{@code interactive_container}）：包裹单个交互组件。
	 * <p>
	 * 官方嵌套规则：{@code select_static} 等交互组件必须嵌套在交互容器/分栏/表单/折叠面板/循环容器中，
	 * 直接放卡片根节点会静默丢弃交互（不可点击）。容器内组件垂直排列、无边框。
	 * </p>
	 */
	private Map<String, Object> interactiveContainer(Map<String, Object> element) {
		Map<String, Object> container = new LinkedHashMap<>();
		container.put("tag", "interactive_container");
		container.put("width", "fill");
		container.put("direction", "vertical");
		container.put("has_border", false);
		container.put("elements", List.of(element));
		return container;
	}

	/** 组装下拉占位文本（plain_text）。 */
	private Map<String, Object> placeholder(String content) {
		Map<String, Object> text = new LinkedHashMap<>();
		text.put("tag", "plain_text");
		text.put("content", content);
		return text;
	}

	/** 组装下拉选项（text + value）。 */
	private Map<String, Object> option(String label, String value) {
		Map<String, Object> text = new LinkedHashMap<>();
		text.put("tag", "plain_text");
		text.put("content", label);
		Map<String, Object> option = new LinkedHashMap<>();
		option.put("text", text);
		option.put("value", value);
		return option;
	}

	/** 组装下拉回传交互（callback + actionType 标记，选中时随回调带回）。 */
	private Map<String, Object> behavior(String actionType) {
		Map<String, String> value = new LinkedHashMap<>();
		value.put(VALUE_KEY_ACTION_TYPE, actionType);
		Map<String, Object> behavior = new LinkedHashMap<>();
		behavior.put("type", "callback");
		behavior.put("value", value);
		return behavior;
	}

	/**
	 * 统一校验响应：非成功则抛出 {@link IllegalStateException}，成功返回 data。
	 */
	private <T> T checkData(com.lark.oapi.core.response.BaseResponse<T> resp) {
		if (!resp.success()) {
			throw new IllegalStateException(resp.getCode() + ":" + resp.getMsg());
		}
		return resp.getData();
	}

	/** {@code sequence} 触碰并自增（原子化取当前自增值）。 */
	private int innerSequence() {
		return (int) sequence.incrementAndGet();
	}

	/**
	 * 构造卡片实体的 raw JSON（CardKit JSON 2.0，四层：header + 用户输入 + 折叠过程区 + markdown 正文）。
	 */
	private String cardJson(String text) {
		return objectMapper.writeValueAsString(columnCard(text));
	}

	/**
	 * 组装 JSON 2.0 四层卡片（开启流式更新）：
	 * <ol>
	 * <li><b>header（静态）</b>：固定标题「Yuemo Agent」，不承载状态。</li>
	 * <li><b>用户输入元素</b>（{@link #USER_INPUT_ELEMENT_ID}）：由聚合器经 {@link #patchUserInput}
	 * 补发用户消息。</li>
	 * <li><b>折叠面板过程区</b>（{@link #PROCESS_MD_ELEMENT_ID}）：工具/权限状态行。</li>
	 * <li><b>正文 markdown</b>（{@link #MD_ELEMENT_ID}）：Agent 流式回复。</li>
	 * </ol>
	 * 仅 {@link #sendText} 建卡时使用；后续增量走元素级 content 接口，依赖首卡固定的 element_id +
	 * {@code streaming_mode} 渲染打字机效果。content 动态文本由 Jackson 转义避免注入。
	 */
	private Map<String, Object> columnCard(String text) {
		// 1. header（静态）
		Map<String, Object> headerTitle = new LinkedHashMap<>();
		headerTitle.put("tag", "plain_text");
		headerTitle.put("content", "Yuemo Agent");
		Map<String, Object> header = new LinkedHashMap<>();
		header.put("title", headerTitle);

		// 2. 用户输入元素：建卡时留空，由 patchUserInput 补发
		Map<String, Object> userMd = new LinkedHashMap<>();
		userMd.put("tag", "markdown");
		userMd.put("content", "");
		userMd.put("element_id", USER_INPUT_ELEMENT_ID);

		// 3. 折叠面板过程区（复用现有 PROCESS_PANEL_TITLE/PROCESS_PANEL_ICON_TOKEN）
		Map<String, Object> processMd = new LinkedHashMap<>();
		processMd.put("tag", "markdown");
		processMd.put("content", "");
		processMd.put("element_id", PROCESS_MD_ELEMENT_ID);
		Map<String, Object> headerTitle2 = new LinkedHashMap<>();
		headerTitle2.put("tag", "markdown");
		headerTitle2.put("content", PROCESS_PANEL_TITLE);
		Map<String, Object> headerIcon = new LinkedHashMap<>();
		headerIcon.put("tag", "standard_icon");
		headerIcon.put("token", PROCESS_PANEL_ICON_TOKEN);
		Map<String, Object> panelHeader = new LinkedHashMap<>();
		panelHeader.put("title", headerTitle2);
		panelHeader.put("icon", headerIcon);
		Map<String, Object> processPanel = new LinkedHashMap<>();
		processPanel.put("tag", "collapsible_panel");
		processPanel.put("expanded", true);
		processPanel.put("header", panelHeader);
		processPanel.put("elements", List.of(processMd));

		// 4. 正文 markdown 流式
		Map<String, Object> markdown = new LinkedHashMap<>();
		markdown.put("tag", "markdown");
		markdown.put("content", text);
		markdown.put("element_id", MD_ELEMENT_ID);

		Map<String, Object> body = new LinkedHashMap<>();
		body.put("elements", List.of(userMd, processPanel, markdown));

		Map<String, Object> config = new LinkedHashMap<>();
		config.put("streaming_mode", true);

		Map<String, Object> card = new LinkedHashMap<>();
		card.put("schema", "2.0");
		card.put("header", header);
		card.put("config", config);
		card.put("body", body);
		return card;
	}

	/**
	 * 组装绑定引导交互卡片（JSON 2.0），含标题 + 正文提示 + 每个 workspace 一个按钮， 按钮 value 携带
	 * {@link #VALUE_KEY_WORKSPACE_ID} 供回调定位。
	 * @param options 可选绑定的 workspace 列表
	 * @return CardKit JSON 2.0 卡片 JSON 字符串
	 */
	private String bindGuideCardJson(List<LarkBindOption> options) {
		Map<String, Object> title = new LinkedHashMap<>();
		title.put("tag", "plain_text");
		title.put("content", "欢迎使用 Yuemo AI Agent");

		Map<String, Object> header = new LinkedHashMap<>();
		header.put("title", title);

		// 正文提示
		Map<String, Object> prompt = new LinkedHashMap<>();
		prompt.put("tag", "markdown");
		prompt.put("content", "当前会话还未绑定项目，请选择一个项目开始使用：");

		// 按钮列表
		List<Map<String, Object>> buttons = options.stream().map(opt -> {
			Map<String, Object> btnText = new LinkedHashMap<>();
			btnText.put("tag", "plain_text");
			btnText.put("content", opt.name());

			Map<String, String> value = new LinkedHashMap<>();
			value.put(VALUE_KEY_ACTION_TYPE, LarkCardAction.TYPE_BIND_WORKSPACE);
			value.put(VALUE_KEY_WORKSPACE_ID, opt.workspaceId());

			Map<String, Object> button = new LinkedHashMap<>();
			button.put("tag", "button");
			button.put("text", btnText);
			button.put("type", "primary");
			button.put("value", value);
			// name 飞书要求按钮有唯一 name，用于标识回调来源
			button.put("name", "bind_" + opt.workspaceId());
			return button;
		}).toList();

		// 拼接 elements：prompt + 所有按钮 + 命令提示
		List<Object> elements = new java.util.ArrayList<>();
		elements.add(prompt);
		elements.addAll(buttons);

		// 命令提示：告知 /yuemo 为通用帮助命令，绑定后可切换工作区/会话
		Map<String, Object> hint = new LinkedHashMap<>();
		hint.put("tag", "markdown");
		hint.put("content", "提示：绑定后发送 /yuemo 命令，可随时切换工作区 / 会话");
		elements.add(hint);

		Map<String, Object> body = new LinkedHashMap<>();
		body.put("elements", elements);

		Map<String, Object> card = new LinkedHashMap<>();
		card.put("schema", "2.0");
		card.put("header", header);
		card.put("body", body);
		return objectMapper.writeValueAsString(card);
	}

	/**
	 * IM 消息里关联 CardKit 卡片实体的 content 字段（{"type":"card","data":{"card_id":"..."}}，缺外层包装会报
	 * 200621）。
	 */
	private String cardContentJson(String cardId) {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("card_id", cardId);
		Map<String, Object> content = new LinkedHashMap<>();
		content.put("type", "card");
		content.put("data", data);
		return objectMapper.writeValueAsString(content);
	}

	/** 纯文本消息的 content 字段（{"text": "..."}）。 */
	private String textContentJson(String text) {
		Map<String, String> m = new LinkedHashMap<>();
		m.put("text", text);
		return objectMapper.writeValueAsString(m);
	}

	/**
	 * 处理卡片按钮回调（{@code card.action.trigger}）：解析 chatId / userId / actionType / 目标 ID， 构造
	 * {@link LarkCardAction} 喂回调。host 非 im_message（如链接预览）时无 open_chat_id，跳过。
	 * <p>
	 * 回调处理函数若返回新切换卡片数据，则渲染成卡片 JSON 放进响应 {@code card} 字段，由飞书在响应回调时更新当前卡片——
	 * 这是飞书推荐的交互后更新方式（交互回调期间不能调用卡片更新接口，错误码 200810）。
	 * </p>
	 */
	private P2CardActionTriggerResponse onCardActionEvent(P2CardActionTrigger event) {
		Function<LarkCardAction, Optional<LarkSwitchCardData>> callback = onCardAction;
		if (callback == null) {
			return new P2CardActionTriggerResponse();
		}
		P2CardActionTriggerData data = event.getEvent();
		if (data == null) {
			return new P2CardActionTriggerResponse();
		}
		CallBackOperator operator = data.getOperator();
		CallBackContext context = data.getContext();
		String userId = operator != null ? operator.getOpenId() : null;
		String chatId = context != null ? context.getOpenChatId() : null;
		if (userId == null || chatId == null || userId.isBlank() || chatId.isBlank()) {
			log.info("[Feishu] 卡片回调字段不完整，忽略 | userId={} | chatId={}", userId, chatId);
			return new P2CardActionTriggerResponse();
		}
		LarkCardAction cardAction = toCardAction(chatId, userId, data.getAction());
		if (cardAction == null) {
			return new P2CardActionTriggerResponse();
		}
		try {
			Optional<LarkSwitchCardData> newCard = callback.apply(cardAction);
			if (newCard != null && newCard.isPresent()) {
				Map<String, Object> cardMap = switchCardMap(newCard.get());
				// 打印随回调响应返回的更新卡片，用于真机验证联动会话是否跟随工作区变化
				log.info("[Feishu] 回调响应更新卡片 | chatId={} | activeWorkspaceId={}\n{}", chatId,
						newCard.get().activeWorkspaceId(), prettyJson(objectMapper.writeValueAsString(cardMap)));
				return cardUpdateResponse(cardMap);
			}
		}
		catch (Exception e) {
			log.warn("[Feishu] 卡片回调处理失败 | chatId={} | actionType={} | err={}", chatId, cardAction.actionType(),
					e.getMessage());
		}
		return new P2CardActionTriggerResponse();
	}

	/**
	 * 构造「回调响应更新卡片」的响应：{@code card.type=raw}，{@code card.data} 为完整卡片 JSON 2.0 结构（Map）。
	 * <p>
	 * <b>关键</b>：{@code data} 必须传普通 {@link Map}（gson 可正确序列化为 JSON 对象）， 不能传 Jackson 的
	 * {@code JsonNode}——SDK 用 gson 序列化回调响应，JsonNode 会被序列化成错误结构导致飞书收不到卡片。
	 * </p>
	 * @param cardMap 卡片 JSON 2.0 结构（Map）
	 * @return 带 card 的响应
	 */
	private P2CardActionTriggerResponse cardUpdateResponse(Map<String, Object> cardMap) {
		P2CardActionTriggerResponse response = new P2CardActionTriggerResponse();
		CallBackCard callBackCard = new CallBackCard();
		callBackCard.setType("raw");
		callBackCard.setData(cardMap);
		response.setCard(callBackCard);
		return response;
	}

	/**
	 * 把回调 action 翻译为 {@link LarkCardAction}：按 value 中 {@link #VALUE_KEY_ACTION_TYPE} 分发，
	 * 校验目标 ID 非空。未知/不完整动作返回 null（应用层不处理）。
	 * <p>
	 * 支持两类组件：按钮（选中值在 value 的 workspaceId/sessionId 键）与下拉 select_static。下拉回调解读：
	 * </p>
	 * <ul>
	 * <li>选中值在 {@code action.option}（options[].value 回传）；</li>
	 * <li>动作类型取 {@code action.value} 中 {@link #VALUE_KEY_ACTION_TYPE}——由下拉
	 * {@code behaviors} 配置的 callback value 原样带回（切换卡两个下拉 behaviors.value 固定为
	 * {@code select_workspace}/{@code select_session}）；</li>
	 * <li><b>不依赖 {@code action.name}</b>：select_static 的 name 仅内嵌表单容器时才回传，非表单场景为
	 * null。</li>
	 * </ul>
	 */
	private LarkCardAction toCardAction(String chatId, String userId, CallBackAction action) {
		// 下拉（select_static）回调：选中值在 option，动作类型取 behaviors 回传的 actionType（非 action.name）
		if ("select_static".equals(action.getTag())) {
			String option = action.getOption();
			String actionType = extractValue(action, VALUE_KEY_ACTION_TYPE);
			if (LarkCardAction.TYPE_SELECT_WORKSPACE.equals(actionType) && notBlank(option)) {
				return LarkCardAction.selectWorkspace(chatId, userId, option);
			}
			if (LarkCardAction.TYPE_SELECT_SESSION.equals(actionType) && notBlank(option)) {
				return LarkCardAction.selectSession(chatId, userId, option);
			}
			log.info("[Feishu] 下拉回调动作不完整/未知，忽略 | actionType={} | option={}", actionType, option);
			return null;
		}
		String actionType = extractValue(action, VALUE_KEY_ACTION_TYPE);
		String workspaceId = extractValue(action, VALUE_KEY_WORKSPACE_ID);
		String sessionId = extractValue(action, VALUE_KEY_SESSION_ID);
		String askId = extractValue(action, VALUE_KEY_ASK_ID);
		String callId = extractValue(action, VALUE_KEY_CALL_ID);
		String decision = extractValue(action, VALUE_KEY_DECISION);
		if (LarkCardAction.TYPE_SWITCH_WORKSPACE.equals(actionType) && notBlank(workspaceId)) {
			return LarkCardAction.switchWorkspace(chatId, userId, workspaceId);
		}
		if (LarkCardAction.TYPE_SWITCH_SESSION.equals(actionType) && notBlank(sessionId)) {
			return LarkCardAction.switchSession(chatId, userId, sessionId);
		}
		if (LarkCardAction.TYPE_BIND_WORKSPACE.equals(actionType) && notBlank(workspaceId)) {
			return LarkCardAction.bindWorkspace(chatId, userId, workspaceId);
		}
		// 权限按钮回调：按钮 value 携带 actionType/askId/sessionId/callId/decision，askId/sessionId
		// 原样带回，
		// 交由应用层按 TYPE_PERMISSION 分发并 resolve（handlePermissionCardAction 缺字段时降级为仅日志）。
		if (LarkCardAction.TYPE_PERMISSION.equals(actionType) && notBlank(callId)) {
			return LarkCardAction.permission(chatId, userId, askId, sessionId, callId, decision);
		}
		// 「查看文件」按钮回调：按钮 value 携带 actionType/fileRef/cardId，交由应用层按 fileRef 读取本地文件并新发卡片。
		String fileRef = extractValue(action, VALUE_KEY_FILE_REF);
		if (LarkCardAction.TYPE_FILE_VIEW.equals(actionType) && notBlank(fileRef)) {
			String cardId = extractValue(action, VALUE_KEY_CARD_ID);
			return LarkCardAction.fileView(chatId, userId, cardId, fileRef);
		}
		log.info("[Feishu] 卡片回调动作不完整/未知，忽略 | actionType={} | workspaceId={} | sessionId={} | callId={}", actionType,
				workspaceId, sessionId, callId);
		return null;
	}

	/** 从按钮回调 action 的 value 中提取指定键的值（缺失返回 null）。 */
	@SuppressWarnings("unchecked")
	private String extractValue(CallBackAction action, String key) {
		if (action == null || action.getValue() == null) {
			return null;
		}
		Object value = action.getValue().get(key);
		return value == null ? null : String.valueOf(value);
	}

	/** 字符串非空（非 null 且非空白）。 */
	private static boolean notBlank(String s) {
		return s != null && !s.isBlank();
	}

	/**
	 * 解析入站消息事件：只处理文本消息，剥离 mention 占位符后构造 {@link LarkInboundMessage} 喂回调。
	 */
	private void onReceiveEvent(P2MessageReceiveV1 event, Consumer<LarkInboundMessage> onMessage) {
		P2MessageReceiveV1Data data = event.getEvent();
		if (data == null) {
			return;
		}
		EventMessage message = data.getMessage();
		if (message == null || !MSG_TYPE_TEXT.equals(message.getMessageType())) {
			return;
		}
		EventSender sender = data.getSender();
		String userId = sender != null && sender.getSenderId() != null ? sender.getSenderId().getOpenId() : null;
		String chatId = message.getChatId();
		if (userId == null || chatId == null || userId.isBlank() || chatId.isBlank()) {
			return;
		}
		String text = extractText(message.getContent());
		if (text == null || text.isBlank()) {
			return;
		}
		if (!"p2p".equals(message.getChatType())) {
			text = MENTION_PATTERN.matcher(text).replaceFirst("").trim();
		}
		boolean privateChat = "p2p".equals(message.getChatType());
		onMessage.accept(new LarkInboundMessage(chatId, userId, text, privateChat));
	}

	/** 从文本消息 content（{"text": "..."}）中解析明文。 */
	private String extractText(String content) {
		if (content == null || content.isBlank()) {
			return null;
		}
		try {
			return objectMapper.readTree(content).get("text").asText();
		}
		catch (Exception e) {
			log.warn("[Feishu] 解析消息文本失败 | content={} | err={}", content, e.getMessage());
			return content;
		}
	}

	/** 脱敏 AppId：仅保留末 4 位。 */
	private static String mask(String appId) {
		if (appId == null || appId.length() <= 4) {
			return "****";
		}
		return "****" + appId.substring(appId.length() - 4);
	}

}