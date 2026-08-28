package com.yuemo.ai.chat.infrastructure.memory.engine;

import java.util.List;
import java.util.Map;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.infrastructure.memory.store.AccessibleSimpleVectorStore;
import com.yuemo.ai.chat.infrastructure.memory.store.MemoryStore;

/**
 * file 引擎模块 -- 本地 JSON 文件引擎（默认，无外部依赖）。
 * <p>
 * 落盘/恢复/重嵌入由编排层经 MemoryStore 能力契约驱动（selfPersisting=false）。
 * </p>
 */
@Component
public class FileEngineModule implements MemoryStoreEngineModule {

	@Override
	public VectorStoreEngine engine() {
		return VectorStoreEngine.FILE;
	}

	@Override
	public List<EngineParamMeta> paramSchema() {
		return List.of();
	}

	@Override
	public MemoryStore build(EmbeddingModel embeddingModel, Map<String, String> params) {
		return new AccessibleSimpleVectorStore(embeddingModel);
	}

	@Override
	public void probe(EmbeddingModel embeddingModel, Map<String, String> params) {
		// 本地 JSON 文件引擎无外部依赖，无需探活（也承担「切回 file 不被故障引擎阻塞」的逃生路径语义）
	}

}