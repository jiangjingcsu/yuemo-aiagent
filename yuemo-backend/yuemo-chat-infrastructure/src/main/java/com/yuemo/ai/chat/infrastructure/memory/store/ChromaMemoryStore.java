package com.yuemo.ai.chat.infrastructure.memory.store;

import java.util.List;
import java.util.Optional;

import org.springframework.ai.chroma.vectorstore.ChromaApi;
import org.springframework.ai.chroma.vectorstore.ChromaVectorStore;
import org.springframework.ai.chroma.vectorstore.ChromaVectorStore.Builder;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;

import lombok.extern.slf4j.Slf4j;

/**
 * Chroma 向量数据库存储引擎 —— {@link MemoryStore} 的数据库实现（热切换的第二引擎）。
 * <p>
 * 复用 Spring AI 的 {@link ChromaVectorStore}（公开 {@code add/delete/similaritySearch}），并补上
 * {@link MemoryStore#getDocument} 主键直取（Chroma 私有 collectionId 不可直查，降级为 filter +
 * 相似度搜索取全文）。
 * </p>
 * <p>
 * <b>与文件引擎的差异</b>（对齐「Chroma 暂不支持模型重嵌入」的最小改动决策）：
 * <ul>
 * <li>Chroma 数据由服务端持久化，无需依赖 AtomicVectorStoreWriter 落盘（写入器对非文件引擎跳过）。</li>
 * <li>Chroma 不保留「已存向量」概念用于重建（模型切换重嵌入依赖 getAllDocuments 且需 embedding —— Chroma
 * 按需查询无全量导出），故 embedding 模型切换不触发全量重嵌入；编排层按 {@link MemoryStore} 能力契约
 * （{@code selfPersisting()} 等）识别服务端持久化引擎，决定是否跳过重建/落盘。</li>
 * </ul>
 * </p>
 * <p>
 * 构建参数（url/token/collection）来自配置合并后的 memory.vectorStore.engineParams.chroma 段。collection
 * 不存在时由 {@link ChromaVectorStore}（initializeSchema=true）自动创建。
 * </p>
 */
@Slf4j
public class ChromaMemoryStore implements MemoryStore {

	private final ChromaVectorStore delegate;

	public ChromaMemoryStore(ChromaApi chromaApi, EmbeddingModel embeddingModel, String collectionName) {
		Builder builder = ChromaVectorStore.builder(chromaApi, embeddingModel)
			.collectionName(collectionName)
			.initializeSchema(true)
			.initializeImmediately(true);
		// initializeImmediately=true 已在构造期连库建 collection；此处沿用 builder 产物作为委托
		// （builder.build() 因协变+bridge 重载被解析为父类 VectorStore 签名，需显式 cast 回具体子类）
		this.delegate = (ChromaVectorStore) builder.build();
		log.info("[MEMORY] Chroma 存储引擎就绪: collection={}", collectionName);
	}

	/** 代理 ChromaVectorStore.add（写入即时持久化到服务端） */
	@Override
	public void add(List<Document> documents) {
		delegate.add(documents);
	}

	/** 代理 ChromaVectorStore.delete（按 id 删除） */
	@Override
	public void delete(List<String> documentIds) {
		delegate.delete(documentIds);
	}

	/** 代理 ChromaVectorStore.delete（按 filter 过滤删除） */
	@Override
	public void delete(Filter.Expression filterExpression) {
		delegate.delete(filterExpression);
	}

	/** 代理 ChromaVectorStore.similaritySearch（向量检索） */
	@Override
	public List<Document> similaritySearch(SearchRequest searchRequest) {
		return delegate.similaritySearch(searchRequest);
	}

	/**
	 * 按 document id 主键直取 —— Chroma 降级实现：filter(eq id) + similaritySearch 取全文。
	 * <p>
	 * 与文件引擎的 O(1) Map 直取不同，Chroma 的 {@code ChromaVectorStore} 不公开按 id 直查的接口 （collectionId
	 * 私有），因此退而用 filter + 相似度搜索。代价：会调用 embedding 模型（query 向量化）。
	 * </p>
	 * <p>
	 * Chroma filter 针对 metadata 生效，而记忆在写入时于 metadata 保留了 {@code id} 键 （见
	 * {@code SpringAiVectorMemoryRepository#toDocument}），故按 metadata.id 等值过滤 + 阈值放低 +
	 * topK=1 即可近似「按 id 精确查找」，语义可接受（主键过滤保证只命中目标 id，阈值不设实际下限）。
	 * </p>
	 * @return 命中的文档；id 不存在时返回 empty
	 */
	@Override
	public Optional<Document> getDocument(String id) {
		List<Document> hits = delegate.similaritySearch(SearchRequest.builder()
			.query("*")
			.similarityThreshold(-1.0d)
			.topK(1)
			.filterExpression(new FilterExpressionBuilder().eq("id", id).build())
			.build());
		if (!hits.isEmpty()) {
			return Optional.of(hits.get(0));
		}
		return Optional.empty();
	}

	/** Chroma 数据由服务端持久化：编排层免落盘/免恢复/免重嵌入迁移（exportAll/exportTo 走接口默认实现） */
	@Override
	public boolean selfPersisting() {
		return true;
	}

}