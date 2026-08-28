package com.yuemo.ai.chat.infrastructure.memory.store;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.ai.content.Content;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;

/**
 * 可主键直取的 SimpleVectorStore —— 暴露按 document id 的 O(1) 查找。
 * <p>
 * Spring AI 的 SimpleVectorStore 没有按 id 查询的 public API，唯一入口是
 * {@code similaritySearch}。但用它做「主键查找」是工具误用，存在三个坑：
 * <ul>
 * <li>必须调用 embedding 模型（query 也要向量化），每次 findById 产生一次模型调用开销</li>
 * <li>受 similarityThreshold 过滤：阈值 0.0 会误滤负相似度结果（embed("*") 与内容不相关时）， 阈值 -1.0 又违反 builder
 * 的 [0,1] 校验直接抛异常 —— 两者都导致「记忆存在却查不到」</li>
 * <li>语义搜索 O(n) 全量扫描，而底层存储本身就是以 id 为 key 的 Map</li>
 * </ul>
 * <p>
 * 底层 {@code store} 字段（{@code Map<id, content>}）是 protected 且 key 恰为 document id，
 * 子类化后直取即可。返回值经 public 的 {@link Content} 接口取 text/metadata， 不触碰包私有的
 * {@code SimpleVectorStoreContent} 类型。
 * </p>
 */
public class AccessibleSimpleVectorStore extends SimpleVectorStore implements MemoryStore {

	public AccessibleSimpleVectorStore(EmbeddingModel embeddingModel) {
		// SimpleVectorStore 的 protected 构造器接收 builder；builder() 静态工厂即可产出实例
		super(SimpleVectorStore.builder(embeddingModel));
	}

	/**
	 * 按 document id 主键直取（O(1)，无 embedding 调用、无相似度阈值干扰）。
	 * @return 命中的文档；id 不存在时返回 empty
	 */
	public Optional<Document> getDocument(String id) {
		// store.get 返回包私有类型 SimpleVectorStoreContent，向上转型到 public 接口 Content 使用
		Content content = store.get(id);
		if (content == null) {
			return Optional.empty();
		}
		return Optional.of(Document.builder().id(id).text(content.getText()).metadata(content.getMetadata()).build());
	}

	/**
	 * 全量取文档（embedding 模型切换后重建索引时，供新模型对所有旧文档重新向量化）。
	 * <p>
	 * 逐个 entry 以 map key 作为 document id（Content 接口不暴露 getId）， 返回的 Document 不含旧向量 —— 重新
	 * add 时由目标 store 的 embedding 模型重新计算。
	 * </p>
	 * @return 存储的全部文档（按 id 不保证顺序）
	 */
	public List<Document> getAllDocuments() {
		List<Document> result = new ArrayList<>();
		// store 值类型为包私有 SimpleVectorStoreContent，用 var 会推断出不可访问类型导致编译失败，
		// 需显式声明为公共接口 Content 的受限通配符
		for (Map.Entry<String, ? extends Content> entry : store.entrySet()) {
			Content content = entry.getValue();
			result.add(Document.builder()
				.id(entry.getKey())
				.text(content.getText())
				.metadata(content.getMetadata())
				.build());
		}
		return result;
	}

	/** 本地内存引擎：数据不自持久化，落盘/恢复由编排层经 exportTo/restoreFrom 驱动 */
	@Override
	public boolean selfPersisting() {
		return false;
	}

	/** 全量导出 = 委托既有的 getAllDocuments（保留既有调用方的 getAllDocuments 契约） */
	@Override
	public List<Document> exportAll() {
		return getAllDocuments();
	}

	/** 向量保真快照（SimpleVectorStore.save 内部已把 IOException 包装为 RuntimeException 上抛） */
	@Override
	public boolean exportTo(File target) {
		save(target);
		return true;
	}

	/** 从快照恢复（异常上抛，由调用方按「文件损坏以空库启动」处理） */
	@Override
	public void restoreFrom(File source) {
		load(source);
	}

}
