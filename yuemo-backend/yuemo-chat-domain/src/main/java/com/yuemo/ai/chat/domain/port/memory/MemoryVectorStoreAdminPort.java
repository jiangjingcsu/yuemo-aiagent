package com.yuemo.ai.chat.domain.port.memory;

/**
 * 记忆向量存储管理端口 — 向量库的构建/重建/热切换管理操作。
 * <p>
 * 由 infrastructure 层的 {@code MemoryVectorStoreConfig} 实现（内部持有引擎模块注册表、 embedding
 * 模型注册中心与存储注册中心，负责完整的建库/重嵌入/切换编排）。 application 层的配置变更监听器仅经本端口触发管理操作，不感知底层引擎细节 ——
 * 符合「application 只使用 domain 端口编排，infra 负责实现」的分层约束。
 * </p>
 */
public interface MemoryVectorStoreAdminPort {

	/**
	 * 热切换 embedding 模型并重建向量索引（两道闸门：同模型免重建 + 新模型先探活）。
	 * <p>
	 * 由 embedding 段或 memory.embeddingModel 选择变化触发。新模型不可用或重嵌入中途失败时 保留旧模型与旧索引（返回
	 * false），不破坏现有召回。
	 * </p>
	 * @return 是否实际重建了向量索引（未配置模型/同模型/文档型范式时返回 false）
	 */
	boolean reload();

	/**
	 * 按当前配置的存储引擎热切换（file↔chroma/milvus）。
	 * <p>
	 * 由 memory 段存储引擎/连接参数变化触发。探活已在配置写盘前由探活器把关（失败不写盘）， 此处仅负责构建 +
	 * 原子替换；文档型范式（storageMode=document）不建/不切向量库，返回 false。
	 * </p>
	 * @return 是否切换成功
	 */
	boolean switchStore();

}
