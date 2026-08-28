package com.yuemo.ai.chat.domain.port.gateway.streamcallbacks;

import java.util.List;
import java.util.Objects;

import com.yuemo.ai.chat.domain.model.session.usage.Cost;
import com.yuemo.ai.chat.domain.model.session.usage.FinishReason;
import com.yuemo.ai.chat.domain.model.session.usage.TokenUsage;

/**
 * step 结束回调上下文 —— {@code StreamCallbacks#onStepEnd} 的入参。
 * <p>
 * 承载 step 结束时的完成原因、费用、token 用量、触及文件列表。
 * <p>
 * 不携带 stepId —— stepId 由领域层 {@code currentStep} 维护，application 层经
 * {@code StreamCallbacks.currentStepId()} 查询，advisor 不感知。
 * </p>
 *
 * @param finish 结束原因，非空
 * @param cost 费用，可 null
 * @param tokens Token 用量，可 null
 * @param files 本 step 触及的文件列表，非空（空列表表示无文件）
 */
public record StepEndContext(FinishReason finish, Cost cost, TokenUsage tokens, List<String> files) {

	public StepEndContext {
		Objects.requireNonNull(finish, "finish 不能为空");
		// cost 可空
		// tokens 可空
		Objects.requireNonNull(files, "files 不能为空");
		files = List.copyOf(files);
	}

}
