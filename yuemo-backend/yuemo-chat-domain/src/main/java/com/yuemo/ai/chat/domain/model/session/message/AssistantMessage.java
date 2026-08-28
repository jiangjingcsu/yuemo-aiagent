package com.yuemo.ai.chat.domain.model.session.message;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.session.identity.AssistantMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.usage.Cost;
import com.yuemo.ai.chat.domain.model.session.usage.FinishReason;
import com.yuemo.ai.chat.domain.model.session.usage.TokenUsage;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * AI 回复消息 -- 包含多块内容（text/reasoning/tool/audio 混合）。
 * <p>
 * content 数组中的每个 part 代表一段文本、一段推理、一次工具调用或一段 TTS 音频分段。 工具调用的完整生命周期（input->result）统一在
 * AssistantTool 的 state 中表达。
 * </p>
 *
 * @param id 消息 ID（"amsg_" 前缀，TurnStarted 时独立生成，与 turnId 解耦）
 * @param turnId 归属的 turn ID（"turn_" 前缀）
 * @param createdAt 创建时间
 * @param completedAt 完成时间，可 null（流式完成时填充）
 * @param agent 产出此消息的 agent
 * @param model 产出此消息的 model
 * @param content text/reasoning/tool/audio 混合数组
 * @param finish 完成原因，可 null
 * @param cost 本次调用成本，可 null
 * @param tokens token 用量，可 null
 * @param error 错误信息，可 null
 * @param endReason turn 终结原因 code（与 TurnEnded.endReason 的 TurnEndReason.code() 对齐， 正常结束时为
 * "normal"，历史重放始终携带）。
 */
@JsonTypeName(SessionMessage.ASSISTANT)
public record AssistantMessage(AssistantMessageId id, TurnId turnId, Instant createdAt, Instant completedAt,
		String agent, ModelSelector model, List<AssistantContent> content, FinishReason finish, Cost cost,
		TokenUsage tokens, ErrorInfo error, String endReason) implements SessionMessage {

	/**
	 * 是否有可见内容块（content 列表非空）。
	 * <p>
	 * 投影层在 {@code TurnFailed} 终结时据此判断是否持久化空 AssistantMessage： 无内容的失败消息不进入历史对话列表。
	 * </p>
	 * @return true 表示 content 列表非空
	 */
	public boolean hasContent() {
		return !content.isEmpty();
	}

}
