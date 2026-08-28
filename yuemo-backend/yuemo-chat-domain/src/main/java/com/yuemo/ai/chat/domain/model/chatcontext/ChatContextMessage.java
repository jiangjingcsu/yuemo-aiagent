package com.yuemo.ai.chat.domain.model.chatcontext;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.ChatMessageRole;

/**
 * 对话上下文消息值对象。
 * <p>
 * 作为 {@code SessionEventGateway} 和 {@code AgentExecutor} 的入参， 传递给 AI 模型的对话上下文。支持结构化 tool
 * 调用历史，避免 LLM 重复调用或上下文断裂。
 * </p>
 *
 * <p>
 * 字段说明：
 * </p>
 * <ul>
 * <li>{@code role}：消息角色（{@link ChatMessageRole}）</li>
 * <li>{@code text}：消息文本内容（tool 角色可为空字符串）</li>
 * <li>{@code toolCalls}：assistant 角色携带的工具调用列表，其他角色为 null</li>
 * <li>{@code toolResponses}：tool 角色携带的工具响应列表，其他角色为 null</li>
 * <li>{@code media}：USER 角色携带的图片附件列表（{@link MediaRef}），其他角色为空 List， 永远非 null（默认
 * {@link List#of()}）。旧 JSON 数据反序列化时 media 字段缺失由 compact 构造器兜底为空 List</li>
 * </ul>
 *
 * <p>
 * 与 Spring AI 对齐：AssistantMessage 携带 toolCalls，ToolResponseMessage 携带 toolResponses。
 * buildContext 投影时把 AssistantTool 调用详情拆为两条消息（assistant with toolCalls + tool with
 * toolResponses），保留完整的工具调用历史。
 * </p>
 *
 * <p>
 * <b>messageId 多态说明</b>：{@code messageId} 字段为多态标识，按消息来源不同携带不同类型的 ID 字符串值：
 * <ul>
 * <li>user 消息：源 UserMessage 的 PromptMessageId（"msg_" 前缀）</li>
 * <li>assistant(text) 消息：源 AssistantMessage 的 AssistantMessageId（"amsg_" 前缀）</li>
 * <li>compaction 消息：源 CompactionMessage 的 CompactionId（"cmsg_" 前缀）</li>
 * <li>assistant(reasoning) 消息：ReasoningId（"rsn_" 前缀），用于 LLM 视图中唯一标识推理块</li>
 * <li>tool 响应消息：ToolCallId（前缀来自 LLM，与对应 assistant toolCalls 的 id 配对）</li>
 * </ul>
 * 因此本字段保持 String 类型，不绑定为单一值对象——由调用方在写入时通过 {@code .value()} 提取字符串。
 * </p>
 *
 * @param messageId 源 SessionMessage 的 ID（多态：PromptMessageId / AssistantMessageId /
 * CompactionId / ReasoningId / ToolCallId 的 value()）
 * @param role 消息角色
 * @param text 消息文本内容（tool 角色可为空）
 * @param toolCalls assistant 携带的工具调用列表，可为 null
 * @param toolResponses tool 角色携带的工具响应列表，可为 null
 * @param media USER 消息携带的图片附件列表（{@link MediaRef}），其他角色为空 List； null 时由 compact 构造器兜底为
 * {@link List#of()}（兼容旧 JSON 反序列化 media 字段缺失场景）
 * @param clearedAt tool 消息被 prune/Microcompact 清理的时间戳（epoch millis），null 表示未清理； 仅 tool
 * 角色消息会设置此字段，其他角色永远为 null。清理后消息文本替换为占位符，减少 LLM 上下文占用
 * @param budgetReplacedAt tool 消息被 ToolResultBudget（per-turn 聚合预算裁剪）替换的时间戳（epoch
 * millis），null 表示未处理。替换后 toolResponses 的 responseData 被替换为 preview（文件路径+双端预览）， 完整内容落盘到
 * ToolOutputStore 目录。与 {@code clearedAt} 互斥：budget 处理当前 turn 的超大结果（可 Read 恢复）， cleared
 * 处理旧 turn 的过期结果（不可恢复）
 * @param budgetSeenAt tool 消息被 ToolResultBudget 检查定稿的时间戳（epoch millis），null 表示尚未定稿。 已定稿的
 * 结果（无论是否被裁剪）后续不再进入预算裁剪（seenIds 冻结，对齐 Claude Code
 * ContentReplacementState.seenIds），避免已发送过的结果被二次改写破坏前缀缓存。被裁剪的结果其 {@code budgetSeenAt} 与
 * {@code budgetReplacedAt} 同时设置；仅冻结未裁剪的结果只设本字段
 * @param sourceEventSeq 产生该消息的事件 {@code durable.seq}，由 {@code MessageStore.applyEvents}
 * 在创建消息后 通过 {@link #withSourceEventSeq} 设置；压缩消息和旧数据为 null，压缩时用于构建 {@code tailStartSeq}
 * @param reasoningKey 该 step 的推理内容对应的 metadata key（{@code ReasoningEnded.reasoningKey}），与
 * {@code reasoning} 成对关联。用于回传给 LLM 时与解析 key 保持一致（避免硬编码）；老数据无此字段时为 null，由下游
 * {@code ReasoningKeys.resolveMetadataKey} 兜底默认 key
 * @param reasoning 该 step 的推理内容（{@code ReasoningEnded} 的 text），仅 assistant 带 toolCalls
 * 的消息 非 null，其他消息恒为 null。用于按模型配置回传给 LLM（如 DeepSeek/Kimi 思考模式下工具调用轮次必须回传
 * reasoning_content，否则报 400）
 */
