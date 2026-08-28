package com.yuemo.ai.chat.domain.model.shared;

import java.util.Optional;

/**
 * 模型标识值对象（provider + model 组合，消息级选择）。
 * <p>
 * 用于在发送消息时指定使用哪个提供商的哪个模型，以及记录每条消息使用的模型。
 * </p>
 *
 * @param provider 提供商标识（如 openai-compatible、ollama）
 * @param model 模型标识（如 agnes-2.0-flash、qwen2.5:7b）
 */
public record ModelSelector(String provider, String model) {

	/** 创建模型标识 */
	public static ModelSelector of(String provider, String model) {
		if (provider == null || provider.isBlank()) {
			throw new IllegalArgumentException("提供商不能为空");
		}
		if (model == null || model.isBlank()) {
			throw new IllegalArgumentException("模型不能为空");
		}
		return new ModelSelector(provider, model);
	}

	/**
	 * 当 provider 和 model 同时非空时构造 ModelSelector；两者同时为空时返回 {@link Optional#empty()}
	 * 表示使用默认模型。
	 * <p>
	 * 收敛"命令侧可选指定"的领域规则：调用方要么完整指定，要么完全不指定。 仅指定其中一个视为非法输入，由 {@link #of(String, String)}
	 * fail-fast 兜底， 避免半指定状态被静默吞掉。
	 * </p>
	 */
	public static Optional<ModelSelector> ofIfPresent(String provider, String model) {
		if (provider == null && model == null) {
			return Optional.empty();
		}
		return Optional.of(of(provider, model));
	}
}
