package com.yuemo.ai.chat.domain.model.channel.lark;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.port.channel.LarkTransport;

/**
 * 飞书卡片回复累加器（领域对象）。
 * <p>
 * 一个 turn 内的流式回复状态机：持有占位卡 {@code messageId} + 双区内容 + 节流时间戳。
 * </p>
 * <ul>
 * <li><b>过程区（{@link #appendProcess}）</b>：工具调用/权限询问等低频状态行（如「🔧 调用 Bash」「✅ Bash 完成」），
 * 追加一行即立即 patch 到折叠面板内元素（低频、无节流）。</li>
 * <li><b>正文区（{@link #appendAndMaybePatch}）</b>：Agent 流式回复文本，按节流间隔 patch 到正文元素，形成"打字机"效果。</li>
 * </ul>
 * <p>
 * 每个 (session, chatId) 回复对持有独立实例。
 * </p>
 * <p>
 * <b>职责边界</b>：本对象只承载内容聚合与节流/patch 的领域规则；节流阈值（{@code patchThrottleMillis}）由调用方按
 * 最新配置传入（配置热生效，不在此处持有配置源）。底层发送走 domain 端口 {@link LarkTransport}，本对象不感知飞书 SDK。
 * </p>
 * <p>
 * 生命周期：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["attach(messageId)"] --> B["appendAndMaybePatch(delta, throttle)"]
 *     B -->|"距上次 patch 超过阈值"| C["transport.patchText 正文区"]
 *     D["appendProcess(line)"] --> E["transport.patchProcess 过程区"]
 *     F["flush()"] --> G["有卡: 过程区/正文区各 patch 最终内容"]
 *     F -->|"无卡且内容非空"| H["transport.sendText 降级发送(拼接)"]
 * ```
 * @formatter:on
 */
public final class LarkReplyAggregator {

	/** 目标飞书会话 ID（无卡降级发送时使用）。 */
	private final String chatId;

	/** 飞书传输端口（domain 端口，出站发送）。 */
	private final LarkTransport transport;

	/** 占位卡消息 ID（transport.sendText 返回，供 patch 复用）；异常早退时可能为 null。 */
	private String messageId;

	/** 正文区已叠加文本（Agent 流式回复）。 */
	private final StringBuilder text = new StringBuilder();

	/** 上次正文 patch 时刻（nanoTime），初始 0 使首个 delta 立即 patch。 */
	private volatile long lastPatchAt = 0L;

	/** 过程区是否自上次 patch 后是否有新增内容（flush 避免重复 patch 相同内容）。 */
	private boolean processDirty = false;

	/** 过程区有序行：key 唯一（工具用 callId、纯文本用自增序号），value 为行内容；保持事件到达顺序。 */
	private final LinkedHashMap<String, ProcessLine> processLines = new LinkedHashMap<>();

	/** 纯文本行自增序号（保证 key 唯一且与插入顺序一致）。 */
	private long textLineSeq = 0L;

	/** 用户输入是否已补发到卡片独立元素（幂等 guard）。 */
	private boolean userInputPatched = false;

	/** 正文区是否有未同步的增量（节流窗口内追加的 delta，需 flush 补发）。 */
	private boolean textDirty = false;

	/** callId -> 权限按钮元素 id（appendPermissionButton 返回，供回调组件级更新定位）。 */
	private final Map<String, String> permissionElements = new LinkedHashMap<>();

	public LarkReplyAggregator(String chatId, LarkTransport transport) {
		this.chatId = chatId;
		this.transport = transport;
	}

	/** 已绑定的占位卡 messageId（可能为 null，异常早退时无卡）。 */
	public String messageId() {
		return messageId;
	}

	/** 正文区已聚合的完整文本（供 turn 结束时扫描本地文件/图片路径）。 */
	public String text() {
		return text.toString();
	}

	/** 绑定占位卡 messageId（由 {@link LarkTransport#sendText} 返回）。 */
	public void attach(String messageId) {
		this.messageId = messageId;
	}

	/**
	 * 登记已追加的权限按钮元素 id（权限询问事件时由应用层调用），供回调后组件级更新定位。
	 * @param callId 工具调用 id
	 * @param elementId 按钮元素 id（{@link LarkTransport#appendPermissionButton} 返回）
	 */
	public void recordPermissionButton(String callId, String elementId) {
		if (callId != null && elementId != null) {
			permissionElements.put(callId, elementId);
		}
	}

	/**
	 * 权限按钮回调：把该询问的按钮组件级更新为「已允许/已拒绝」静态文本。
	 * <p>
	 * 若组件级 update 不可用（{@link UnsupportedOperationException}），降级为过程区文本行（与既有纯文本追加同链路）。
	 * </p>
	 * @param callId 工具调用 id
	 * @param effect 权限决策（ALLOW/DENY；null 或 ASK 不处理）
	 */
	public void updatePermissionButton(String callId, PermissionEffect effect) {
		if (messageId == null || effect == null || effect == PermissionEffect.ASK) {
			return;
		}
		String elementId = permissionElements.get(callId);
		if (elementId == null) {
			return;
		}
		boolean allowed = effect == PermissionEffect.ALLOW;
		try {
			transport.updatePermissionButton(messageId, elementId, allowed);
		}
		catch (UnsupportedOperationException e) {
			appendProcess(allowed ? "✅ 已允许" : "❌ 已拒绝");
		}
	}

