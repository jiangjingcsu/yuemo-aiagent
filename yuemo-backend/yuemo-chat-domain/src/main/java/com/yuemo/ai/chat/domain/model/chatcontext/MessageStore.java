package com.yuemo.ai.chat.domain.model.chatcontext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import com.yuemo.ai.chat.domain.constants.CompactionConstants;
import com.yuemo.ai.chat.domain.enums.ChatMessageRole;
import com.yuemo.ai.chat.domain.enums.InputMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.yuemo.ai.chat.domain.model.capability.skill.ReferenceMarker;
import com.yuemo.ai.chat.domain.model.session.event.CompactionEnded;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.Prompted;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningEnded;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.TextEnded;
import com.yuemo.ai.chat.domain.model.session.event.ToolBudgetSeen;
import com.yuemo.ai.chat.domain.model.session.event.ToolFailed;
import com.yuemo.ai.chat.domain.model.session.event.ToolResult;
import com.yuemo.ai.chat.domain.model.session.event.ToolStarted;
import com.yuemo.ai.chat.domain.model.session.event.ToolSuccess;
import com.yuemo.ai.chat.domain.model.session.event.ToolResultsBudgeted;
import com.yuemo.ai.chat.domain.model.session.event.ToolOutputsCleared;
import com.yuemo.ai.chat.domain.model.session.event.TurnEnded;
import com.yuemo.ai.chat.domain.model.session.event.TurnFailed;
import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

/**
 * LLM 视图消息容器 —— ChatContext 5 个内部组件之一（核心组件）。
 * <p>
 * <b>职责</b>：持有 {@link ChatContextMessage} 列表（LLM 视图），通过事件流同步更新。
 * </p>
 * <p>
 * <b>角色定位</b>：
 * </p>
 * <ul>
 * <li><b>SSOT</b>：发给 LLM 的消息唯一来源，doBeforeStream 时直接读，无转换开销</li>
 * <li><b>step 级粒度</b>：与 SessionProjector 的 turn 级粒度不同，每个事件直接转换为对应的 ChatContextMessage</li>
 * <li><b>append-only</b>：除了压缩时 replaceByCompaction，其他时候只追加</li>
 * <li><b>K-V cache 优化顺序</b>：内部保证 messages 顺序为 [CompactionMessage, recent(旧→新), 当前turn消息]</li>
 * </ul>
 * <p>
 * <b>事件处理规则</b>（与 SessionProjector 的前端视图不同）：
 * </p>
 * <ul>
 * <li>Prompted → append UserMessage（统一 {@code <user_input>} 标签包装 + system-reminder 条目： skill
 * 使用通用提醒（每条必有）、引用技能详情（逐技能一条）、语音转写/口语化提醒（仅 voice））</li>
 * <li>TextEnded → append assistant(text)（消费本 step 暂存的推理并关联 reasoning）</li>
 * <li>ReasoningEnded → append assistant(reasoning)</li>
 * <li>ToolStarted → append assistant(toolCalls)</li>
 * <li>ToolSuccess → append tool(toolResponses)</li>
 * <li>ToolFailed → append tool(toolResponses, error)</li>
 * <li>CompactionEnded → <b>跳过</b>（由 CompactionEngine 直接调用 replaceByCompaction 处理）</li>
 * <li>TurnEnded → 忽略（endReason 是前端 AssistantMessage 的标记字段，LLM 视图不携带）</li>
 * <li>TurnFailed → 忽略（LLM 视图按事件投影，空 turn 不产生消息；turn 失败前已生成的内容保留）</li>
 * <li>AudioEnded/AudioFailed → 忽略（音频由独立音频事件流驱动，LLM 不需要音频内容块）</li>
 * <li>其他事件（TurnStarted/StepStarted/StepEnded 等）→ 忽略（turn/step 聚合是前端视图的职责）</li>
 * </ul>
 * <p>
 * <b>线程安全</b>：{@link ReentrantLock} 保护，因为 messages() 可能被 HTTP 线程读，applyEvents 被 EventBus 同步通知调用。
 * </p>
 * <p>
 * 选 {@link ReentrantLock} 而非 {@code synchronized}：本组件作为 EventBus 同步订阅者运行在 chat-stream
 * 虚拟线程上；{@code synchronized} 在持锁阻塞时会 <b>pin</b> 虚拟线程到载体线程，{@link ReentrantLock} 不触发 pinning。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant EB as EventBus
 *     participant MS as MessageStore
 *
 *     Note over MS: session 创建时
 *     MS->>MS: initializeWithCompaction(lastCompactionEnded)
 *
 *     Note over EB,MS: 运行时（同步通知）
 *     EB->>MS: applyEvents(durableEnvelopes)
 *     MS->>MS: 遍历事件 → append ChatContextMessage
 *     Note over MS: CompactionEnded 跳过
 *
 *     Note over MS: 压缩时（CompactionEngine 直接调用）
 *     MS->>MS: replaceByCompaction(compactionId, summary, recent)
 *     Note over MS: messages 替换为 [compaction, recent...]
 *
 *     Note over MS: doBeforeStream 时
 *     MS-->>Advisor: messages() 不可变副本
 * ```
 * @formatter:on
 */
final class MessageStore {

