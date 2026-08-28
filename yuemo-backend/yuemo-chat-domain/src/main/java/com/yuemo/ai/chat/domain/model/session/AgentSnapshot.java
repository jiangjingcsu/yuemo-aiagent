package com.yuemo.ai.chat.domain.model.session;

import java.util.Objects;

/**
 * Agent 配置快照值对象。
 * <p>
 * turn 启动时从 {@code AgentRegistry} 读取 {@code AgentDefinition} 后构造的不可变快照， 由 {@code Turn}
 * 实体在生命周期内持有，turn 内配置不变。 重放事件流时不会重新执行规则（规则只在产出事件时执行）， 因此 AgentSnapshot 不持久化到事件流。
 * </p>
 * <p>
 * 该快照驱动两类领域规则：
 * </p>
 * <ul>
 * <li>step 数上限：{@link Turn#startStep} 通过 {@link #hasStepLimit()} 与 {@link #maxSteps()}
 * 判定是否超限</li>
 * </ul>
 * <p>
 * TTS 编排不依赖本快照：TTS 开关与合成参数是全局配置（{@code TtsProviderRegistry}）， 由编排器在 turn
 * 启动时直接创建 {@code TtsTriggerPolicy} / {@code TtsRequester}，与具体 agent/session 无关。
 * </p>
 *
 * <p>
 * step 数上限判定与触发流程（对齐设计文档 8.2 节，{@code Turn.startStep} 检测到上限时仍创建收尾 Step，
 * 携带 endReason=STEP_LIMIT_REACHED，由 advisor 设置 tool_choice=none 让 LLM 输出最终文本）：
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["Turn.startStep(stepId, ...)"] --> B{"hasStepLimit() && stepCount >= maxSteps?"}
 *     B -- 是 --> C["仍创建收尾 Step + 置 endReason=STEP_LIMIT_REACHED"]
 *     B -- 否 --> D["创建 Step 实体，产出 StepStarted"]
 *     C --> E["Advisor 据 endReason 设 tool_choice=none，LLM 输出最终文本后 TurnEnded(STEP_LIMIT_REACHED)"]
 *     D --> F["继续 LLM 调用"]
 * ```
 * @formatter:on
 *
 * @param agentName agent 名称（非空非 blank）
 * @param modelId 模型 ID（非空非 blank）
 * @param maxSteps step 数上限，{@code 0} 表示无限制（不允许负数）
 * @param toolPermissions 工具权限配置（非空）
 */
public record AgentSnapshot(String agentName, String modelId, int maxSteps, ToolPermissions toolPermissions) {

	public AgentSnapshot {
		requireNonBlank(agentName, "agentName");
		requireNonBlank(modelId, "modelId");
		if (maxSteps < 0) {
			throw new IllegalArgumentException("maxSteps 不能为负数: " + maxSteps);
		}
		Objects.requireNonNull(toolPermissions, "toolPermissions 不能为空");
	}

	/**
	 * 是否设置了 step 数上限。
	 * @return {@code true} 当且仅当 {@code maxSteps > 0}；{@code maxSteps == 0} 表示无限制
	 */
	public boolean hasStepLimit() {
		return maxSteps > 0;
	}

	private static String requireNonBlank(String value, String fieldName) {
		Objects.requireNonNull(value, fieldName + " 不能为空");
		if (value.isBlank()) {
			throw new IllegalArgumentException(fieldName + " 不能为空白");
		}
		return value;
	}

}
