package com.yuemo.ai.chat.domain.port.registry;

import com.yuemo.ai.chat.domain.model.configuration.EmbeddingTestResult;

/**
 * Embedding Provider 注册中心端口 —— 暴露「重建全部 embedding 模型实例」与「测试 embed」能力。
 * <p>
 * 与 {@code EmbeddingSettingsProvider}（仅重读配置快照）不同，本端口对应
 * {@code EmbeddingProviderRegistry#reload()}：根据最新 Embedding 配置重建所有 {@code EmbeddingModel}
 * 实例。供 application 层 {@code AdminApplicationService} 触达 infra 层 registry，避免上层直接依赖
 * concrete Registry。
 * </p>
 * <p>
 * 用途：设置页「Embedding 重载」——用户手动编辑 settings.json 后，无需重启，主动重建模型实例让新配置生效； 「测试」按钮——对测试文本 embed
 * 一次验证 provider 连通性与向量维度。
 * </p>
 */
public interface EmbeddingProviderRegistryPort extends Reloadable {

	/**
	 * 测试 Embedding（设置页「测试」按钮调用）。
	 * @param providerKey 指定 provider key；为 null 时使用 defaultModel.provider，仍为空取第一个
	 * provider
	 * @param modelKey 指定模型 key；为 null 时使用 defaultModel.model，仍为空取该 provider 第一个模型
	 * @param text 待向量化文本
	 * @return 测试结果（维度/前 {@link EmbeddingTestResult#SAMPLE_SIZE} 维分量/耗时）
	 * @throws IllegalStateException 未配置 provider、指定组合不存在或 embed 失败时
	 */
	EmbeddingTestResult testEmbedding(String providerKey, String modelKey, String text);

}
