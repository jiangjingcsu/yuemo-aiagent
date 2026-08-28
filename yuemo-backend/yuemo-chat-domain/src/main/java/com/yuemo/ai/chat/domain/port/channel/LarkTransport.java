package com.yuemo.ai.chat.domain.port.channel;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

import com.yuemo.ai.chat.domain.model.channel.lark.LarkBindOption;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkCardAction;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkSwitchCardData;

/**
 * 飞书传输适配器端口（channel 端口）。
 * <p>
 * 定义为 domain 端口，由 infrastructure 提供实现（真实接入基于官方 {@code oapi-sdk} 的
 * {@code FeishuTransport}：WebSocket 长连接事件订阅 + CardKit 卡片实体流式回复）。应用层与 domain 不感知飞书 SDK。
 * </p>
 * <p>
 * 职责分两块：
 * </p>
 * <ul>
 * <li><b>入站（Inbound）</b>：{@link #start(Consumer)} 建立与飞书的连接（长连接/Webhook）， 把收到的事件通过
 * {@link Consumer} 回调交给应用层处理。入站是异步的，transport 在连接就绪后才能消费。卡片按钮回调（交互组件） 经
 * {@link #setOnCardAction(Consumer)} 单独注册，与文本消息回调分离。</li>
 * <li><b>出站（Outbound）</b>：发送文本（先发占位卡）与按 messageId 增量 patch 卡片，实现"打字机"效果。 飞书卡片 patch
 * 有频控，节流由应用层 {@code LarkChannelService} 控制。绑定引导用 {@link #sendBindGuideCard} 发送交互卡片。</li>
 * </ul>
 *
 * <p>
 * ponytail：出站先收敛为 sendText/patchText/patchProcess/sendError/sendBindGuideCard
 * 五个最小操作，够用即可； 富媒体、消息分段等留待真需求再加。
 * </p>
 */
public interface LarkTransport {

	/**
	 * 启动连接并注册消息回调。
	 * <p>
	 * 应在飞书通道启用时调用一次。实现需自行保证断线重连等传输层可靠性；连接不可用时应记录错误但不得抛出阻塞应用启动 （物理设备状态不由调用方控制）。
	 * </p>
	 * @param onMessage 收到入站消息时的回调（后续消息由连接线程串行喂给该回调）
	 */
	void start(Consumer<LarkInboundMessage> onMessage);

	/**
	 * 注册卡片交互回调（如引导卡片按钮点击）。
	 * <p>
	 * 与 {@link #start(Consumer)} 分离注册：文本消息与卡片回调是两类入站事件。 在调用 {@link #start} 之前设置即可。
	 * </p>
	 * <p>
	 * 回调处理函数返回<b>新切换卡片数据</b>（{@link Optional}）：下拉联动场景（切换工作区后会话下拉需刷新）由应用层返回
	 * 最新组装数据，transport 会把它渲染成卡片 JSON 放进 {@code card.action.trigger} 回调响应，由飞书在响应时更新当前卡片——
	 * 避免在交互回调期间调用卡片更新接口（飞书限制，错误码 200810）。非卡片联动场景返回 {@link Optional#empty()}。
	 * </p>
	 * @param onCardAction 收到卡片按钮/下拉回调时的处理器（携带 chatId / userId / actionType / 目标 ID）
	 */
	void setOnCardAction(Function<LarkCardAction, Optional<LarkSwitchCardData>> onCardAction);

	/**
	 * 关闭连接，释放资源（应用关闭时调用）。
	 */
	void stop();

	/**
	 * 向指定会话发送一条消息（占位卡），返回飞书消息 ID 供后续 {@link #patchText} 复用。
	 * @param chatId 目标会话 ID
	 * @param text 初始正文（可为空字符串，作为"正在回复"占位）
	 * @return 飞书消息 ID
	 */
	String sendText(String chatId, String text);

	/**
	 * 按消息 ID 增量 patch 卡片正文（覆盖式替换为最新完整文本）。
	 * <p>
	 * 用于把 Agent 流式文本增量同步到飞书。调用频率由应用层节流控制。
	 * </p>
	 * @param messageId 由 {@link #sendText} 返回的飞书消息 ID
	 * @param text 最新完整正文
	 */
	void patchText(String messageId, String text);

	/**
	 * 按消息 ID 覆盖更新卡片「过程区」文本（折叠面板内的工具调用/权限询问等状态行）。
	 * <p>
	 * 与 {@link #patchText} 分工：正文区承载 Agent 流式回复，过程区承载「🔧 调用 xxx / ✅ xxx 完成」等
	 * 低频状态行，二者是同一卡片上的两个独立元素，互不覆盖。
	 * </p>
	 * @param messageId 由 {@link #sendText} 返回的飞书消息 ID
	 * @param processText 最新完整过程区文本
	 */
	void patchProcess(String messageId, String processText);

	/**
	 * 覆盖式更新卡片「用户输入」独立元素（{@code element_id=yuemo_user}）。 建卡时随 {@link #sendText}
	 * 首发一次；本方法用于聚合器补发用户输入，幂等 guard 由调用方保证。
	 * @param cardId 卡片实体 id（{@link #sendText} 返回）
	 * @param userInput 用户消息文本（原样回显，带引导语由实现渲染）
	 */
	void patchUserInput(String cardId, String userInput);

	/**
	 * 向指定会话发送一段纯错误/提示文本（非卡片流，如"该项目未绑定"）。
	 * @param chatId 目标会话 ID
	 * @param text 错误或提示文本
	 */
	void sendError(String chatId, String text);