	/** 日志记录器（domain 层零 Lombok 依赖，使用 SLF4J 门面） */
	private static final Logger log = LoggerFactory.getLogger(MessageStore.class);

	/**
	 * 用户输入消息的统一 LLM 视图包装模板（对齐 TRAE / Claude Code 的消息级标签机制）。
	 * <p>
	 * <b>所有用户输入（打字/语音/子 Agent task）统一包裹 {@code <user_input>} 标签</b>：前沿模型对该格式有强训练先验，
	 * 能精准区分「标签内=用户原话」与「标签外=系统注入上下文」。本项目 rules/环境段/skill 提示均以 user
	 * 角色注入但不带标签，包装后与真实用户输入形成明确的结构对称——skill 注入提示不再可能与用户指令混淆。
	 * </p>
	 * <p>
	 * ponytail: 天花板——用户消息字面含 {@code </user_input>} 时包装会被顶穿（对抗性注入场景）， TRAE
	 * 同样不处理，接受；如需防护可在包装前转义该字面量。
	 * </p>
	 */
	private static final String USER_INPUT_TEMPLATE = """
			<user_input>
			%s
			</user_input>""";

	/**
	 * system-reminder 注入块模板（对齐 TRAE / Claude Code 的消息级注入机制）。
	 * <p>
	 * 每条用户消息后恒定跟随一个 reminder 块（结构稳定利于前缀缓存），块内条目按条件组装（见 {@link #buildPromptText}）。
	 * </p>
	 */
	private static final String SYSTEM_REMINDER_TEMPLATE = "\n\n<system-reminder>\n%s\n</system-reminder>";

	/**
	 * skill 使用通用提醒（每条消息必注入，对齐 TRAE 每条消息携带 skill-first 引导的设计）。
	 */
	private static final String SKILL_GENERAL_REMINDER = "- 开始任何任务前，先查看当前可用的 Skill 工具及其描述；若用户需求与某个技能匹配，优先调用该技能完成，而不是自行重复实现其功能";

	/**
	 * 语音转写容错提醒（仅 {@link InputMode#VOICE} 注入）。
	 */
	private static final String VOICE_TRANSCRIBE_REMINDER = "- 此消息由语音输入转写而来，可能包含同音字、错别字或标点缺失，请结合上下文理解用户意图";

	/**
	 * 语音口语化回复提醒（仅 {@link InputMode#VOICE} 注入）。
	 */
	private static final String VOICE_STYLE_REMINDER = "- 用户正处于语音对话场景，你的回复大概率会被语音合成朗读：请用口语化的自然短句回复，避免代码块、表格、长列表、公式等不适合朗读的内容";

	/**
	 * 组装用户消息的 LLM 视图文本。
	 * <p>
	 * 布局（存储与 LLM 视图分离：{@code Prompted.prompt} 永远存原文）：
	 * </p>
	 * <pre>{@code
	 * <user_input>
	 * [技能: xxx] 用户原话（skill 标记替换为短引用，标签内保持用户原话语义）
	 * </user_input>
	 *
	 * <system-reminder>
	 * - 语音转写容错（仅 voice）
	 * - 语音口语化回复（仅 voice）
	 * - skill 使用通用提醒（每条必有）
	 * - 用户引用了技能「xxx」：描述。请使用该技能处理本次请求（仅引用时，逐技能一条）
	 * </system-reminder>
	 * }</pre>
	 * <p>
	 * 条目顺序：消息来源属性（语音）在前——先理解输入，再执行任务指引（skill）。
	 * </p>
	 * @param prompted 用户输入事件
	 * @return 组装后的 LLM 视图文本
	 */
	private static String buildPromptText(Prompted prompted) {
		// user_input 内：skill 标记 → 短引用（完整描述移入 reminder，不污染用户原话区）
		String inner = ReferenceMarker.replaceAll(prompted.prompt(), prompted.skillDescriptions());
		StringBuilder sb = new StringBuilder(USER_INPUT_TEMPLATE.formatted(inner));
		// reminder 条目组装（按条件）
		List<String> items = new ArrayList<>();
		if (prompted.inputMode() == InputMode.VOICE) {
			items.add(VOICE_TRANSCRIBE_REMINDER);
			items.add(VOICE_STYLE_REMINDER);
		}
		items.add(SKILL_GENERAL_REMINDER);
		for (var entry : prompted.skillDescriptions().entrySet()) {
			items.add("- 用户引用了技能「" + entry.getKey() + "」：" + entry.getValue() + "。请使用该技能处理本次请求");
		}
		sb.append(SYSTEM_REMINDER_TEMPLATE.formatted(String.join("\n", items)));
		return sb.toString();
	}

	/**
	 * 互斥锁。
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：详见类注释。
	 * </p>
	 */
	private final ReentrantLock lock = new ReentrantLock();

	/**
	 * LLM 视图消息（按 K-V cache 优化顺序维护：CompactionMessage 在前，recent 在后）
	 */
	private final List<ChatContextMessage> messages = new ArrayList<>();

	/**
	 * 工具入参序列化器（Map → JSON 字符串）。
	 * <p>
	 * 由 infra 层在创建 ChatContext 时注入（如 {@code mapper::writeValueAsString} 的 lambda）。 domain
	 * 层不依赖 Jackson，通过函数式接口注入避免框架耦合。
	 * </p>
	 * <p>
	 * 序列化失败时由序列化器实现自行降级（如返回 {@code "{}"}），避免阻塞事件处理。
	 * </p>
	 */
	private final Function<Map<String, Object>, String> inputSerializer;

