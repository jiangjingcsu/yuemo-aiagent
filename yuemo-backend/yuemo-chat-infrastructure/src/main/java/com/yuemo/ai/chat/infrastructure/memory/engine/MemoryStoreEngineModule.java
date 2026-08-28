package com.yuemo.ai.chat.infrastructure.memory.engine;

import java.util.List;
import java.util.Map;

import org.springframework.ai.embedding.EmbeddingModel;

import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.infrastructure.memory.store.MemoryStore;

/**
 * 向量存储引擎模块 -- 单一引擎的装配/探活/参数元数据收敛点（file/chroma/milvus 各一实现）。
 * <p>
 * 设计动机：引擎的全部专属知识（连接参数 schema、如何构建、如何探活）只在本接口实现内出现一次， domain
 * 配置模型（ChatSettings.VectorStoreSection.engineParams）与编排器（MemoryVectorStoreConfig/
 * MemoryStoreProbe/ChatSettingsMetadataProvider）经本接口多态分发，不感知具体引擎 -- 新增引擎 = 枚举加常量 +
 * 本接口加实现，零散布式修改。
 * </p>
 */
public interface MemoryStoreEngineModule {

	/** 本模块服务的引擎枚举值 */
	VectorStoreEngine engine();

	/**
	 * 引擎连接参数 schema（驱动前端字段元数据注册与探活目标合并；本地引擎如 file 返回空列表）。
	 * <p>
	 * 参数键约定全小写单词（如 url/token/collection），与 yml engine-params 绑定、settings.json 存储、 PATCH
	 * 扁平路径三方共用同一键名。
	 * </p>
	 */
	List<EngineParamMeta> paramSchema();

	/**
	 * 按连接参数构建引擎实例。
	 * @param embeddingModel 当前生效的 embedding 模型
	 * @param params 合并后的连接参数（build 场景来自 configHolder.current()，键为参数名）
	 * @throws IllegalStateException 必填参数缺失（fail-fast，兜底启动/异常配置场景；PATCH 路径已由探活拦截）
	 */
	MemoryStore build(EmbeddingModel embeddingModel, Map<String, String> params);

	/**
	 * 端到端探活（PATCH 写盘前验证，失败抛 BusinessException 不写盘）。
	 * <p>
	 * 无外部依赖的引擎（file）为 no-op；有连接参数的引擎应做最严格验证：建库 + 真 embed 写入一条 + 删除清理。 embeddingModel 为
	 * null 时（模型未配置）由需要它的引擎抛业务异常。
	 * </p>
	 */
	void probe(EmbeddingModel embeddingModel, Map<String, String> params);

}