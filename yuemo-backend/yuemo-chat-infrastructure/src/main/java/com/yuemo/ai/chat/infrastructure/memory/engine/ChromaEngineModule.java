package com.yuemo.ai.chat.infrastructure.memory.engine;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.ai.chroma.vectorstore.ChromaApi;
import org.springframework.ai.chroma.vectorstore.ChromaVectorStore;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.infrastructure.memory.store.ChromaClientFactory;
import com.yuemo.ai.chat.infrastructure.memory.store.ChromaMemoryStore;
import com.yuemo.ai.chat.infrastructure.memory.store.MemoryStore;

import lombok.extern.slf4j.Slf4j;

/**
 * Chroma 引擎模块 -- HTTP REST 向量数据库（连接参数：url/token/collection）。
 * <p>
 * 探活采用最严格验证：完整构建 {@link ChromaVectorStore}（连库建 collection）+ 用当前 embedding 模型真实 embed 一条 +
 * delete 清理 -- 证明「Chroma 可达 + embedding 可用 + 读写全链路」成立，而非仅 ping 通服务。 客户端统一经
 * {@link ChromaClientFactory} 构建（与 build 同源，避免连接参数装配分叉）。
 * </p>
 */
@Slf4j
@Component
public class ChromaEngineModule implements MemoryStoreEngineModule {

	/** collection 默认名（对齐 yml engine-params.chroma.collection 默认值） */
	private static final String DEFAULT_COLLECTION = "memory";

	/** 探活文档 id 前缀（随机，避免与既有文档碰撞；探活后即删除） */
	private static final String PROBE_ID_PREFIX = "memory-probe-";

	private final ChromaClientFactory chromaClientFactory;

	public ChromaEngineModule(ChromaClientFactory chromaClientFactory) {
		this.chromaClientFactory = chromaClientFactory;
	}

	@Override
	public VectorStoreEngine engine() {
		return VectorStoreEngine.CHROMA;
	}

	@Override
	public List<EngineParamMeta> paramSchema() {
		return List.of(
				new EngineParamMeta("url", "Chroma 服务地址", "", "如 http://localhost:8000，engine=chroma 时必填，保存前探活验证"),
				new EngineParamMeta("token", "Chroma API Token", "", "Chroma 静态 API Token，无鉴权/仅本机可留空"),
				new EngineParamMeta("collection", "collection 名称", "memory", "Chroma collection 名，留空用默认 memory"));
	}

	@Override
	public MemoryStore build(EmbeddingModel embeddingModel, Map<String, String> params) {
		String url = params.get("url");
		if (!StringUtils.hasText(url)) {
			// fail-fast：engine=chroma 但 url 缺失。PATCH 路径已由探活拦截；此处兜底启动/异常配置场景
			throw new IllegalStateException("向量引擎为 chroma 但未配置连接参数 engineParams.chroma.url，请先配置 Chroma 服务地址");
		}
		ChromaApi api = chromaClientFactory.create(url, params.get("token"));
		return new ChromaMemoryStore(api, embeddingModel, collectionOf(params));
	}

	@Override
	public void probe(EmbeddingModel embeddingModel, Map<String, String> params) {
		if (!StringUtils.hasText(params.get("url"))) {
			throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE, "Chroma 服务地址(url)未配置");
		}
		if (embeddingModel == null) {
			// 有意取舍（最严格边界）：模型未配置或不可用时判 Chroma 不可用，确保切换后功能端到端可用
			throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE,
					"未配置 embedding 模型，无法验证 Chroma 存储（可先在记忆配置中选择向量化模型）");
		}
		String collection = collectionOf(params);
		String probeId = PROBE_ID_PREFIX + UUID.randomUUID();
		try {
			ChromaVectorStore store = ChromaVectorStore
				.builder(chromaClientFactory.create(params.get("url"), params.get("token")), embeddingModel)
				.collectionName(collection)
				.initializeSchema(true)
				.initializeImmediately(true)
				.build();
			// 真 embed 写入一条 + 删除清理，证明「Chroma 可达 + embedding 可用 + 读写全链路」成立
			store.add(List.of(Document.builder().id(probeId).text("memory store probe").build()));
			store.delete(List.of(probeId));
			log.info("[MEMORY-STORE] Chroma 存储引擎探活通过: url={}, collection={}", params.get("url"), collection);
		}
		catch (RuntimeException e) {
			log.warn("[MEMORY-STORE] Chroma 存储引擎探活失败: url={}, collection={}, error={}", params.get("url"), collection,
					e.getMessage(), e);
			throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE, "连接 Chroma 失败: " + safeReason(e), e);
		}
	}

	/** collection 参数取值（空时用默认 memory） */
	private String collectionOf(Map<String, String> params) {
		return StringUtils.hasText(params.get("collection")) ? params.get("collection") : DEFAULT_COLLECTION;
	}

	/** 提取可展示的失败原因（避免把内部堆栈/完整异常链抛给前端，仅取根因摘要） */
	private String safeReason(Throwable e) {
		Throwable root = e;
		while (root.getCause() != null && root.getCause() != root) {
			root = root.getCause();
		}
		String msg = root.getMessage();
		return StringUtils.hasText(msg) ? msg : root.getClass().getSimpleName();
	}

}