	/**
	 * 向指定会话发送一张项目绑定引导卡片（含可点选的 workspace 按钮）。
	 * <p>
	 * 用于未绑定项目时引导用户点选要绑定的项目：每个 {@link LarkBindOption} 渲染一个按钮， 点击后触发卡片交互回调 （见
	 * {@link #setOnCardAction(Consumer)}）。选项列表为空时应发送纯文本提示（前端先创建项目）。
	 * </p>
	 * @param chatId 目标会话 ID
	 * @param options 可选绑定的项目列表
	 */
	void sendBindGuideCard(String chatId, List<LarkBindOption> options);

	/**
	 * 向指定会话发送一张「切换工作区/会话」交互卡片（一卡两区块）。
	 * <p>
	 * 用户发送 {@code /yuemo} 指令后由应用层调用：上区块为已绑定工作区按钮（点选切激活工作区）， 下区块为当前激活工作区下的
	 * 会话按钮（点选切当前会话）。每个按钮 value 携带 {@code actionType} 与目标 ID， 点击后触发卡片交互回调（见
	 * {@link #setOnCardAction(Function)}），由应用层按 {@link LarkCardAction#actionType()} 分发。
	 * </p>
	 * @param chatId 目标会话 ID
	 * @param data 切换卡片数据（active 指针 + 工作区/会话按钮列表）
	 * @return 卡片实体 id
	 */
	String sendSwitchCard(String chatId, LarkSwitchCardData data);

	/**
	 * 在卡片过程区下方追加权限确认按钮（允许/拒绝两钮），返回按钮元素 id 供回调定位。
	 * <p>
	 * 按钮 value 携带 {@code actionType/askId/sessionId/callId/decision} 供回调识别该权限询问； askId 与
	 * sessionId 写入按钮 value，真机点击回调时原样带回，用于 resolve 权限询问与定位回复聚合器。 点击回调经
	 * {@link #setOnCardAction(Function)} 交由应用层解析。若 SDK 无法组件级新增元素，可抛
	 * {@link UnsupportedOperationException}，由应用层降级为过程区文本提示。
	 * </p>
	 * @param cardId 卡片实体 id（{@link #sendText} 返回）
	 * @param callId 工具调用 id（用于生成按钮元素 id 与回调关联）
	 * @param tool 工具名称（用于按钮展示）
	 * @param askId 权限询问 id（写入按钮 value，回调时带回供 resolve）
	 * @param sessionId 会话 id（写入按钮 value，回调时带回供定位回复聚合器）
	 * @return 按钮元素 id（点击后可供 {@link #updatePermissionButton} 定位）
	 */
	String appendPermissionButton(String cardId, String callId, String tool, String askId, String sessionId);

	/**
	 * 点击后组件级更新权限按钮为该询问的已处理状态（已允许/已拒绝静态文本）。
	 * <p>
	 * 若 SDK 无法组件级 update，可抛 {@link UnsupportedOperationException}，由应用层降级为过程区文本行。
	 * </p>
	 * @param cardId 卡片实体 id
	 * @param elementId 按钮元素 id（{@link #appendPermissionButton} 返回）
	 * @param allowed true=已允许，false=已拒绝
	 */
	void updatePermissionButton(String cardId, String elementId, boolean allowed);

	/**
	 * 在卡片正文下方追加「查看文件」按钮（正文里识别的本地文件/图片路径的查看入口）。
	 * <p>
	 * 按钮 value 携带 {@code actionType=file_view} + {@code fileRef} 短引用（后端登记
	 * fileRef→绝对路径，避免把长路径塞进回调 value）；点击后由应用层按 fileRef 读取文件并新发卡片展示。 若 SDK 无法组件级追加，可抛
	 * {@link UnsupportedOperationException}，由应用层降级为仅提示（不展示入口）。
	 * </p>
	 * @param cardId 卡片实体 id
	 * @param fileRef 本地文件短引用 id（应用层登记 fileRef→绝对路径）
	 * @param displayName 按钮展示名（通常为文件名）
	 * @return 按钮元素 id（供后续定位/更新，当前无更新需求可为占位）
	 */
	String appendFileViewButton(String cardId, String fileRef, String displayName);

	/**
	 * 把本地文件内容展示为一条新的飞书消息（「查看文件」按钮点击后调用）。
	 * <p>
	 * 按文件类型分派：图片上传飞书拿 {@code img_key} 后以图片消息渲染大图（支持飞书图片查看器缩放/全屏）；文本文件读取内容 以 markdown
	 * 代码块卡片展示；其它二进制提示无法在飞书内展示（请桌面端打开）。文件不存在或读取失败时发送提示文本。
	 * </p>
	 * @param chatId 目标飞书会话 ID
	 * @param path 本地文件绝对路径
	 * @param fileName 展示用文件名
	 */
	void sendFileViewContent(String chatId, String path, String fileName);

	/**
	 * 在指定卡片内嵌一张本地图片（「查看文件」按钮点击后，图片内嵌到按钮所在卡片，不新增消息）。
	 * <p>
	 * 本地图片先上传飞书拿 {@code img_key}，再通过 {@code cardkit.cardElement.create} 在卡片上追加
	 * {@code img} 组件（{@code preview=true} 点击放大），实现「正文一体」的图片查看。 仅当文件是图片（扩展名命中
	 * 图片白名单）才内嵌：非图片返回 {@code null}，由应用层降级到 {@link #sendFileViewContent}。
	 * </p>
	 * @param cardId 目标卡片实体 id（按钮所在卡片）
	 * @param path 本地图片绝对路径
	 * @param displayName 展示用文件名
	 * @return img 元素 id（追加成功）；非图片/上传失败返回 {@code null}
	 */
	String appendCardImage(String cardId, String path, String displayName);

}