	/**
	 * 工具结构化数据序列化器（Object → JSON 字符串）。
	 * <p>
	 * 用于 LLM 上下文重建：当 ToolSuccess.result.content 为空时，把 structured 序列化为 JSON 文本喂给 LLM （对齐
	 * opencode tool-output-store.ts:142-147）。 domain 层不依赖 Jackson，由 infra 层注入。
	 * </p>
	 */
	private final Function<Object, String> structuredSerializer;

	/**
	 * callId → toolName 映射。
	 * <p>
	 * ToolStarted 事件携带真工具名，ToolSuccess/ToolFailed 不带工具名只有 callId。 维护此映射，让 Tool 响应消息的
	 * {@link ChatContextMessage.ToolResponseRef#name()} 字段填真工具名（而不是 callId 占位），
	 * 供前端上下文面板显示 "工具响应: bash" 而非 "工具响应: call_xxx"。
	 * </p>
	 * <p>
	 * 生命周期：applyEvents 内增量维护，replaceByCompaction 时清空（压缩后历史 callId 不再被引用）。 内存占用与未完成 turn
	 * 的工具调用数成正比，可忽略。
	 * </p>
	 */
	private final Map<ToolCallId, String> callIdToToolName = new HashMap<>();

	/**
	 * stepId → 该 step 的推理内容（{@link ReasoningEnded#text()}）与 metadata key
	 * （{@link ReasoningEnded#reasoningKey()}）暂存缓存。
	 * <p>
	 * {@code ReasoningEnded} 事件在 {@code TextEnded}/{@code ToolStarted}
	 * 之前到达（模型先思考再输出正文/决定调用工具）， 由于三者各自独立投影，此处先暂存推理内容与其 key，供
	 * {@link #appendAssistantToolCalls}（创建/合并 assistant toolCalls 消息）与 {@code TextEnded}
	 * 分支（创建 assistant 正文消息）通过 {@link ChatContextMessage#withReasoning} 关联到消息上，用于按模型配置回传给
	 * LLM（如 DeepSeek/Kimi 思考模式下工具调用轮次必须回传 reasoning_content）。key 保证回传时与解析 key 一致（不硬编码）。
	 * </p>
	 * <p>
	 * 消费即移除：首次消费该 step 的暂存推理（TextEnded 或首个 ToolStarted 创建 assistant 消息）后即从缓存移除 （reasoning
	 * 已固化到消息，同一 step 后续 ToolStarted 走合并分支时从消息自身读 {@code reasoning()}，不依赖缓存）。
	 * </p>
	 */
	private final Map<String, PendingReasoning> stepReasoning = new HashMap<>();

	/**
	 * 暂存中的推理内容（{@code ReasoningEnded} → 关联到 assistant toolCalls 消息的中间态）。
	 *
	 * @param key 推理内容对应的 metadata key（可为 null，老数据场景）
	 * @param content 推理内容
	 */
	public record PendingReasoning(String key, String content) {
	}

	/**
	 * 构造器。
	 * @param inputSerializer 工具入参序列化器（Map → JSON 字符串），不能为 null
	 * @param structuredSerializer 工具结构化数据序列化器（Object → JSON 字符串），不能为 null
	 */
	public MessageStore(Function<Map<String, Object>, String> inputSerializer,
			Function<Object, String> structuredSerializer) {
		if (inputSerializer == null) {
			throw new IllegalArgumentException("工具入参序列化器不能为空");
		}
		if (structuredSerializer == null) {
			throw new IllegalArgumentException("结构化数据序列化器不能为空");
		}
		this.inputSerializer = inputSerializer;
		this.structuredSerializer = structuredSerializer;
	}

