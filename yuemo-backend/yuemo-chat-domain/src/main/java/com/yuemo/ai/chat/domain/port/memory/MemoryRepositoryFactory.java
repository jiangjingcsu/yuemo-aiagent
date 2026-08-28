package com.yuemo.ai.chat.domain.port.memory;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;

/**
 * 记忆仓储工厂端口 — 按存储范式创建/获取 {@link MemoryRepository} 实现。
 * <p>
 * 由 infrastructure 层实现（如 {@code MemoryRepositoryFactoryImpl}）：内部持有两种范式 （DOCUMENT 文档型 /
 * VECTOR 向量化）的仓储实例，按 {@link MemoryStorageMode} 选型返回。
 * </p>
 * <p>
 * <b>为什么需要工厂</b>：记忆仓储的选型依赖「解析完成后的配置内容」（{@code memory.storageMode}）， 且配置变更后需按新配置重新选型 —— 由
 * application 层的 {@code MemoryBindingService} 在解析配置后经本端口获取目标仓储并显式绑定（回调绑定）， 不使用 Spring
 * 自动注册（避免两个实现同时成为候选 bean 产生歧义，也保证「绑定的实现」与「当前生效配置」一致）。
 * </p>
 */
public interface MemoryRepositoryFactory {

	/**
	 * 按存储范式获取对应的 MemoryRepository 实现。
	 * @param mode 目标存储范式（DOCUMENT → 文档型 markdown 仓储；其余 → 向量化仓储）
	 * @return 对应范式的仓储实例（同一范式复用同一实例，保证数据一致）
	 */
	MemoryRepository create(MemoryStorageMode mode);

}
