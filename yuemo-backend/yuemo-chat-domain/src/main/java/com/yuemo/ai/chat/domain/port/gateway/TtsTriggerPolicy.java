package com.yuemo.ai.chat.domain.port.gateway;

import java.util.Optional;

import com.yuemo.ai.chat.domain.model.session.TtsSegment;

/**
 * TTS 触发策略端口 —— 判断当前文本缓冲是否达到 TTS 合成触发条件。
 * <p>
 * 由 {@code MessageStreamHandler} 在每个 LLM 文本 delta 到达时调用 {@link #shouldTrigger}，
 * 在 LLM 输出结束时调用 {@link #forceTrigger} 强制触发尾部未消费文本。infrastructure 层提供具体策略实现
 * （句末标点 / 长度阈值 / 组合策略等），TTS 禁用时返回 NoOp 实现（{@code shouldTrigger} 永远返回
 * {@link Optional#empty()}）。
 * </p>
 * <p>
 * 策略选择由全局配置决定，turn 启动时由
 * {@link TtsTriggerPolicyFactory} 根据全局开关与默认策略创建实例注入 Handler。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Handler as MessageStreamHandler
 *     participant Policy as TtsTriggerPolicy
 *     participant Requester as TtsRequester
 *
 *     Handler->>Policy: shouldTrigger(textBuffer, consumedOffset)
 *     alt 命中触发条件
 *         Policy-->>Handler: Optional.of(TtsSegment)
 *         Handler->>Requester: synthesize(TtsSegmentRequest, callback)
 *     else 未命中
 *         Policy-->>Handler: Optional.empty()
 *     end
 *     Note over Handler: LLM 输出结束时
 *     Handler->>Policy: forceTrigger(textBuffer, consumedOffset)
 *     alt 有未消费尾部文本
 *         Policy-->>Handler: Optional.of(TtsSegment)
 *     else 无
 *         Policy-->>Handler: Optional.empty()
 *     end
 * ```
 * @formatter:on
 */
public interface TtsTriggerPolicy {

	/**
	 * NoOp 单例 -- 永不触发 TTS 合成。
	 * <p>
	 * subagent 场景使用：TTS 只对 main agent 输出，subagent 不做语音转化。 所有方法返回
	 * {@link Optional#empty()}，Handler 的 {@code tryTriggerTts}/{@code forceTriggerTts}
	 * 均无效， 不会进入 {@code triggerTtsSegment} 路径，从源头切断 TTS 合成。
	 * </p>
	 */
	TtsTriggerPolicy NO_OP = new TtsTriggerPolicy() {
		@Override
		public Optional<TtsSegment> shouldTrigger(String textBuffer, int consumedOffset) {
			return Optional.empty();
		}

		@Override
		public Optional<TtsSegment> forceTrigger(String textBuffer, int consumedOffset) {
			return Optional.empty();
		}
	};

	/**
	 * 判断当前文本缓冲是否达到 TTS 触发条件。
	 * <p>
	 * 命中时返回 {@link TtsSegment}，承载本次待合成文本与合成后应更新到的 consumedOffset； 未命中返回
	 * {@link Optional#empty()}，Handler 继续累积文本。
	 * </p>
	 * @param textBuffer 当前 step 的完整文本缓冲（累积到本次调用为止）
	 * @param consumedOffset 已触发 TTS 的文本游标位置（{@code textBuffer[0..consumedOffset)} 已消费）
	 * @return 命中触发条件返回 {@link TtsSegment}，否则返回 {@link Optional#empty()}
	 */
	Optional<TtsSegment> shouldTrigger(String textBuffer, int consumedOffset);

	/**
	 * 强制触发尾部未消费文本的 TTS 合成。
	 * <p>
	 * 由 Handler 在 LLM 输出结束时调用，将 {@code consumedOffset} 之后剩余的文本作为最后一个分段 触发 TTS。无剩余文本时返回
	 * {@link Optional#empty()}。
	 * </p>
	 * @param textBuffer 当前 step 的完整文本缓冲
	 * @param consumedOffset 已触发 TTS 的文本游标位置
	 * @return 有未消费尾部文本时返回 {@link TtsSegment}，否则返回 {@link Optional#empty()}
	 */
	Optional<TtsSegment> forceTrigger(String textBuffer, int consumedOffset);

}