	/**
	 * 从最后一条 CompactionEnded 重建 LLM 视图压缩基线。
	 * <p>
	 * 在历史事件回放时调用：找到最后一条 CompactionEnded，将其作为压缩消息基线注入 messages。 之后由 {@link #applyEvents}
	 * 回放该 CompactionEnded 之后的事件。
	 * </p>
	 * <p>
	 * 不处理 recent 消息——recent 是 CompactionEnded 之前已存在的消息，已被压缩内核替换为 CompactionMessage +
	 * recent（如果存在）。重启场景下 recent 不再回放（避免重复），只保留 CompactionMessage 摘要即可。
	 * <p>
	 * 与 {@link #replaceByCompaction} 保持一致：摘要文本统一加
	 * {@link CompactionConstants#COMPACTION_PREFIX} 前缀，确保重启后 LLM 视图与运行时完全一致。
	 * </p>
	 * @param lastCompaction 最后一条 CompactionEnded 事件，不能为 null
	 */
	public void initializeWithCompaction(CompactionEnded lastCompaction) {
		lock.lock();
		try {
			if (lastCompaction == null) {
				throw new IllegalArgumentException("最后一条 CompactionEnded 不能为空");
			}
			messages.clear();
			callIdToToolName.clear();
			stepReasoning.clear();
			// 注入压缩消息作为 LLM 视图基线（加前缀，与 replaceByCompaction 对齐）
			String summary = lastCompaction.text();
			if (summary != null && !summary.isBlank()) {
				messages.add(ChatContextMessage.compaction(lastCompaction.compactionId().value(),
						CompactionConstants.COMPACTION_PREFIX + summary));
			}
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 增量处理事件（运行时由 EventBus 同步通知驱动）。
	 * <p>
	 * 遍历事件，按事件类型 append 对应的 ChatContextMessage。CompactionEnded 事件跳过 —— 由 CompactionEngine
	 * 直接调用 {@link #replaceByCompaction} 处理压缩重组。
	 * </p>
	 * <p>
	 * 设计要点：每个事件独立转换为消息，不做 turn 聚合（turn 聚合是 SessionProjector 前端视图的职责）。
	 * </p>
	 * @param envelopes 本次发布的 durable 事件列表
	 */
	public void applyEvents(List<EventEnvelope> envelopes) {
		lock.lock();
		try {
			if (envelopes == null || envelopes.isEmpty()) {
				return;
			}
			for (EventEnvelope envelope : envelopes) {
				SessionEvent event = envelope.data();
				switch (event) {
					case Prompted p -> {
						// 组装 LLM 视图：<user_input> 包装 + system-reminder（skill
						// 指引/引用技能详情/语音提醒）
						// 前端看到的是 Prompted.prompt 原文（含 skill 标记，由 MessageItem 解析渲染为 chip）
						String text = buildPromptText(p);
						// media 透传：把 Prompted 携带的图片附件恢复到 ChatContextMessage，供下游
						// ChatContextMessageConverter 转为 Spring AI Media 传给 LLM
						// withSourceEventSeq：记录产生此消息的 durable 事件 seq（供压缩构建 tailStartSeq）
						messages.add(ChatContextMessage.user(p.promptMessageId().value(), text, p.media())
							.withSourceEventSeq(envelope.seq()));
					}
					case TextEnded t -> {
						// ponytail: 跳过纯空白 text（如 Agnes/DeepSeek 在工具调用前输出的 "\n\n" 段落分隔符）。
						// ChatResponseProcessor 在 chunk 级不过滤（避免破坏 markdown 段落分隔），由本层兜底过滤。
						// 前端流式 UI 走 TextDelta 路径，不受此过滤影响。
						if (!t.text().isBlank()) {
							// 消费本 step 暂存的推理（ReasoningEnded 产生）：正文消息同样需携带
							// reasoning_content，满足 DeepSeek/Kimi 思考模式下工具调用段所有 assistant
							// 消息（含纯正文收尾）完整回传的要求。
							PendingReasoning pending = stepReasoning.remove(t.stepId().value());
							// withSourceEventSeq：记录产生此消息的 durable 事件 seq
							ChatContextMessage msg = ChatContextMessage.assistant(t.stepId().value(), t.text())
								.withSourceEventSeq(envelope.seq());
							if (pending != null) {
								msg = msg.withReasoning(pending.key(), pending.content());
							}
							messages.add(msg);
						}
					}
					// reasoning 处理说明：推理内容本身不构成独立的 assistant 正文消息（前端展示层由
					// ReasoningBlock.vue 单独渲染，MessageStore 不为其投影独立消息），但需按 step 暂存起来，
					// 供同一 step 的 TextEnded（正文消息）与 ToolStarted（toolCalls 消息）创建/合并
					// assistant
					// 消息时关联（注入 reasoning 字段，见 #withReasoning）。是否回传给 LLM 由下游
					// ChatContextMessageConverter 按模型配置 gate 决定：DeepSeek/Kimi 思考模式下工具调用轮次
					// 必须回传 reasoning_content（否则报 400），OpenAI/Qwen 等模型回传推理内容属于噪音应保持关闭。
					case ReasoningEnded r -> {
						stepReasoning.put(r.stepId().value(), new PendingReasoning(r.reasoningKey(), r.text()));
					}
					case ToolStarted ts -> {
						callIdToToolName.put(ts.callId(), ts.tool());
						appendAssistantToolCalls(ts, envelope.seq());
					}
					case ToolSuccess tsc -> {
						String toolName = resolveToolName(tsc.callId());
						String responseData = extractToolSuccessResult(tsc.result());
						appendToolResponse(tsc.callId().value(), toolName, responseData, envelope.seq());
					}
					case ToolFailed tfl -> {
						String toolName = resolveToolName(tfl.callId());
						String responseData = extractToolFailedResult(tfl.error());
						appendToolResponse(tfl.callId().value(), toolName, responseData, envelope.seq());
					}
					case ToolResultsBudgeted trb -> {
						// 回放 Layer 0 预算裁剪：把 callId→preview 映射应用到已投影的 tool 消息
						// （seg 与运行时 markToolResultsBudgeted 完全一致），保证重启后 LLM 视图与运行时一致。
						// 事件顺序天然在对应 ToolSuccess 之后（Layer 0 是上一步工具完成后、下一步 doBeforeStream
						// 才执行），
						// 故此处 apply 时对应 tool 消息已存在。
						markToolResultsBudgeted(trb.callIdToPreview(), trb.timestamp().toEpochMilli());
					}
					case ToolBudgetSeen tbs -> {
						// 回放 Layer 0 定稿冻结：把 callId 集合应用到已投影的 tool 消息（设置 budgetSeenAt），
						// 与运行时 markBudgetSeen 完全一致，保证重启后 LLM 视图与运行时一致。
						// 被预算裁剪的结果已由 ToolResultsBudgeted 回放同时设置 budgetSeenAt，此处跳过。
						markBudgetSeen(tbs.callIds(), tbs.timestamp().toEpochMilli());
					}
					case ToolOutputsCleared toc -> {
						// 回放 Layer 1 微压缩清理：把 callId 集合应用到已投影的 tool 消息（设置 clearedAt），
						// 与运行时 markToolOutputsCleared 完全一致，保证重启后 LLM 视图与运行时一致
						// （被清理的旧工具输出以占位符文本继续存在，而非恢复完整内容）。
						markToolOutputsCleared(toc.callIds(), toc.timestamp().toEpochMilli());
					}
					case TurnEnded te -> {
						// LLM 视图无需处理：endReason 是前端 AssistantMessage
						// 的标记字段
						// （见设计文档 12.3），ChatContextMessage 不携带这些字段。LLM 只需看到已生成的
						// 文本/工具内容（已由 TextEnded/ToolStarted 投影），turn 终结原因不影响 LLM 上下文。
					}
					case TurnFailed tf -> {
						// LLM 视图无需处理：MessageStore 按事件投影而非按 turn 聚合——空 turn 不会产生任何
						// 消息（TextEnded 仅在非 blank 时追加，ToolStarted 总携带 toolCalls），故无需"移除
						// 空消息"。turn 失败前已投影的内容（部分文本/工具调用）应保留，让 LLM 知道之前的对话。
					}
					default -> {
						// 不进入 LLM 视图的事件：
						// - AudioStarted/AudioDelta/AudioEnded/AudioFailed：音频由独立音频事件流
						// 驱动（前端播放），LLM 不需要音频内容块
						// - TurnStarted/StepStarted/StepEnded/CompactionStarted
						// 等：turn/step 聚合是前端视图职责
					}
				}
			}
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 压缩后重组 messages（由 CompactionEngine 直接调用）。
	 * <p>
	 * 替换式压缩：清除现有 messages，按 K-V cache 优化顺序重建：
	 * </p>
	 * <ol>
	 * <li>新 CompactionMessage（历史摘要）</li>
	 * <li>保留的近端 N 条消息（按 result.recentMessages 顺序，旧→新）</li>
	 * </ol>
	 * <p>
	 * 注意：system 段由 SystemPromptStore 管理，不在 messages 中。
	 * </p>
	 * @param compactionId 新压缩消息的 ID
	 * @param summary 压缩后的完整摘要文本
	 * @param recentMessages 保留的近端消息列表
	 */
	public void replaceByCompaction(CompactionId compactionId, String summary,
			List<ChatContextMessage> recentMessages) {
		lock.lock();
		try {
			List<ChatContextMessage> compacted = new ArrayList<>();
			// 1. 新压缩消息
			if (summary != null && !summary.isBlank()) {
				compacted.add(ChatContextMessage.compaction(compactionId.value(),
						CompactionConstants.COMPACTION_PREFIX + summary));
			}
			// 2. 保留的近端 N 条消息（按时间顺序，旧→新）
			if (recentMessages != null) {
				compacted.addAll(recentMessages);
			}
			// 3. 替换 messages
			messages.clear();
			messages.addAll(compacted);
			// 压缩后历史 callId 不再被引用，清空映射避免内存泄漏
			callIdToToolName.clear();
			// 压缩后历史 step 的推理暂存不再被引用，一并清空
			stepReasoning.clear();
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 返回当前 LLM 视图消息的不可变副本。
	 * <p>
	 * 每次调用创建新列表，开销 O(n)，适合 doBeforeStream 重建 instructions 的场景。 无缓存——保证读取的是最新状态。
	 * </p>
	 * <p>
	 * <b>悬空 tool call 读时修复（取消场景）</b>：用户取消时 ToolStarted 已投影 assistant toolCalls，
	 * 终端事件（ToolSuccess/ToolFailed）因 turn 已终结被编排层防护跳过，产生悬空配对。OpenAI/Anthropic 协议要求
	 * tool_calls 后必须跟配对的 tool 响应，否则下一轮 LLM 请求 400。本方法在读路径为悬空 callId 合成「已取消」tool 响应（对齐
	 * claude-code 取消时合成 tool_result 的语义），不修改内部 messages 状态（幂等、无事件污染）。
	 * </p>
	 * @return 不可变视图（含悬空修复）
	 */
	public List<ChatContextMessage> messages() {
		lock.lock();
		try {
			return repairDanglingToolCalls(messages);
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 标记指定 callId 的 tool 消息为已清理（设置 clearedAt 字段）。
	 * <p>
	 * 供 Microcompact（Layer 1 规则裁剪）和独立 prune 机制调用。清理后消息的 clearedAt 字段非 null，
	 * {@code ChatContextMessageConverter} 转换时检测到此字段后输出占位符文本「[已清理的旧工具结果]」， 减少 LLM 上下文占用。
	 * </p>
	 * <p>
	 * 仅处理 role=TOOL 且 messageId 在 callIds 集合内且 clearedAt 为 null 的消息（避免重复清理）。
	 * 已清理的消息跳过，保持幂等。
	 * </p>
	 * @param callIds 待清理的 callId 集合（tool 消息的 messageId 即为 callId）
	 * @param clearedAt 清理时间戳（epoch millis）
	 */
	public void markToolOutputsCleared(Set<String> callIds, long clearedAt) {
		if (callIds == null || callIds.isEmpty()) {
			return;
		}
		lock.lock();
		try {
			for (int i = 0; i < messages.size(); i++) {
				ChatContextMessage msg = messages.get(i);
				if (msg.role() == ChatMessageRole.TOOL && callIds.contains(msg.messageId())
						&& msg.clearedAt() == null) {
					messages.set(i, msg.withClearedAt(clearedAt));
				}
			}
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 标记指定 callId 的 tool 消息为已预算裁剪（替换 toolResponses 的 responseData 为 preview，设置
	 * budgetReplacedAt）。
	 * <p>
	 * 供 ToolResultBudget（Layer 0 per-turn 聚合预算裁剪）调用。裁剪后 tool 消息的 responseData 被替换为
	 * preview（文件路径+双端预览），完整内容已落盘到 ToolOutputStore 目录。 LLM 可通过 preview 中的文件路径用 Read
	 * 工具恢复完整内容。
	 * </p>
	 * <p>
	 * 仅处理 role=TOOL 且 messageId 在映射内且 budgetReplacedAt 为 null 且 clearedAt 为 null
	 * 的消息（避免重复处理 和与 microcompact 清理冲突）。已处理的消息跳过，保持幂等。
	 * </p>
	 * @param callIdToPreview callId → preview 文本的映射（tool 消息的 messageId 即为 callId）
	 * @param budgetReplacedAt 预算裁剪时间戳（epoch millis）
	 */
	public void markToolResultsBudgeted(Map<String, String> callIdToPreview, long budgetReplacedAt) {
		if (callIdToPreview == null || callIdToPreview.isEmpty()) {
			return;
		}
		lock.lock();
		try {
			for (int i = 0; i < messages.size(); i++) {
				ChatContextMessage msg = messages.get(i);
				if (msg.role() == ChatMessageRole.TOOL && callIdToPreview.containsKey(msg.messageId())
						&& msg.budgetReplacedAt() == null && msg.clearedAt() == null) {
					String preview = callIdToPreview.get(msg.messageId());
					List<ChatContextMessage.ToolResponseRef> newResponses = new ArrayList<>();
					for (ChatContextMessage.ToolResponseRef ref : msg.toolResponses()) {
						newResponses.add(new ChatContextMessage.ToolResponseRef(ref.id(), ref.name(), preview));
					}
					messages.set(i, msg.withBudgetReplaced(newResponses, budgetReplacedAt));
				}
			}
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 标记指定 callId 的 tool 消息为已定稿（设置 budgetSeenAt 字段，seenIds 冻结）。
	 * <p>
	 * 供 ToolResultBudget（Layer 0）调用：本次预算检查的所有 fresh 结果无论是否被裁剪都标记 budgetSeenAt，
	 * 已定稿的结果后续不再进入预算裁剪（避免已发送过的结果被二次改写破坏前缀缓存，对齐 Claude Code
	 * ContentReplacementState.seenIds）。
	 * </p>
	 * <p>
	 * 仅处理 role=TOOL 且 messageId 在 callIds 集合内且 budgetSeenAt 为 null 且 clearedAt 为 null
	 * 的消息（避免重复定稿和与 microcompact 清理冲突）。被预算裁剪（budgetReplacedAt 非 null）的结果 已由
	 * {@link #markToolResultsBudgeted} 同时设置 budgetSeenAt，此处跳过。
	 * </p>
	 * @param callIds 待定稿的 callId 集合（tool 消息的 messageId 即为 callId）
	 * @param seenAt 定稿时间戳（epoch millis）
	 */
	public void markBudgetSeen(Set<String> callIds, long seenAt) {
		if (callIds == null || callIds.isEmpty()) {
			return;
		}
		lock.lock();
		try {
			for (int i = 0; i < messages.size(); i++) {
				ChatContextMessage msg = messages.get(i);
				if (msg.role() == ChatMessageRole.TOOL && callIds.contains(msg.messageId())
						&& msg.budgetSeenAt() == null && msg.clearedAt() == null) {
					messages.set(i, msg.withBudgetSeen(seenAt));
				}
			}
		}
		finally {
			lock.unlock();
		}
	}

	// ============ 私有方法 ============

	/**
	 * 追加 assistant 工具调用（同 stepId 合并到一条消息）。
	 * <p>
	 * 合并规则：若 messages 末尾已是同 stepId 的 assistant 消息（无论是否已含 toolCalls）， 则把新 toolCall 追加到该消息的
	 * toolCalls 列表（用 {@link ChatContextMessage#withToolCalls} 替换末尾消息）； 否则新增一条 content=""
	 * + toolCalls 的 assistant 消息。
	 * </p>
	 * <p>
	 * 这样同一 step 内的 TextEnded（text）和多个 ToolStarted（toolCalls）会被合并为一条 assistant 消息， 符合
	 * OpenAI/Anthropic 协议（content 与 tool_calls 应在同一条 assistant 消息里）。 事件流时序保证同 step
	 * 的事件是连续到达 的（TextEnded → ToolStarted×N → ToolSuccess/ToolFailed×N → StepEnded），不会与其他
	 * step 的事件交错，故按末尾消息判断 stepId 是安全的。
	 * </p>
	 * <p>
	 * ToolStarted.input 是 Map<String,Object>，需要序列化为 JSON 字符串作为 ToolCallRef.arguments。
	 * </p>
	 */
	private void appendAssistantToolCalls(ToolStarted ts, long eventSeq) {
		String arguments = serializeToolInput(ts.input());
		ChatContextMessage.ToolCallRef toolCall = new ChatContextMessage.ToolCallRef(ts.callId().value(), ts.tool(),
				arguments);
		// 取出本 step 临时暂存的推理内容（ReasoningEnded 事件产生），关联到 assistant toolCalls 消息，
		// 供下游按模型配置 gate 决定是否回传给 LLM。无推理时 null，消息 reasoning 恒为 null。
		PendingReasoning pending = stepReasoning.get(ts.stepId().value());

		int lastIdx = messages.size() - 1;
		if (lastIdx >= 0) {
			ChatContextMessage last = messages.get(lastIdx);
			// 末尾已是同 stepId 的 assistant 消息（含 TextEnded 投影的纯 text 消息，或前一个 ToolStarted
			// 投影的消息）
			if (last.role() == ChatMessageRole.ASSISTANT && ts.stepId().value().equals(last.messageId())) {
				List<ChatContextMessage.ToolCallRef> merged = new ArrayList<>(
						last.toolCalls() != null ? last.toolCalls() : List.of());
				merged.add(toolCall);
				// withToolCalls 已保留 sourceEventSeq（Task 1），合并时无需重复设置；
				// 末尾消息可能为 TextEnded 投影（reasoning=null），若缓存有本 step 推理则补上
				ChatContextMessage mergedMsg = last.withToolCalls(merged);
				if (pending != null && mergedMsg.reasoning() == null) {
					mergedMsg = mergedMsg.withReasoning(pending.key(), pending.content());
				}
				messages.set(lastIdx, mergedMsg);
				if (pending != null) {
					// reasoning 已固化到消息，移除缓存（同一 step 后续 ToolStarted 走合并分支从消息自身取）
					stepReasoning.remove(ts.stepId().value());
				}
				return;
			}
		}
		// 末尾不是同 stepId 的 assistant 消息（如 step 首个事件就是 ToolStarted，无前置 TextEnded），新增一条
		// withSourceEventSeq：首次创建该 assistant 消息时记录产生它的 durable 事件 seq
		ChatContextMessage newMsg = ChatContextMessage.assistant(ts.stepId().value(), "", List.of(toolCall))
			.withSourceEventSeq(eventSeq);
		if (pending != null) {
			newMsg = newMsg.withReasoning(pending.key(), pending.content());
			stepReasoning.remove(ts.stepId().value());
		}
		messages.add(newMsg);
	}

	/**
	 * 追加 tool 响应消息。
	 * <p>
	 * messageId 使用 callId（与 appendAssistantToolCalls 配对，保持 Spring AI 工具调用历史的一致性）。
	 * </p>
	 * <p>
	 * ponytail: messageId 字段在 ChatContextMessage 中用于压缩落盘 recent 引用。tool 消息的 messageId 取
	 * callId 而非 stepId， 因为同一 assistant 消息可能含多个工具调用，每个工具调用对应一条 tool 消息， 使用 callId
	 * 作为唯一标识更准确。
	 * </p>
	 */
	private void appendToolResponse(String callId, String toolName, String responseData, long eventSeq) {
		ChatContextMessage.ToolResponseRef response = new ChatContextMessage.ToolResponseRef(callId, toolName,
				responseData);
		// withSourceEventSeq：记录产生此 tool 消息的 durable 事件 seq
		messages.add(ChatContextMessage.tool(callId, List.of(response)).withSourceEventSeq(eventSeq));
	}

	/**
	 * 读路径合成悬空 tool call 的取消响应（对齐 claude-code 取消时合成 tool_result，保证消息序列闭合）。
	 * <p>
	 * 悬空定义：assistant 消息 toolCalls 中的 callId 在全部 tool 消息的响应中找不到配对。正常事件流 （ToolStarted×N ->
	 * 终端事件×N 连续到达）不会产生悬空，仅取消/异常终结会。两遍扫描：先收集已应答 callId 集合，再在 assistant
	 * 消息后插入合成响应。无悬空时原样返回（零拷贝差异路径）。
	 * </p>
	 */
	private List<ChatContextMessage> repairDanglingToolCalls(List<ChatContextMessage> source) {
		// 第一遍：收集已应答的 callId（tool 消息的 responses）
		Set<String> responded = new HashSet<>();
		for (ChatContextMessage msg : source) {
			if (msg.role() == ChatMessageRole.TOOL && msg.toolResponses() != null) {
				for (ChatContextMessage.ToolResponseRef resp : msg.toolResponses()) {
					responded.add(resp.id());
				}
			}
		}
		// 快速判定是否存在悬空（无悬空走原路径，避免每次读都建新列表）
		boolean hasDangling = false;
		outer: for (ChatContextMessage msg : source) {
			if (msg.role() == ChatMessageRole.ASSISTANT && msg.toolCalls() != null) {
				for (ChatContextMessage.ToolCallRef tc : msg.toolCalls()) {
					if (!responded.contains(tc.id())) {
						hasDangling = true;
						break outer;
					}
				}
			}
		}
		if (!hasDangling) {
			return List.copyOf(source);
		}
		// 第二遍：在含悬空 callId 的 assistant 消息后插入合成取消响应
		List<ChatContextMessage> repaired = new ArrayList<>(source.size() + 4);
		for (ChatContextMessage msg : source) {
			repaired.add(msg);
			if (msg.role() == ChatMessageRole.ASSISTANT && msg.toolCalls() != null) {
				for (ChatContextMessage.ToolCallRef tc : msg.toolCalls()) {
					if (!responded.contains(tc.id())) {
						repaired.add(
								ChatContextMessage.tool(tc.id(), List.of(new ChatContextMessage.ToolResponseRef(tc.id(),
										tc.name(), "[该工具调用因用户取消未执行完毕，无结果返回]"))));
					}
				}
			}
		}
		return List.copyOf(repaired);
	}

	/**
	 * 通过 callId 反查工具名。
	 * <p>
	 * ToolSuccess/ToolFailed 事件本身不携带 tool 名称（只有 callId），从 {@link #callIdToToolName} 映射反查。
	 * ToolStarted 一定先于 ToolSuccess/ToolFailed 到达，故映射 miss 属非法状态——fast-fail 立即抛出
	 * {@link IllegalStateException}，第一时间暴露事件流失序或投影缺失，而非降级返回 callId 掩盖问题。
	 * </p>
	 */
	private String resolveToolName(ToolCallId callId) {
		String toolName = callIdToToolName.get(callId);
		if (toolName == null) {
			throw new IllegalStateException(
					"ToolSuccess/ToolFailed 缺少前置 ToolStarted，无法解析 callId 对应的工具名：" + callId.value());
		}
		return toolName;
	}

	/**
	 * 提取 ToolSuccess 成功结果字符串（给 LLM 的文本）。
	 * <p>
	 * <b>重建逻辑</b>（对齐 opencode to-llm-message.ts）：
	 * </p>
	 * <ol>
	 * <li>content 非空：拼接所有 {@link ToolTextContent} 的 text（用换行分隔）</li>
	 * <li>content 为空且 structured 非空：把 structured 序列化为 pretty JSON 字符串</li>
	 * <li>两者都空：返回空串</li>
	 * </ol>
	 * <p>
	 * <b>已移除逻辑</b>：旧版本优先用 {@code ts.result()}（截断后给 LLM 的文本），现 result 字段已删除， 改为从 content
	 * 拼接（content 是 ToolOutputStore bound 后的最终内容，可能含预览 + marker）。
	 * </p>
	 */
	private String extractToolSuccessResult(ToolResult result) {
		if (result == null) {
			return "";
		}
		if (result.content() != null && !result.content().isEmpty()) {
			StringBuilder sb = new StringBuilder();
			for (var c : result.content()) {
				if (c instanceof ToolTextContent(String text)) {
					if (!sb.isEmpty()) {
						sb.append("\n");
					}
					sb.append(text);
				}
			}
			return sb.toString();
		}
		if (result.structured() != null) {
			return serializeStructured(result.structured());
		}
		return "";
	}

	/**
	 * 提取 ToolFailed 失败错误信息（给 LLM 的文本）。
	 * <p>
	 * 失败时 LLM 拿到的文本由 {@code error.message()} 提供。{@code result} 字段已移除，不再有兜底逻辑。
	 * </p>
	 */
	private String extractToolFailedResult(ErrorInfo error) {
		if (error != null) {
			return error.message();
		}
		return "";
	}

	/**
	 * 序列化 structured 对象为 JSON 字符串。
	 * <p>
	 * 委托给构造器注入的 structuredSerializer。 序列化失败时退化为 {@code String.valueOf(structured)}，避免阻塞
	 * LLM 上下文重建。
	 * </p>
	 */
	private String serializeStructured(Object structured) {
		try {
			return structuredSerializer.apply(structured);
		}
		catch (Exception e) {
			// 序列化失败时无法降级，至少记录异常便于排查，避免静默丢失结构化数据
			log.warn("工具结构化数据序列化失败，降级为 String.valueOf: {}", e.getMessage(), e);
			return String.valueOf(structured);
		}
	}

	/**
	 * 序列化工具入参为 JSON 字符串。
	 * <p>
	 * 委托给构造器注入的 inputSerializer。空 Map 退化为空 JSON 对象，保证 tool_call arguments 始终是合法 JSON。
	 * </p>
	 */
	private String serializeToolInput(Map<String, Object> input) {
		if (input == null || input.isEmpty()) {
			return "{}";
		}
		try {
			return inputSerializer.apply(input);
		}
		catch (Exception e) {
			// 序列化失败时退化为空 JSON 对象，避免阻塞事件处理
			log.warn("工具入参序列化失败，降级为空 JSON: {}", e.getMessage(), e);
			return "{}";
		}
	}

}
