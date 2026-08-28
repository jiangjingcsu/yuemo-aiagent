package com.yuemo.ai.chat.infrastructure.memory.store;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.port.memory.MemoryVectorStoreAdminPort;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;
import com.yuemo.ai.chat.infrastructure.memory.engine.MemoryStoreEngines;
import com.yuemo.ai.chat.infrastructure.memory.registry.EmbeddingProviderRegistry;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * 记忆向量存储管理器 — SimpleVectorStore + JSON 文件持久化 + embedding 模型热切换。
 * <p>
 * 取代原静态 {@code @Bean}：构建/重建后经 {@link MemoryStoreRegistry#replace} 更新当前 store，状态与落盘路径
 * 统一由 {@link MemoryStoreRegistry} 持有（{@code AtomicVectorStoreWriter} 落盘与
 * {@code SpringAiVectorMemoryRepository} 读写经 registry 读取，三者单向依赖 registry，无循环依赖）。持久化路径来自
 * {@link BusinessConfigHolder} 合并后的 memory 段（默认 {@code ~/.yuemoagent/memory}）。
 * </p>
 * <p>
 * <b>模型签名 sidecar</b>：在向量库文件同目录维护 {@code vector-store.model} 侧车文件，记录生成当前
 * vector-store.json 的 embedding 模型签名（{@code providerKey|modelKey}）。启动/热切换时据此判断「新模型是否与
 * 生成当前记忆的模型相同」——相同则无需重建。
 * </p>
 * <p>
 * <b>reload 两道闸门</b>（对齐「同模型免重建 + 新模型先探活」要求）：
 * </p>
 * <ol>
 * <li>闸门一（同模型判断）：目标签名 == sidecar 签名 → 跳过重建（仅刷新模型实例）</li>
 * <li>闸门二（可用性探活）：调 {@code EmbeddingProviderRegistry.reloadAndProbe()} 重建全部实例并探活默认模型，
 * 失败抛异常保留旧模型旧索引</li>
 * </ol>
 * <p>
 * 两道闸门均通过后：新模型建新 store → 旧文档全量重嵌入 → 替换 currentStore → 持久化到文件 → 更新 sidecar。
 * 重建全程在内存完成，旧 store 在替换前保持可用，失败不影响现有召回。
 * </p>
 * <p>
 * <b>自动重新向量化开关</b>（memory.autoRevectorizeOnModelChange，默认开启）：模型签名变化时是否对全部旧文档
 * 重新向量化。开启（默认）走上述「全量重嵌入」路径，保证所有记忆处于同一向量空间、检索语义一致；关闭时切换模型
 * 生效但<b>保留旧向量</b>（旧文档沿用旧模型生成的向量，经 save/load 迁移到新 store，后续新增记忆用新模型
 * 向量化），适合新模型不可用或耗时敏感等场景，代价是可能产生混合向量空间、降低检索质量。
 * </p>
 * <p>
 * <b>未选择 embedding 模型</b>（memory.embeddingModel/providers 缺失）：init 时跳过向量库初始化
 * （currentStore 为 null），记忆向量功能不启用 —— 由 {@code SpringAiVectorMemoryRepository}（写抛异常）与
 * {@code ToolReachabilityAnalyser}（记忆不可达）各自降级。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["@PostConstruct init()"] --> B{"getSelectedEmbeddingModel() == null?"}
 *     B -- 是 --> C["记忆向量功能未启用（currentStore=null）"]
 *     B -- 否 --> D["buildStore(当前模型) + load 文件"]
 *     D --> E{"sidecar 存在且 != 当前签名?"}
 *     E -- 否 --> F["写 sidecar（首启/同模型）"]
 *     E -- 是 --> G{"autoRevectorizeOnModelChange?"}
 *     G -- 是 --> H["用当前模型重嵌入全部旧文档"]
 *     H --> F
 *     G -- 否 --> I["保留文件旧向量（切换模型）"]
 *     I --> F
 *     F --> J["storeRegistry.replace(store)"]
 *     K["embedding 配置变更 → reload()"] --> L["reloadAndProbe() 刷新实例+探活选择模型"]
 *     L -- 失败 --> M["保留旧模型旧索引"]
 *     L -- 通过 --> N{"目标签名 == sidecar?"}
 *     N -- 是 --> O["跳过索引重建"]
 *     N -- 否 --> P{"autoRevectorizeOnModelChange?"}
 *     P -- 是 --> Q["新模型建新 store + 全量重嵌入"]
 *     P -- 否 --> R["新模型建新 store + 保留旧向量（save/load 迁移）"]
 *     Q --> S["storeRegistry.replace(新 store) + 持久化 + 写 sidecar"]
 *     R --> S
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class MemoryVectorStoreConfig implements MemoryVectorStoreAdminPort {

	private final BusinessConfigHolder configHolder;

	private final EmbeddingProviderRegistry embeddingRegistry;

	/** 当前存储状态持有者（构建/重建后经 {@link #replace} 更新；落盘与读写经其读取） */
	private final MemoryStoreRegistry storeRegistry;

	/** 原子写入器（无循环依赖，直接注入；file 引擎落盘走 registry.storeFile） */
	private final AtomicVectorStoreWriter atomicWriter;

	/** 向量引擎模块注册表（按引擎查表分发构建，不感知具体引擎） */
	private final MemoryStoreEngines engines;

	/**
	 * reload 串行化锁（ReentrantLock：虚拟线程池下 synchronized 持锁阻塞会 pin 载体线程）。
	 * <p>
	 * ponytail: 全局锁天花板 —— 热切换是低频操作（仅配置 PATCH 触发），全量重嵌入期间读操作走旧 store 引用不受影响；
	 * 若未来出现高频并发切换需求，可引入双缓冲读锁细化。
	 * </p>
	 */
	private final ReentrantLock reloadLock = new ReentrantLock();

	public MemoryVectorStoreConfig(BusinessConfigHolder configHolder, EmbeddingProviderRegistry embeddingRegistry,
			MemoryStoreRegistry storeRegistry, AtomicVectorStoreWriter atomicWriter, MemoryStoreEngines engines) {
		this.configHolder = configHolder;
		this.embeddingRegistry = embeddingRegistry;
		this.storeRegistry = storeRegistry;
		this.atomicWriter = atomicWriter;
		this.engines = engines;
	}

	/**
	 * 启动初始化：以 memory.embeddingModel 选择的模型建 store，从文件恢复数据；若 sidecar 记录的模型与当前模型不一致
	 * （配置在重启前已改且未热切换），启动时即用当前模型重嵌入全部旧文档，保证向量空间一致。 未选择 embedding 模型
	 * （memory.embeddingModel/providers 缺失）时跳过初始化，记忆向量功能不启用。
	 */
	@PostConstruct
	void init() {
		if (storageMode() == MemoryStorageMode.DOCUMENT) {
			// 文档型范式存文档本身、零 embedding 依赖，不初始化向量库；由 DocumentMemory 等文档分支承载
			log.info("[MEMORY] 文档型存储模式（storageMode=document），跳过向量库初始化");
			return;
		}
		EmbeddingModel model = embeddingRegistry.getSelectedEmbeddingModel();
		if (model == null) {
			log.warn("[MEMORY] 未配置 embedding 模型（memory.embeddingModel/providers 缺失），记忆向量功能未启用");
			return;
		}
		MemoryStore store = buildStore(model);
		if (store.selfPersisting()) {
			// 服务端引擎（如 Chroma/Milvus）：数据在服务端，无需磁盘恢复；补写 sidecar 基线（当前模型签名），
			// 使后续 reload 的「模型变化」判定准确（否则 storedSig 恒为 null，每次切换模型都重复判定变化）
			writeSidecar(currentSignature());
		}
		else {
			// 本地引擎：从 JSON 文件恢复 + 按 sidecar 模型签名决定是否重嵌入
			initLocalStore(store);
		}
		storeRegistry.replace(store);
	}

	/**
	 * 本地引擎启动初始化：从 JSON 文件恢复 + 按 sidecar 模型签名决定是否重嵌入。
	 * @param store 本地引擎 store（已由 buildStore 创建）
	 */
	private void initLocalStore(MemoryStore store) {
		String targetSig = currentSignature();
		String storedSig = readSidecar();
		File storeFile = storeRegistry.storeFile();
		if (storeFile.exists()) {
			try {
				store.restoreFrom(storeFile);
				log.info("[MEMORY] 向量存储已从文件恢复: {}", storeFile.getAbsolutePath());
			}
			catch (Exception e) {
				log.warn("[MEMORY] 向量存储文件损坏，将以空库启动: {}", e.getMessage());
			}
		}
		else {
			log.info("[MEMORY] 向量存储初始化（空库）: {}", storeFile.getAbsolutePath());
		}

		// 首启/首次升级无 sidecar（storedSig==null）视为同模型，仅补写 sidecar，避免无谓全量重嵌入
		boolean needReEmbed = storedSig != null && !storedSig.equals(targetSig);
		if (needReEmbed) {
			try {
				// source=null：store 已从磁盘 load 旧向量，开关开启时全量重嵌入、关闭时天然保留旧向量
				rebuildAndMark(store, null, storedSig, targetSig);
			}
			catch (Exception e) {
				// 重嵌入失败（如本地 Ollama 未启动）：保留文件中的旧索引，且不更新 sidecar（仍为旧签名），
				// 仅告警不中断启动；下次启动时若目标模型可用将再次触发重嵌入自愈
				log.warn("[MEMORY] 启动重嵌入失败，保留旧索引，下次启动将重试: {}", e.getMessage());
			}
		}
		else {
			// 同模型/首启：仅补写 sidecar 基线，无需重建
			writeSidecar(targetSig);
		}
	}

	/**
	 * 热切换 embedding 模型并重建向量索引（两道闸门）。
	 * <p>
	 * 探活只验证单条文本，全量重嵌入（逐文档 embed）可能中途失败：此时回滚注册中心生效模型/签名到旧值，保持 currentStore（旧 store）与
	 * effectiveModel（旧模型）引用一致，「旧模型+旧索引」真实成立，下次启动再自愈。
	 * </p>
	 * @return 是否实际重建索引；未配置模型或同模型（闸门一不通过）时返回 false
	 */
	@Override
	public boolean reload() {
		reloadLock.lock();
		try {
			if (storageMode() == MemoryStorageMode.DOCUMENT) {
				// 文档型范式不建/不重建向量库，直接返回
				log.info("[MEMORY] 文档型存储模式（storageMode=document），跳过向量库重建");
				return false;
			}
			// 记录当前生效模型/签名，供重嵌入中途失败时回滚，保证「旧模型+旧索引」引用一致
			EmbeddingModel oldModel = embeddingRegistry.getSelectedEmbeddingModel();
			String oldSig = embeddingRegistry.currentSignature();

			// 闸门二（先探活）：重建全部模型实例并探活默认模型，失败抛异常保留旧模型旧索引
			EmbeddingModel newModel = embeddingRegistry.reloadAndProbe();
			if (newModel == null) {
				log.warn("[MEMORY] 未配置 embedding 模型，跳过索引重建");
				return false;
			}
			String targetSig = embeddingRegistry.currentSignature();
			String storedSig = readSidecar();
			if (targetSig.equals(storedSig)) {
				log.info("[MEMORY] embedding 模型未变化，跳过索引重建（实例已刷新）: {}", targetSig);
				return false;
			}
			MemoryStore newStore = buildStore(newModel);
			MemoryStore oldStore = storeRegistry.currentStore();
			try {
				// 统一重建入口：本地引擎全量重嵌入/向量迁移；服务端引擎 exportAll 为空 -> 等价「仅写 sidecar」
				// （对齐「服务端引擎不参与模型重嵌入」语义；从服务端引擎切到本地引擎时目标库为空，同样零迁移）
				rebuildAndMark(newStore, oldStore, storedSig, targetSig);
			}
			catch (Exception e) {
				// 探活仅验证单条文本，全量重嵌入（逐文档 embed）可能中途失败：回滚注册中心生效模型/签名到旧值，
				// 保持 currentStore（旧 store）与 effectiveModel（旧模型）引用一致，下次启动再自愈
				embeddingRegistry.restoreEffective(oldModel, oldSig);
				throw e;
			}
			if (oldStore != null) {
				// 释放被替换引擎持有的资源（gRPC 连接等；本地/HTTP 引擎 no-op）
				oldStore.close();
			}
			storeRegistry.replace(newStore);
			// 仅本地引擎需要持久化落盘；服务端引擎数据在服务端
			if (!newStore.selfPersisting()) {
				atomicWriter.forceFlush();
			}
			log.info("[MEMORY] embedding 模型切换并重建索引完成: {} → {}", storedSig, targetSig);
			return true;
		}
		catch (Exception e) {
			log.error("[MEMORY] embedding 模型切换失败，保留旧模型与旧索引: {}", e.getMessage(), e);
			return false;
		}
		finally {
			reloadLock.unlock();
		}
	}

	/**
	 * 按当前配置的存储引擎类型构建 store（经引擎模块注册表分发，不感知具体引擎）。
	 * @param embeddingModel 当前生效的 embedding 模型
	 */
	private MemoryStore buildStore(EmbeddingModel embeddingModel) {
		VectorStoreEngine engine = vectorEngine();
		return engines.of(engine).build(embeddingModel, vectorEngineParams(engine.code()));
	}

	/** 当前存储范式（memory.storageMode；默认 vector） */
	private MemoryStorageMode storageMode() {
		var memory = configHolder.current().memory();
		MemoryStorageMode v = memory != null ? memory.storageMode() : null;
		return v != null ? v : MemoryStorageMode.VECTOR;
	}

	/** 当前向量库引擎（memory.vectorStore.engine；默认 file） */
	private VectorStoreEngine vectorEngine() {
		var memory = configHolder.current().memory();
		VectorStoreEngine v = memory != null && memory.vectorStore() != null ? memory.vectorStore().engine() : null;
		return v != null ? v : VectorStoreEngine.FILE;
	}

	/** 当前引擎连接参数袋（memory.vectorStore.engineParams.<engine>；未配置时为空 Map） */
	private Map<String, String> vectorEngineParams(String engineCode) {
		var memory = configHolder.current().memory();
		if (memory == null || memory.vectorStore() == null || memory.vectorStore().engineParams() == null) {
			return Map.of();
		}
		return memory.vectorStore().engineParams().getOrDefault(engineCode, Map.of());
	}

	/**
	 * 存储引擎热切换（对齐「配置保存时即切」）：按新 vectorStore.engine 构建新引擎并替换 currentStore。
	 * <p>
	 * 探活在配置写入前已由 {@code MemoryStoreProbe#validateAndProbe} 把关（失败不写配置），故此处不再重复探活， 仅负责构建 +
	 * 原子替换。文件↔Chroma 切换的同引擎数据用同一 embedding 模型并复用 sidecar 签名；
	 * Chroma↔文件切换按「最小改动」约定不做跨引擎数据迁移（Chroma 数据在服务端、文件库从空启动）。
	 * </p>
	 * @return 是否切换成功
	 */
	@Override
	public boolean switchStore() {
		reloadLock.lock();
		try {
			if (storageMode() == MemoryStorageMode.DOCUMENT) {
				// 文档型范式不建/不切向量库，直接返回
				log.info("[MEMORY] 文档型存储模式（storageMode=document），跳过存储引擎切换");
				return false;
			}
			EmbeddingModel model = embeddingRegistry.getSelectedEmbeddingModel();
			if (model == null) {
				log.warn("[MEMORY] 未配置 embedding 模型，跳过存储引擎切换");
				return false;
			}
			MemoryStore newStore = buildStore(model);
			if (newStore.selfPersisting()) {
				// 服务端引擎：补写 sidecar 基线（当前模型签名），供后续 reload 判定模型变化
				writeSidecar(currentSignature());
			}
			else {
				// 本地引擎启动需从磁盘恢复 + 写 sidecar 基线
				initLocalStore(newStore);
			}
			MemoryStore oldStore = storeRegistry.currentStore();
			if (oldStore != null) {
				// 释放被替换引擎持有的资源（gRPC 连接等；本地/HTTP 引擎 no-op）
				oldStore.close();
			}
			storeRegistry.replace(newStore);
			if (!newStore.selfPersisting()) {
				atomicWriter.forceFlush();
			}
			log.info("[MEMORY] 存储引擎热切换完成: engine={}", vectorEngine().code());
			return true;
		}
		catch (Exception e) {
			log.error("[MEMORY] 存储引擎切换失败，保留旧引擎: {}", e.getMessage(), e);
			return false;
		}
		finally {
			reloadLock.unlock();
		}
	}

	/** 自动重新向量化开关是否开启（memory.autoRevectorizeOnModelChange；null 视为开启，默认 true） */
	private boolean autoRevectorize() {
		Boolean flag = configHolder.current().memory().autoRevectorizeOnModelChange();
		return flag == null || flag;
	}

	/**
	 * 按自动重新向量化开关，将 source 文档重嵌入/迁移到 target 并更新 sidecar 签名（init/reload 共用决策骨架）。
	 * <p>
	 * 开关开启：source 文档用 target 的模型全量重新向量化（source 为服务端引擎时 exportAll 为空，等价跳过）；
	 * 开关关闭：保留旧向量迁移（source 不支持本地快照的服务端引擎无需迁移，向量保留在服务端）； source==null 表示 target 已自含旧向量（init
	 * 从磁盘 load 场景），仅写 sidecar。
	 * </p>
	 */
	private void rebuildAndMark(MemoryStore target, MemoryStore source, String storedSig, String targetSig) {
		if (autoRevectorize()) {
			log.info("[MEMORY] 检测到 embedding 模型变化，全量重新向量化: {} → {}", storedSig, targetSig);
			reEmbed(target, source != null ? source : target);
		}
		else {
			log.info("[MEMORY] 自动重新向量化开关已关闭，保留旧向量并切换模型: {} → {}", storedSig, targetSig);
			if (source != null) {
				migratePreservingVectors(source, target);
			}
		}
		writeSidecar(targetSig);
	}

	/**
	 * 将 source 的全部文档写入 target（add 内部调 embeddingModel.embed 覆盖同 id）；source==target
	 * 表示自身重向量化。服务端引擎 exportAll 为空列表时零操作。
	 */
	private void reEmbed(MemoryStore target, MemoryStore source) {
		List<Document> docs = source.exportAll();
		if (!docs.isEmpty()) {
			target.add(docs);
		}
	}

	/**
	 * 将旧引擎的内容（含已计算向量）迁移到新引擎，不触发新模型重新向量化。
	 * <p>
	 * 经 JSON 临时快照迁移（exportTo/restoreTo 保留每个文档已计算的 embedding 向量），使新引擎持有旧向量 +
	 * 新模型；此后新增记忆用新模型向量化，旧记忆保持旧模型向量。source 不支持本地快照（服务端引擎）时无需迁移。 迁移失败（如临时文件 IO
	 * 异常）回退为全量重新向量化兜底，保证数据不丢。
	 * </p>
	 */
	private void migratePreservingVectors(MemoryStore from, MemoryStore to) {
		File tmp = null;
		try {
			tmp = File.createTempFile("yuemo-vector-migrate", ".json");
			if (from.exportTo(tmp)) {
				to.restoreFrom(tmp);
			}
		}
		catch (Exception e) {
			log.warn("[MEMORY] 保留旧向量迁移失败，回退为全量重新向量化: {}", e.getMessage());
			to.add(from.exportAll());
		}
		finally {
			if (tmp != null) {
				tmp.delete();
			}
		}
	}

	/** 当前生效的 embedding 模型签名（providerKey|modelKey，构成向量语义标识） */
	private String currentSignature() {
		return embeddingRegistry.currentSignature();
	}

	private File getSidecarFile() {
		return new File(storeRegistry.storeFile().getParentFile(), "vector-store.model");
	}

	/** 读取 sidecar 记录的模型签名；文件不存在/读取失败返回 null */
	private String readSidecar() {
		File sidecar = getSidecarFile();
		if (!sidecar.exists()) {
			return null;
		}
		try {
			return Files.readString(sidecar.toPath()).trim();
		}
		catch (IOException e) {
			log.warn("[MEMORY] 读取模型签名失败（按无签名处理）: {}", e.getMessage());
			return null;
		}
	}

	private void writeSidecar(String signature) {
		try {
			Files.writeString(getSidecarFile().toPath(), signature, StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			log.warn("[MEMORY] 写入模型签名失败（不影响本次切换，下次启动将重嵌入兜底）: {}", e.getMessage());
		}
	}

}
