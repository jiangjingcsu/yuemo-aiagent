package com.yuemo.ai.chat.infrastructure.memory.engine;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.milvus.client.MilvusServiceClient;
import io.milvus.param.ConnectParam;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.milvus.MilvusVectorStore;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.infrastructure.memory.store.MemoryStore;
import com.yuemo.ai.chat.infrastructure.memory.store.MilvusMemoryStore;

import lombok.extern.slf4j.Slf4j;

/**
 * Milvus 引擎模块 -- gRPC 向量数据库（连接参数：url/username/password/collection）。
 * <p>
 * 与 Chroma 模块的关键差异：gRPC 长连接是资源（探活/构建后需 close 释放，避免泄漏 channel）； 探活文档 id 受 doc_id
 * VarChar(36) 上限约束，用 32 位 hex（UUID 去横线）。
 * </p>
 */
@Slf4j
@Component
public class MilvusEngineModule implements MemoryStoreEngineModule {

	/** collection 默认名（对齐 yml engine-params.milvus.collection 默认值） */
	private static final String DEFAULT_COLLECTION = "memory";

	/** Milvus 默认 gRPC 端口（url 未带端口时的兜底） */
	private static final int DEFAULT_PORT = 19530;

	@Override
	public VectorStoreEngine engine() {
		return VectorStoreEngine.MILVUS;
	}

	@Override
	public List<EngineParamMeta> paramSchema() {
		return List.of(
				new EngineParamMeta("url", "Milvus 服务地址", "http://localhost:19530",
						"如 http://localhost:19530，engine=milvus 时必填，保存前探活验证"),
				new EngineParamMeta("username", "Milvus 用户名", "", "Milvus 认证用户名（如 root），无鉴权可留空"),
				new EngineParamMeta("password", "Milvus 密码", "", "Milvus 认证密码，无鉴权可留空"),
				new EngineParamMeta("collection", "collection 名称", "memory", "Milvus collection 名，留空用默认 memory"));
	}

	@Override
	public MemoryStore build(EmbeddingModel embeddingModel, Map<String, String> params) {
		if (!StringUtils.hasText(params.get("url"))) {
			throw new IllegalStateException("向量引擎为 milvus 但未配置连接参数 engineParams.milvus.url，请先配置 Milvus 服务地址");
		}
		return new MilvusMemoryStore(createClient(params), embeddingModel, collectionOf(params));
	}

	@Override
	public void probe(EmbeddingModel embeddingModel, Map<String, String> params) {
		if (!StringUtils.hasText(params.get("url"))) {
			throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE, "Milvus 服务地址(url)未配置");
		}
		if (embeddingModel == null) {
			// 最严格边界（与 chroma 对齐）：模型未配置时判不可用，确保切换后功能端到端可用
			throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE,
					"未配置 embedding 模型，无法验证 Milvus 存储（可先在记忆配置中选择向量化模型）");
		}
		MilvusServiceClient client = createClient(params);
		try {
			MilvusVectorStore store = MilvusVectorStore.builder(client, embeddingModel)
				.collectionName(collectionOf(params))
				.initializeSchema(true)
				.build();
			// 显式触发建库（collection/索引/load），证明「Milvus 可达」
			store.afterPropertiesSet();
			// 探活 id 受 doc_id VarChar(36) 上限约束：32 位 hex（UUID 去横线）
			String probeId = UUID.randomUUID().toString().replace("-", "");
			store.add(List.of(Document.builder().id(probeId).text("memory store probe").build()));
			store.delete(List.of(probeId));
			log.info("[MEMORY-STORE] Milvus 存储引擎探活通过: url={}, collection={}", params.get("url"), collectionOf(params));
		}
		catch (Exception e) {
			log.warn("[MEMORY-STORE] Milvus 存储引擎探活失败: url={}, error={}", params.get("url"), e.getMessage(), e);
			throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE, "连接 Milvus 失败: " + safeReason(e), e);
		}
		finally {
			// gRPC 长连接是资源：探活结束即释放
			client.close();
		}
	}

	/** 从 url 参数构建 gRPC 客户端（http/https 前缀解析出 host/port/secure；未带端口用默认 19530） */
	private MilvusServiceClient createClient(Map<String, String> params) {
		String url = params.get("url");
		boolean secure = url.startsWith("https://");
		String hostPort = url.replaceFirst("^https?://", "").replaceFirst("/$", "");
		String host = hostPort.split(":")[0];
		int port = hostPort.contains(":") ? Integer.parseInt(hostPort.split(":")[1]) : DEFAULT_PORT;
		ConnectParam.Builder builder = ConnectParam.newBuilder().withHost(host).withPort(port).withSecure(secure);
		if (StringUtils.hasText(params.get("username"))) {
			builder.withAuthorization(params.get("username"), params.get("password"));
		}
		return new MilvusServiceClient(builder.build());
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