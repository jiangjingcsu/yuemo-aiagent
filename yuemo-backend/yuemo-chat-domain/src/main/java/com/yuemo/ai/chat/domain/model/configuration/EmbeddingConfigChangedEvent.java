package com.yuemo.ai.chat.domain.model.configuration;

import java.time.Instant;

/**
 * Embedding 配置变更事件（embedding 相关配置变化统一触发）。
 *
 * <p>
 * 两个触发源：
 * </p>
 * <ol>
 * <li>{@code BusinessConfigHolder.patchSegment(ConfigSegment.EMBEDDING, ...)} ——
 * embeddingModels 段 providers 变化（新增/修改/删除 provider 或模型）</li>
 * <li>{@code BusinessConfigHolder.patchSegment(ConfigSegment.MEMORY, ...)} —— memory 段
 * {@code embeddingModel} 选择变化（用户切换记忆向量化模型）</li>
 * </ol>
 * <p>
 * listener 统一调 {@code MemoryVectorStoreConfig.reload()}：先重建全部 {@code EmbeddingModel}
 * 实例，再按模型签名（providerKey|modelKey）判断是否全量重嵌入 —— 签名不变（仅 provider 定义/密钥变化）
 * 只刷新实例不重建索引；签名变化（用户切换模型）才重建向量索引。
 * </p>
 *
 * @param occurredAt 事件发生时间
 */
public record EmbeddingConfigChangedEvent(Instant occurredAt) {
}
