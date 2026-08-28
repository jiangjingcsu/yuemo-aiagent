package com.yuemo.ai.chat.infrastructure.memory.repository;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepository;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepositoryFactory;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;
import com.yuemo.ai.chat.infrastructure.memory.store.AtomicVectorStoreWriter;
import com.yuemo.ai.chat.infrastructure.memory.store.MemoryStoreRegistry;

import org.springframework.stereotype.Component;

/**
 * 记忆仓储工厂实现 —— 按存储范式（{@code memory.storageMode}）提供对应 {@link MemoryRepository}。
 * <p>
 * 两个仓储实现（{@link MarkdownMemoryRepository} 文档型 / {@link SpringAiVectorMemoryRepository}
 * 向量化）<b>不注册为 Spring Bean</b>，本工厂是它们的唯一创建点：构造时注入构建依赖（configHolder、
 * storeRegistry、atomicWriter）并各建一个共享实例；{@link #create} 按范式选型返回 —— 同一范式复用 同一实例，保证数据一致。
 * </p>
 * <p>
 * 消费方：application 层 {@code MemoryBindingService} 在解析配置后经本工厂获取目标仓储并显式绑定 （回调绑定），不使用 Spring
 * 自动注册 —— 避免两个 MemoryRepository 实现同时成为候选 bean 产生歧义。
 * </p>
 */
@Component
public class MemoryRepositoryFactoryImpl implements MemoryRepositoryFactory {

	private final MarkdownMemoryRepository markdownRepository;

	private final SpringAiVectorMemoryRepository vectorRepository;

	public MemoryRepositoryFactoryImpl(BusinessConfigHolder configHolder, MemoryStoreRegistry storeRegistry,
			AtomicVectorStoreWriter atomicWriter) {
		this.markdownRepository = new MarkdownMemoryRepository(configHolder);
		this.vectorRepository = new SpringAiVectorMemoryRepository(storeRegistry, atomicWriter);
	}

	@Override
	public MemoryRepository create(MemoryStorageMode mode) {
		return mode == MemoryStorageMode.DOCUMENT ? markdownRepository : vectorRepository;
	}

}
