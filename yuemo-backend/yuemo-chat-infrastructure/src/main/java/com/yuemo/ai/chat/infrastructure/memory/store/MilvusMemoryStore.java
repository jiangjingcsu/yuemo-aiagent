package com.yuemo.ai.chat.infrastructure.memory.store;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;

import io.milvus.client.MilvusServiceClient;
import io.milvus.grpc.QueryResults;
import io.milvus.param.R;
import io.milvus.param.dml.QueryParam;
import io.milvus.response.QueryResultsWrapper;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.milvus.MilvusVectorStore;

import lombok.extern.slf4j.Slf4j;

/**
 * Milvus 向量数据库存储引擎 -- {@link MemoryStore} 的 gRPC 实现（第三引擎）。
 * <p>
 * 复用 Spring AI 的 {@link MilvusVectorStore}（add/delete/similaritySearch）。与 Chroma 实现的两点差异：
 * </p>
 * <ul>
 * <li><b>初始化时机</b>：MilvusVectorStore 经 InitializingBean 建库（collection/索引/load），手动构建非
 * Spring bean 必须显式调 {@code afterPropertiesSet()}（Chroma 用 initializeImmediately(true)
 * 构建期即建库）。</li>
 * <li><b>主键直取</b>：Milvus 原生 query API 支持 {@code doc_id} 等值过滤，实现零 embedding 调用的 O(1) 主键
 * 直取（Chroma 因 collectionId 私有只能降级 filter+相似度搜索，每次主键查找花一次 embedding）。</li>
 * </ul>
 * <p>
 * <b>资源生命周期</b>：gRPC 长连接由 {@link #close()} 释放，编排层在引擎热切换/重建原子替换前调用。
 * </p>
 * <p>
 * <b>已知限制</b>（与 Chroma 一致）：collection 维度在创建时由当时 embedding 模型固定，切换模型若维度变化 需手动重建
 * collection；服务端引擎不参与模型重嵌入（exportAll 走接口默认空实现）。
 * </p>
 */
@Slf4j
public class MilvusMemoryStore implements MemoryStore {

	private final MilvusServiceClient milvusClient;

	private final MilvusVectorStore delegate;

	private final String collectionName;

	private final Gson gson = new Gson();

	public MilvusMemoryStore(MilvusServiceClient milvusClient, EmbeddingModel embeddingModel, String collectionName) {
		this.milvusClient = milvusClient;
		this.collectionName = collectionName;
		try {
			this.delegate = MilvusVectorStore.builder(milvusClient, embeddingModel)
				.collectionName(collectionName)
				.initializeSchema(true)
				.build();
			// 显式触发建库（collection/索引/load）；失败时关闭客户端再上抛，避免泄漏 gRPC 连接
			this.delegate.afterPropertiesSet();
		}
		catch (Exception e) {
			milvusClient.close();
			throw new IllegalStateException("Milvus collection 初始化失败: " + e.getMessage(), e);
		}
		log.info("[MEMORY] Milvus 存储引擎就绪: collection={}", collectionName);
	}

	/** 代理 MilvusVectorStore.add（写入即时持久化到服务端，内部经 embedding 模型真向量化） */
	@Override
	public void add(List<Document> documents) {
		delegate.add(documents);
	}

	/** 代理 MilvusVectorStore.delete（按 id 删除，走 doc_id in [...] 主键表达式） */
	@Override
	public void delete(List<String> documentIds) {
		delegate.delete(documentIds);
	}

	/** 代理 MilvusVectorStore.delete（按 filter 过滤删除） */
	@Override
	public void delete(Filter.Expression filterExpression) {
		delegate.delete(filterExpression);
	}

	/** 代理 MilvusVectorStore.similaritySearch（向量检索） */
	@Override
	public List<Document> similaritySearch(SearchRequest searchRequest) {
		return delegate.similaritySearch(searchRequest);
	}

	/** Milvus 数据由服务端持久化：编排层免落盘/免恢复/免重嵌入迁移 */
	@Override
	public boolean selfPersisting() {
		return true;
	}

	/**
	 * 按 document id 主键直取 -- Milvus 原生 query 实现（doc_id 等值过滤，零 embedding 调用、无相似度阈值干扰）。
	 * <p>
	 * 与 ChromaMemoryStore 的降级实现（filter + 相似度搜索，每次花一次 embedding）相比，本实现兑现
	 * {@link MemoryStore#getDocument} 的 O(1) 主键契约；id 经 gson.toJson JSON 转义内联进过滤表达式，
	 * 防止引号/反斜杠/控制字符逃逸注入过滤语法（对齐 MilvusVectorStore.doDelete 的转义语义）。
	 * </p>
	 * @return 命中的文档；id 不存在时返回 empty
	 */
	@Override
	public Optional<Document> getDocument(String id) {
		String expr = "doc_id in [" + gson.toJson(id) + "]";
		R<QueryResults> resp = milvusClient.query(QueryParam.newBuilder()
			.withCollectionName(collectionName)
			.withExpr(expr)
			.withOutFields(List.of(MilvusVectorStore.DOC_ID_FIELD_NAME, MilvusVectorStore.CONTENT_FIELD_NAME,
					MilvusVectorStore.METADATA_FIELD_NAME))
			.withLimit(1L)
			.build());
		if (resp.getException() != null) {
			throw new IllegalStateException("Milvus 主键查询失败", resp.getException());
		}
		QueryResultsWrapper wrapper = new QueryResultsWrapper(resp.getData());
		List<QueryResultsWrapper.RowRecord> rows = wrapper.getRowRecords();
		if (rows.isEmpty()) {
			return Optional.empty();
		}
		QueryResultsWrapper.RowRecord row = rows.get(0);
		String docId = String.valueOf(row.get(MilvusVectorStore.DOC_ID_FIELD_NAME));
		String content = (String) row.get(MilvusVectorStore.CONTENT_FIELD_NAME);
		JsonObject metadataJson = (JsonObject) row.get(MilvusVectorStore.METADATA_FIELD_NAME);
		// metadata 转换与 MilvusVectorStore.doSimilaritySearch 同款 Gson 模式（其 metadata 字段本身是
		// JsonObject）
		Map<String, Object> metadata = metadataJson != null
				? gson.fromJson(metadataJson, new TypeToken<Map<String, Object>>() {
				}.getType()) : Map.of();
		return Optional.of(Document.builder().id(docId).text(content).metadata(metadata).build());
	}

	/** 释放 gRPC 长连接（引擎热切换/重建原子替换前由编排层调用） */
	@Override
	public void close() {
		milvusClient.close();
	}

}