	/**
	 * 追加一行过程状态（委派行/权限提示行等非工具事件），立即 patch 到折叠面板过程区。
	 * <p>
	 * 过程行低频（每次工具开始/结束才一行），无需节流；无卡（异常早退）时仅累计，flush 降级发送时拼入正文。
	 * 与结构化工具行（{@link #appendProcessStart}/{@link #appendProcessEnd}）共用同一有序行列表，按事件到达顺序渲染。
	 * </p>
	 * @param line 过程状态行（不带换行）
	 */
	public void appendProcess(String line) {
		processLines.put(textLineKey(), new ProcessLine.Text(line));
		patchProcessOnce();
	}

	/** 纯文本行唯一 key（自增序号，保证插入顺序 = 渲染顺序）。 */
	private String textLineKey() {
		return "#text" + (textLineSeq++);
	}

	/**
	 * 过程区行值对象（封闭层级）：纯文本行或工具行。工具行 key 用 callId 区分同名工具，渲染显示工具名 + 状态。
	 */
	public sealed interface ProcessLine {

		/** 纯文本行（委派/权限提示/提问等），直接渲染。 */
		record Text(String content) implements ProcessLine {
		}

		/** 工具行：key = callId，状态 running/done/fail + 可选错误详情。 */
		record Tool(String tool, String state, String detail) implements ProcessLine {
		}

	}

	/** 用户输入回显块的引用前缀（markdown 引用样式，与标题状态卡设计一致）。 */
	private static final String USER_INPUT_QUOTE_PREFIX = "> 你：";

	/** 补发用户输入到卡片独立元素（幂等：仅一次），带引用前缀。 */
	public void attachUserInput(String userInput) {
		if (userInputPatched || userInput == null || userInput.isBlank()) {
			return;
		}
		if (messageId != null) {
			transport.patchUserInput(messageId, USER_INPUT_QUOTE_PREFIX + userInput);
			userInputPatched = true;
		}
	}

	/**
	 * 工具开始：登记运行中，patch 过程区。
	 * <p>
	 * key 用工具调用 id（{@code callId}）而非工具名，保证同名工具（如两次 websearch）各自成行、状态互不覆盖。
	 * </p>
	 * @param callId 工具调用 id（与 LLM tool_call.id 一致，同一 turn 内唯一）
	 * @param tool 工具名称（渲染显示）
	 */
	public void appendProcessStart(String callId, String tool) {
		processLines.put(callId, new ProcessLine.Tool(tool, "running", ""));
		patchProcessOnce();
	}

	/**
	 * 工具结束：success 翻 done，failed 翻 fail（带错误详情）。
	 * @param callId 工具调用 id（与 {@link #appendProcessStart} 一致）
	 * @param tool 工具名称（渲染显示）
	 * @param ok 是否成功
	 * @param detail 失败详情（可为空）
	 */
	public void appendProcessEnd(String callId, String tool, boolean ok, String detail) {
		processLines.put(callId, new ProcessLine.Tool(tool, ok ? "done" : "fail", detail));
		patchProcessOnce();
	}

	/** 渲染过程区：按事件到达顺序逐行渲染（纯文本行与工具行统一排序）。 */
	private String renderProcessComposite() {
		StringBuilder sb = new StringBuilder();
		for (ProcessLine line : processLines.values()) {
			sb.append(lineMarkdown(line)).append('\n');
		}
		return sb.toString();
	}

	private static String lineMarkdown(ProcessLine line) {
		return switch (line) {
			case ProcessLine.Text t -> t.content();
			case ProcessLine.Tool t -> switch (t.state()) {
				case "running" -> "⏳ " + t.tool() + " 运行中";
				case "done" -> "✅ " + t.tool() + " 完成";
				case "fail" ->
					"❌ " + t.tool() + " 失败" + (t.detail() == null || t.detail().isBlank() ? "" : "：" + t.detail());
				default -> t.tool();
			};
		};
	}

	/** patch 过程区（有卡即发，无卡仅置 dirty 待 flush）。 */
	private void patchProcessOnce() {
		if (messageId != null) {
			transport.patchProcess(messageId, renderProcessComposite());
			processDirty = false;
		}
		else {
			processDirty = true;
		}
	}

	/**
	 * 追加正文增量，距上次 patch 超过节流间隔则发一次 patch。
	 * @param delta 流式文本增量
	 * @param throttleMillis 节流阈值（毫秒，调用方按最新配置传入）
	 */
	public void appendAndMaybePatch(String delta, long throttleMillis) {
		text.append(delta);
		long now = System.nanoTime();
		if (messageId != null && Duration.ofNanos(now - lastPatchAt).toMillis() >= throttleMillis) {
			transport.patchText(messageId, text.toString());
			lastPatchAt = now;
			textDirty = false;
		}
		else {
			textDirty = true;
		}
	}

	/**
	 * 强制冲刷最终内容；尚无消息卡（异常早退）时降级为直接发送文本。
	 * <p>
	 * 有卡时仅补发有未同步内容的区：过程区 {@link #processDirty} 为真、正文区 {@link #textDirty} 为真（节流窗口内的增量）才各自
	 * patch 一次，已同步的区跳过，避免重复 patch 相同内容。
	 * </p>
	 */
	public void flush() {
		if (messageId != null) {
			if (processDirty) {
				transport.patchProcess(messageId, renderProcessComposite());
				processDirty = false;
			}
			if (textDirty) {
				transport.patchText(messageId, text.toString());
				textDirty = false;
			}
		}
		else {
			String combined = renderProcessComposite() + text.toString();
			if (!combined.isBlank()) {
				transport.sendText(chatId, combined);
			}
		}
	}

}
