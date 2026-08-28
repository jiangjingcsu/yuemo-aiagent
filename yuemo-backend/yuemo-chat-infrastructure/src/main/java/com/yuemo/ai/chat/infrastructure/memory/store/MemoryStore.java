package com.yuemo.ai.chat.infrastructure.memory.store;

import java.io.File;
import java.util.List;
import java.util.Optional;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;

/**
 * 记忆向量存储引擎窄接口 —— 复用 Spring AI 的 {@link VectorStore} 全部能力，仅补充其缺失的主键直取。
 * <p>
 * 为什么不能直接用 Spring AI 的 {@link VectorStore} 做主抽象：该接口只有
 * {@code add/delete/similaritySearch}，没有按 document id 的 O(1) 主键直取能力。而现有记忆仓储
 * （{@code SpringAiVectorMemoryRepository#findById}）强依赖主键直取（历史教训：用 similaritySearch 走
 * filter(id) 做主键查找受 embedding 与相似度阈值干扰会静默返回 empty，见该方法的注释）。因此本接口在 {@link VectorStore}
 * 之上只补一个 {@link #getDocument(String)}。
 * </p>
 * <p>
 * 多引擎适配：文件引擎（{@code AccessibleSimpleVectorStore}）用底层 id→content Map 实现 O(1)；数据库引擎 （如
 * Chroma）经 filter 按 {@code document_id} 等值查询实现。两个实现都实现本接口，供
 * {@code MemoryVectorStoreConfig} 以统一 {@code MemoryStore} 引用做引擎热切换。
 * </p>
 * <p>
 * 能力契约：本接口在 {@link VectorStore} 之上补充引擎是否服务端自持久化（{@link #selfPersisting()}）、
 * 全量导出（{@link #exportAll()}）、快照落盘恢复（{@link #exportTo}/{@link #restoreFrom}）与资源释放
 * （{@link #close()}）四类可选能力。编排层据此统一驱动本地引擎（file）的落盘/恢复/重嵌入迁移，逐步取代 散落各处的
 * {@code instanceof AccessibleSimpleVectorStore} 能力探测。
 * </p>
 */
public interface MemoryStore extends VectorStore {

	/**
	 * 按 document id 主键直取（O(1)，无 embedding 调用、无相似度阈值干扰）。
	 * @param id document id
	 * @return 命中的文档；id 不存在时返回 empty
	 */
	Optional<Document> getDocument(String id);

	/**
	 * 引擎数据是否由服务端自持久化。
	 * <p>
	 * true（如 Chroma/Milvus）：数据由向量库服务端管理，编排层免落盘/免恢复/免重嵌入迁移； false（file 引擎）：数据在本机内存，由编排层经
	 * {@link #exportTo}/{@link #restoreFrom} 驱动 JSON 落盘与恢复。 取代此前散落各处的
	 * {@code instanceof AccessibleSimpleVectorStore} 能力探测。
	 * </p>
	 */
	boolean selfPersisting();

	/**
	 * 全量导出文档（embedding 模型切换后全量重嵌入的数据源）。
	 * <p>
	 * 仅本地引擎支持；服务端引擎按需查询无全量导出，返回空列表（编排层据此跳过重嵌入，对齐 「服务端引擎不参与模型重嵌入」的既有语义）。
	 * </p>
	 */
	default List<Document> exportAll() {
		return List.of();
	}

	/**
	 * 将全部数据（含已计算向量）导出到目标文件 -- 向量保真快照。
	 * <p>
	 * 仅本地引擎支持（SimpleVectorStore 的 save 语义）；服务端引擎返回 false（向量在服务端，无需本地迁移）。
	 * 导出失败抛异常，由调用方回退全量重嵌入。
	 * </p>
	 * @return true=已导出；false=引擎不支持本地快照
	 */
	default boolean exportTo(File target) {
		return false;
	}

	/** 从快照文件恢复全部数据（与 {@link #exportTo} 配对；仅本地引擎支持，服务端引擎 no-op） */
	default void restoreFrom(File source) {
	}

	/** 释放引擎持有的资源（如 gRPC 长连接）；无资源引擎 no-op。编排层在原子替换前调用 */
	default void close() {
	}

}