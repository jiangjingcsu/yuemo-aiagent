package com.yuemo.ai.chat.infrastructure.memory.store;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection.VectorStoreSection;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;

import org.springframework.stereotype.Component;

/**
 * 记忆向量存储注册中心 — 唯一持有当前生效的 {@link MemoryStore} 与落盘文件路径。
 * <p>
 * 从 {@link MemoryVectorStoreConfig} 中剥离的「当前 store 状态」：config 负责构建/重建后经 {@link #replace}
 * 更新，{@link AtomicVectorStoreWriter}（落盘）与 {@link SpringAiVectorMemoryRepository}（读写）经
 * {@link #currentStore} 读取 —— 三者单向依赖本注册中心，彻底消除 config↔writer 的循环依赖。
 * </p>
 * <p>
 * 线程安全：{@code volatile} 引用原子替换（热切换/重建是低频操作，对齐项目虚拟线程池下不用 {@code synchronized} 的约定）。
 * </p>
 */
@Component
public class MemoryStoreRegistry {

	private final BusinessConfigHolder configHolder;

	/** 当前生效的向量存储（volatile 原子替换；未配置 embedding 模型时为 null） */
	private volatile MemoryStore currentStore;

	public MemoryStoreRegistry(BusinessConfigHolder configHolder) {
		this.configHolder = configHolder;
	}

	/** 替换当前生效的向量存储（构建/热切换/重建后调用） */
	public void replace(MemoryStore store) {
		this.currentStore = store;
	}

	/** 当前生效的向量存储；未配置 embedding 模型时为 null */
	public MemoryStore currentStore() {
		return currentStore;
	}

	/** 向量库持久化文件名（file 引擎 JSON 落盘目标） */
	private static final String STORE_FILE_NAME = "vector-store.json";

	/** 向量存储 JSON 文件（file 引擎落盘目标；路径缺失时回退领域默认目录，目录不存在时创建） */
	public File storeFile() {
		var memory = configHolder.current() != null ? configHolder.current().memory() : null;
		VectorStoreSection vectorStore = memory != null ? memory.vectorStore() : null;
		String storePath = vectorStore == null ? VectorStoreSection.defaultStorePath()
				: vectorStore.storePathOrDefault();
		Path dir = Path.of(storePath);
		try {
			Files.createDirectories(dir);
		}
		catch (IOException e) {
			// 目录创建失败直接抛错（fail fast），不静默回退临时目录——避免向量数据落盘到不可预期位置
			throw new IllegalStateException("无法创建向量存储目录: " + dir, e);
		}
		return dir.resolve(STORE_FILE_NAME).toFile();
	}

}
