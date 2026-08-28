package com.yuemo.ai.chat.domain.model.configuration;

import java.time.Instant;

/**
 * 记忆存储引擎配置变更事件（memory 段 vectorStore.engine / 引擎连接参数变化，需热切换存储引擎时触发）。
 *
 * <p>
 * 触发源：{@code BusinessConfigHolder.publishSegmentEvent} MEMORY 分支 —— 满足「vectorStore.engine
 * 变化（file↔chroma/milvus）或已在连接型引擎（chroma/milvus）时连接参数（engineParams，url/token/collection）变化」任一条件时发布。
 * listener（{@code MemoryStoreConfigChangedListener}）据此调
 * {@code MemoryVectorStoreConfig.switchStore()} 重建存储引擎并原子替换 currentStore。探活已在配置写盘前由
 * {@code MemoryStoreProbe} 把关（失败不写盘）， 本事件只承载「写盘已成功、需要热切换」的语义。
 * </p>
 *
 * @param occurredAt 事件发生时间
 */
public record MemoryStoreConfigChangedEvent(Instant occurredAt) {
}