public record ChatContextMessage(String messageId, ChatMessageRole role, String text, List<ToolCallRef> toolCalls,
		List<ToolResponseRef> toolResponses, List<MediaRef> media, Long clearedAt, Long budgetReplacedAt,
		Long budgetSeenAt, Long sourceEventSeq, String reasoningKey, String reasoning) {

	public ChatContextMessage {
		if (messageId == null || messageId.isBlank()) {
			throw new IllegalArgumentException("消息 ID 不能为空");
		}
		if (role == null) {
			throw new IllegalArgumentException("消息角色不能为空");
		}
		if (text == null) {
			throw new IllegalArgumentException("消息文本不能为空");
		}
		// Jackson 反序列化旧数据时 media 字段缺失会传 null，兜底为空 List 保证下游永远非 null
		if (media == null) {
			media = List.of();
		}
	}

	/** 创建用户消息（无图片附件） */
	public static ChatContextMessage user(String messageId, String text) {
		return user(messageId, text, List.of());
	}

	/**
	 * 创建用户消息（携带图片附件）。
	 * @param messageId 消息 ID
	 * @param text 消息文本
	 * @param media 图片附件列表，null 视为空 List
	 * @return USER 角色 ChatContextMessage
	 */
	public static ChatContextMessage user(String messageId, String text, List<MediaRef> media) {
		return new ChatContextMessage(messageId, ChatMessageRole.USER, text, null, null,
				media != null ? media : List.of(), null, null, null, null, null, null);
	}

	/** 创建 assistant 纯文本消息（无工具调用） */
	public static ChatContextMessage assistant(String messageId, String text) {
		return new ChatContextMessage(messageId, ChatMessageRole.ASSISTANT, text, null, null, List.of(), null, null,
				null, null, null, null);
	}

	/** 创建 assistant 消息（携带工具调用，text 可为空字符串） */
	public static ChatContextMessage assistant(String messageId, String text, List<ToolCallRef> toolCalls) {
		return new ChatContextMessage(messageId, ChatMessageRole.ASSISTANT, text, toolCalls, null, List.of(), null,
				null, null, null, null, null);
	}

	/**
	 * 返回用于 token 估算的完整文本（text + reasoning（可选） + toolCalls 参数 + toolResponses 响应数据）。
	 * <p>
	 * 供 {@code CompactionEngine} / 压缩内核估算 token 使用。 tool 角色消息的 {@code text} 固定为空字符串，真正的
	 * token 消耗在 {@code toolResponses} 的 responseData； assistant+toolCalls 消息的
	 * {@code text} 可能为空或很短，真正的 token 消耗在 {@code toolCalls} 的 arguments。 若不拼接这些字段，token
	 * 估算会严重偏低，导致前端进度条显示失真且压缩触发不及时。
	 * </p>
	 * <p>
	 * <b>reasoning 计量口径</b>：仅当模型开启 {@code pushReasoningToLlm}（推理内容回传给 LLM）时，reasoning
	 * 才真实占用上下文窗口，此时必须计入（否则压缩触发滞后，有 PTL 风险）；未回传时 不占用窗口，计入会虚高（压缩提前触发）。 gate
	 * 由调用方按当前模型配置解析后传入（对齐 Claude Code：thinking 文本计入 token 估算）。
	 * </p>
	 * <p>
	 * ponytail: 用 StringBuilder 拼接，不引入额外依赖；估算精度仍受字符启发式限制（±20%）， 但覆盖了全部内容字段，
	 * 消除"漏算工具内容"的系统性偏差。
	 * </p>
	 * @param includeReasoning 是否计入推理内容（true 仅用于当前模型开启推理回传的会话）
	 * @return 拼接后的完整文本，永远非 null（text 非空，其他段可能为空）
	 */
	public String tokenSourceText(boolean includeReasoning) {
		// text 已由 compact constructor 保证非 null，无需再判空
		boolean hasReasoning = includeReasoning && reasoning != null && !reasoning.isEmpty();
		if (!hasReasoning && (toolCalls == null || toolCalls.isEmpty())
				&& (toolResponses == null || toolResponses.isEmpty())) {
			return text;
		}
		StringBuilder sb = new StringBuilder(text.length() + 64);
		sb.append(text);
		if (hasReasoning) {
			sb.append(reasoning);
		}
		if (toolCalls != null) {
			for (ToolCallRef call : toolCalls) {
				sb.append(call.name()).append(call.arguments());
			}
		}
		if (toolResponses != null) {
			for (ToolResponseRef resp : toolResponses) {
				sb.append(resp.responseData());
			}
		}
		return sb.toString();
	}

	/**
	 * 返回带新 toolCalls 的副本（保留 messageId/role/text/toolResponses/media）。
	 * <p>
	 * 用于 MessageStore 合并同 stepId 的 TextEnded + ToolStarted： 把同 step 内的 text 和多个 toolCalls
	 * 合并到一条 assistant 消息，符合 OpenAI/Anthropic 协议（content 与 tool_calls 应在同一条 assistant
	 * 消息里）。
	 * </p>
	 * @param newToolCalls 新的工具调用列表（不能为 null，可为空列表）
	 * @return 新的 ChatContextMessage 实例（role 仍为 ASSISTANT）
	 */
	public ChatContextMessage withToolCalls(List<ToolCallRef> newToolCalls) {
		if (newToolCalls == null) {
			throw new IllegalArgumentException("toolCalls 不能为 null（用空列表表示无工具调用）");
		}
		return new ChatContextMessage(messageId, role, text, newToolCalls, toolResponses, media, clearedAt,
				budgetReplacedAt, budgetSeenAt, sourceEventSeq, reasoningKey, reasoning);
	}

	/**
	 * 返回带新 clearedAt 的副本（保留其他所有字段）。
	 * <p>
	 * 供 {@code MessageStore.markToolOutputsCleared} 在 prune/Microcompact 清理 tool 输出时调用，
	 * 标记 tool 消息为已清理。清理后 {@link ChatContextMessageConverter} 会输出占位符文本。
	 * </p>
	 * @param newClearedAt 清理时间戳（epoch millis）
	 * @return 新的 ChatContextMessage 实例（clearedAt 字段更新）
	 */
	public ChatContextMessage withClearedAt(Long newClearedAt) {
		return new ChatContextMessage(messageId, role, text, toolCalls, toolResponses, media, newClearedAt,
				budgetReplacedAt, budgetSeenAt, sourceEventSeq, reasoningKey, reasoning);
	}

	/**
	 * 返回带 budget 裁剪标记的副本（替换 toolResponses 为 preview，设置 budgetReplacedAt）。
	 * <p>
	 * 供 {@code MessageStore.markToolResultsBudgeted} 在 ToolResultBudget 聚合裁剪时调用， 把 tool
	 * 消息的 responseData 替换为 preview（文件路径+双端预览），完整内容已落盘到 ToolOutputStore 目录。 后续
	 * {@code ChatContextMessageConverter} 正常读取 toolResponses.responseData（已是
	 * preview），无需特殊处理。
	 * </p>
	 * <p>
	 * 与 {@link #withClearedAt} 互斥：budget 处理当前 turn 的超大结果（可 Read 恢复），cleared 处理旧 turn
	 * 的过期结果（不可恢复）。
	 * </p>
	 * @param newResponses 替换后的 toolResponses（responseData 为 preview 文本）
	 * @param newBudgetReplacedAt 预算裁剪时间戳（epoch millis）
	 * @return 新的 ChatContextMessage 实例（toolResponses 和 budgetReplacedAt 更新）
	 */
	public ChatContextMessage withBudgetReplaced(List<ToolResponseRef> newResponses, Long newBudgetReplacedAt) {
		// 被预算裁剪即视为已定稿：同时设置 budgetReplacedAt 与 budgetSeenAt（seenIds 冻结），
		// 保证被裁的结果后续不再进入预算裁剪
		return new ChatContextMessage(messageId, role, text, toolCalls, newResponses, media, clearedAt,
				newBudgetReplacedAt, newBudgetReplacedAt, sourceEventSeq, reasoningKey, reasoning);
	}

	/**
	 * 返回带 budgetSeenAt 定稿标记的副本（仅设置 budgetSeenAt，不改变 toolResponses）。
	 * <p>
	 * 供 {@code MessageStore.markBudgetSeen} 在 Layer 0 预算检查时调用，标记该 tool 结果已被
	 * ToolResultBudget 检查定稿（无论是否被裁剪）。已定稿的结果后续不再进入预算裁剪（seenIds 冻结， 对齐 Claude Code
	 * ContentReplacementState.seenIds），避免已发送过的结果被二次改写破坏前缀缓存。
	 * </p>
	 * @param newBudgetSeenAt 定稿时间戳（epoch millis）
	 * @return 新的 ChatContextMessage 实例（budgetSeenAt 字段更新）
	 */
	public ChatContextMessage withBudgetSeen(Long newBudgetSeenAt) {
		return new ChatContextMessage(messageId, role, text, toolCalls, toolResponses, media, clearedAt,
				budgetReplacedAt, newBudgetSeenAt, sourceEventSeq, reasoningKey, reasoning);
	}

	/**
	 * 返回带新 sourceEventSeq 的副本（保留其他所有字段）。
	 * <p>
	 * 供 {@code MessageStore.applyEvents} 在创建消息后设置产生该消息的事件 seq， 供压缩时构建
	 * {@code tailStartSeq} 使用。
	 * </p>
	 * @param newSourceEventSeq 源事件的 durable.seq
	 * @return 新的 ChatContextMessage 实例（sourceEventSeq 字段更新）
	 */
	public ChatContextMessage withSourceEventSeq(Long newSourceEventSeq) {
		return new ChatContextMessage(messageId, role, text, toolCalls, toolResponses, media, clearedAt,
				budgetReplacedAt, budgetSeenAt, newSourceEventSeq, reasoningKey, reasoning);
	}

	/**
	 * 返回带新 reasoning 的副本（保留其他所有字段）。
	 * <p>
	 * 供 {@code MessageStore.appendAssistantToolCalls} 在创建/合并 assistant toolCalls 消息时，把
	 * {@code ReasoningEnded} 暂存的该 step 推理内容关联到消息上，用于按模型配置回传给 LLM。
	 * </p>
	 * @param newReasoningKey 推理内容对应的 metadata key（可为 null，老数据场景由下游兜底默认 key）
	 * @param newReasoning 推理内容（可为 null 表示无）
	 * @return 新的 ChatContextMessage 实例（reasoningKey/reasoning 字段更新）
	 */
	public ChatContextMessage withReasoning(String newReasoningKey, String newReasoning) {
		return new ChatContextMessage(messageId, role, text, toolCalls, toolResponses, media, clearedAt,
				budgetReplacedAt, budgetSeenAt, sourceEventSeq, newReasoningKey, newReasoning);
	}

	/** 创建 tool 响应消息（携带工具调用结果） */
	public static ChatContextMessage tool(String messageId, List<ToolResponseRef> responses) {
		return new ChatContextMessage(messageId, ChatMessageRole.TOOL, "", null, responses, List.of(), null, null, null,
				null, null, null);
	}

	/** 创建系统消息 */
	public static ChatContextMessage system(String messageId, String text) {
		return new ChatContextMessage(messageId, ChatMessageRole.SYSTEM, text, null, null, List.of(), null, null, null,
				null, null, null);
	}

	/** 创建压缩摘要消息（role=COMPACTION，下游转换器据此打标记 metadata） */
	public static ChatContextMessage compaction(String messageId, String summary) {
		return new ChatContextMessage(messageId, ChatMessageRole.COMPACTION, summary, null, null, List.of(), null, null,
				null, null, null, null);
	}

	/** 工具调用引用（与 Spring AI AssistantMessage.ToolCall 对齐） */
	public record ToolCallRef(String id, String type, String name, String arguments) {
		public ToolCallRef {
			if (id == null || id.isBlank()) {
				throw new IllegalArgumentException("工具调用 ID 不能为空");
			}
			if (name == null || name.isBlank()) {
				throw new IllegalArgumentException("工具名不能为空");
			}
			if (type == null || type.isBlank()) {
				type = "function";
			}
			if (arguments == null) {
				arguments = "";
			}
		}

		/** 简化构造（默认 type=function） */
		public ToolCallRef(String id, String name, String arguments) {
			this(id, "function", name, arguments);
		}
	}

	/** 工具响应引用（与 Spring AI ToolResponseMessage.ToolResponse 对齐） */
	public record ToolResponseRef(String id, String name, String responseData) {
		public ToolResponseRef {
			if (id == null || id.isBlank()) {
				throw new IllegalArgumentException("工具响应 ID 不能为空");
			}
			if (name == null || name.isBlank()) {
				throw new IllegalArgumentException("工具名不能为空");
			}
			if (responseData == null) {
				responseData = "";
			}
		}
	}

}
