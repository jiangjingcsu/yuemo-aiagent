package com.yuemo.ai.chat.infrastructure.memory.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.yuemo.ai.chat.domain.enums.DocumentFormat;
import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection.DocumentStore;
import com.yuemo.ai.chat.domain.port.gateway.MemoryStoreProbePort;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;
import com.yuemo.ai.chat.infrastructure.memory.engine.MemoryStoreEngines;
import com.yuemo.ai.chat.infrastructure.memory.registry.EmbeddingProviderRegistry;

import lombok.extern.slf4j.Slf4j;

/**
 * 记忆存储引擎探活器 —— 用户 PATCH memory 段切换存储类型时，在<b>写盘之前</b>验证新引擎端到端可用。
 * <p>
 * 实现 {@link MemoryStoreProbePort} 端口：{@code BusinessConfigHolder} 经端口（配合
 * {@code ObjectProvider} 按需获取）依赖本类，避免直接依赖具体实现导致的构造器循环依赖。
 * </p>
 * <p>
 * 设计要点（对齐「先验证后写入」：探活失败则不写盘、回退保留旧配置）：
 * <ul>
 * <li>在两类场景探活：(1) PATCH 显式切换存储引擎（vectorStore.engine）；(2) 未切换但修改了当前生效引擎的连接参数
 * （vectorStore.engineParams.*）——两者都意味着运行时要换新连接，需先验后写。</li>
 * <li>探活经 {@link MemoryStoreEngines} 按目标引擎模块分发：无外部依赖的引擎（file）为 no-op，
 * 有连接参数的引擎（chroma/milvus）由模块做最严格验证（建库 + 真 embed 写入一条 + 删除清理）。</li>
 * <li>失败抛 {@link BusinessException}{@code MEMORY_STORE_UNAVAILABLE}，由调用方
 * （{@code BusinessConfigHolder.patchSegment}）中止写盘，前端经 {@code GlobalExceptionHandler} 收到
 * 422 与中文原因。</li>
 * </ul>
 * </p>
 */
@Slf4j
@Component
public class MemoryStoreProbe implements MemoryStoreProbePort {

	private final EmbeddingProviderRegistry embeddingRegistry;

	private final BusinessConfigHolder configHolder;

	private final MemoryStoreEngines engines;

	public MemoryStoreProbe(EmbeddingProviderRegistry embeddingRegistry, BusinessConfigHolder configHolder,
			MemoryStoreEngines engines) {
		this.embeddingRegistry = embeddingRegistry;
		this.configHolder = configHolder;
		this.engines = engines;
	}

	/**
	 * 校验并探活 PATCH 中声明的存储引擎；不通过抛 {@link BusinessException}，由调用方中止写盘。
	 * <p>
	 * 两类场景触发探活（都意味着运行时要换新连接）：
	 * </p>
	 * <ul>
	 * <li>{@code vectorStore.engine} 被显式切换引擎：切库前必须先验新库可达。</li>
	 * <li>未切换但 PATCH 修改了目标（当前生效）引擎的连接参数（vectorStore.engineParams.*）：改连接前必须先验新连接可达，
	 * 避免「写盘但运行时直连不可用」。</li>
	 * </ul>
	 * <p>
	 * 探活经 {@link MemoryStoreEngines} 按目标引擎模块分发：无外部依赖的引擎（file）为 no-op，天然保留 「切回 file
	 * 不被故障引擎阻塞」的逃生路径。
	 * </p>
	 * @param patches memory 段 PATCH 字段路径→值（null 值表示删除字段回退 yml 默认）
	 */
	public void validateAndProbe(Map<String, Object> patches) {
		if (patches == null || patches.isEmpty()) {
			return;
		}
		if (switchingToDocument(patches)) {
			// 文档型范式：无需 embedding/引擎，仅校验文档存储目录可达可写，不探活
			validateDocumentStore(patches);
			return;
		}
		VectorStoreEngine patchEngine = parseEngine(patches);
		// 目标引擎 = patches 显式指定 或 当前生效引擎（未指定时）
		VectorStoreEngine targetEngine = patchEngine != null ? patchEngine : currentEngine();
		boolean engineSwitched = patchEngine != null;
		// 仅当「切换引擎」或「动了目标引擎的连接参数」才探活；无外部依赖引擎（file）的 probe 为 no-op，
		// 天然保留「切回 file 不被故障引擎阻塞」的逃生路径
		if (!engineSwitched && !touchesEngineParams(patches, targetEngine)) {
			return;
		}
		engines.of(targetEngine)
			.probe(embeddingRegistry.getSelectedEmbeddingModel(), effectiveParams(patches, targetEngine));
	}

	/** 当前生效的存储引擎（memory.vectorStore.engine；默认 file，由 yml 默认值或先前覆盖项决定） */
	private VectorStoreEngine currentEngine() {
		var memory = configHolder.current() != null ? configHolder.current().memory() : null;
		VectorStoreEngine st = memory != null && memory.vectorStore() != null ? memory.vectorStore().engine() : null;
		return st != null ? st : VectorStoreEngine.FILE;
	}

	/** 解析 PATCH 中的向量引擎值；未含该字段返回 null；非法值抛业务异常（fail-fast，不写盘） */
	private VectorStoreEngine parseEngine(Map<String, Object> patches) {
		String raw = readString(patches, "vectorStore.engine");
		if (raw == null) {
			return null;
		}
		try {
			return VectorStoreEngine.fromCode(raw);
		}
		catch (IllegalArgumentException e) {
			throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE, e.getMessage(), e);
		}
	}

	/**
	 * PATCH 目标是否切换为文档型范式（按「目标生效范式」分流，而非 patches 是否提到 documentStore.*）。
	 * <p>
	 * 回归 bug：原实现用 {@code documentStore.} 前缀判断，而前端 saveMemory 全量提交时总是携带
	 * documentStore.format/storePath（即使当前是 vector 模式），导致 vector 模式全量保存（如切 chroma）被误判为
	 * document 分支，绕过 chroma 探活、破坏「先验证后写入」契约。
	 * </p>
	 */
	private boolean switchingToDocument(Map<String, Object> patches) {
		return targetStorageMode(patches) == MemoryStorageMode.DOCUMENT;
	}

	/**
	 * 目标存储范式（对齐字段级合并语义）：patches.storageMode 覆盖 → null 删除回退 yml 默认 → 兜底当前生效值。
	 * <p>
	 * 与探活参数合并同源三源合并（patches 覆盖 -> yml 默认 -> 当前生效值）：前端全量提交（vector 模式带 documentStore.*
	 * 字段）时， 目标范式由 storageMode 字段决定，不因 documentStore.* 字段存在而误判为 document。
	 * </p>
	 */
	private MemoryStorageMode targetStorageMode(Map<String, Object> patches) {
		if (!patches.containsKey("storageMode")) {
			return currentStorageMode();
		}
		Object v = patches.get("storageMode");
		if (v == null) {
			return ymlStorageMode();
		}
		try {
			return MemoryStorageMode.fromCode(String.valueOf(v));
		}
		catch (IllegalArgumentException e) {
			throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE, e.getMessage(), e);
		}
	}

	/** 当前生效的存储范式（memory.storageMode；默认 vector，由 yml 默认值或先前覆盖项决定） */
	private MemoryStorageMode currentStorageMode() {
		var memory = configHolder.current() != null ? configHolder.current().memory() : null;
		MemoryStorageMode mode = memory != null ? memory.storageMode() : null;
		return mode != null ? mode : MemoryStorageMode.VECTOR;
	}

	/** yml 默认的存储范式（storageMode 被删除时回退用；yml 默认通常为 vector） */
	private MemoryStorageMode ymlStorageMode() {
		var memory = configHolder.ymlDefaults() != null ? configHolder.ymlDefaults().memory() : null;
		MemoryStorageMode mode = memory != null ? memory.storageMode() : null;
		return mode != null ? mode : MemoryStorageMode.VECTOR;
	}

	/**
	 * 校验文档型存储目录：格式白名单 + storePath 目录可建可写。
	 * <p>
	 * format 非空且非 {@code markdown} 视为不支持的格式，抛业务异常；storePath（patches 优先、否则当前生效值，
	 * 空时兜底家目录默认）目录不存在先创建，不可写则抛业务异常，不写盘。
	 * </p>
	 */
	private void validateDocumentStore(Map<String, Object> patches) {
		DocumentStore docStore = currentDocumentStore();
		DocumentFormat format = parseDocumentFormat(patches, docStore);
		if (format != null && format != DocumentFormat.MARKDOWN) {
			throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE,
					"文档型存储格式不支持: " + format.code() + "（仅支持 markdown）");
		}
		String patchedPath = patchOrCurrent(patches, "documentStore.storePath",
				docStore != null ? docStore.storePath() : null);
		String storePath = StringUtils.hasText(patchedPath) ? patchedPath : documentDefaultDir();
		try {
			Path dir = Path.of(storePath);
			Files.createDirectories(dir);
			if (!Files.isWritable(dir)) {
				throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE, "文档存储目录不可写: " + storePath);
			}
		}
		catch (IOException e) {
			throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE, "文档存储目录不可用: " + storePath + "（" + e + "）",
					e);
		}
		log.info("[MEMORY-STORE] 文档型存储校验通过: format={}, storePath={}",
				format != null ? format.code() : DocumentFormat.MARKDOWN.code(), storePath);
	}

	/**
	 * 解析 PATCH 中的文档格式；未含该字段或值为 null 时用当前生效值；非法值抛业务异常（fail-fast，不写盘）。
	 * @param current 当前生效的文档型子段（可为 null）
	 */
	private DocumentFormat parseDocumentFormat(Map<String, Object> patches, DocumentStore current) {
		if (!patches.containsKey("documentStore.format")) {
			return current != null ? current.format() : null;
		}
		Object v = patches.get("documentStore.format");
		if (v == null) {
			return current != null ? current.format() : null;
		}
		try {
			return DocumentFormat.fromCode(String.valueOf(v));
		}
		catch (IllegalArgumentException e) {
			throw new BusinessException(AppError.MEMORY_STORE_UNAVAILABLE, e.getMessage(), e);
		}
	}

	/** 当前生效的文档型子段（memory.documentStore；未配置时为 null） */
	private DocumentStore currentDocumentStore() {
		var memory = configHolder.current() != null ? configHolder.current().memory() : null;
		return memory != null ? memory.documentStore() : null;
	}

	/**
	 * 文档存储目录默认值（storePath 未配置时，对齐领域 {@link DocumentStore#defaultStorePath()} 默认）
	 */
	private String documentDefaultDir() {
		return DocumentStore.defaultStorePath();
	}

	/** 从 patches 取字段值；未含该字段时用当前生效值兜底（单值版，null 删除回退当前生效值） */
	private String patchOrCurrent(Map<String, Object> patches, String key, String current) {
		if (!patches.containsKey(key)) {
			return current;
		}
		Object v = patches.get(key);
		return v == null ? current : String.valueOf(v);
	}

	/** PATCH 是否修改了目标引擎的连接参数（任意 vectorStore.engineParams.<engine>.* 字段出现即视为改动） */
	private boolean touchesEngineParams(Map<String, Object> patches, VectorStoreEngine engine) {
		String prefix = "vectorStore.engineParams." + engine.code() + ".";
		return patches.keySet().stream().anyMatch(key -> key != null && key.startsWith(prefix));
	}

	/**
	 * 计算本次 PATCH 合并后目标引擎实际生效的连接参数（对齐 {@code patchSegmentAndSave} 的字段级合并语义）。
	 * <ul>
	 * <li>patches 含该参数：非 null 用 patches 值；null 表示删除参数，回退 yml 默认值。</li>
	 * <li>patches 不含该参数：使用当前生效值（{@code current()}，已含 yml 默认 + settings.json 既有覆盖项），
	 * 当前生效值亦缺失时兜底 yml 默认（如目标引擎从未配置过参数的场景）。</li>
	 * </ul>
	 * @param patches memory 段 PATCH 字段路径->值
	 * @param engine 目标引擎
	 * @return 合并后的连接参数（键为引擎参数名，如 url/token/collection）
	 */
	private Map<String, String> effectiveParams(Map<String, Object> patches, VectorStoreEngine engine) {
		String code = engine.code();
		Map<String, String> cur = engineParamsOf(
				configHolder.current() != null ? configHolder.current().memory() : null, code);
		Map<String, String> yml = engineParamsOf(
				configHolder.ymlDefaults() != null ? configHolder.ymlDefaults().memory() : null, code);
		String prefix = "vectorStore.engineParams." + code + ".";

		Set<String> keys = new LinkedHashSet<>();
		keys.addAll(cur.keySet());
		keys.addAll(yml.keySet());
		for (String path : patches.keySet()) {
			if (path != null && path.startsWith(prefix)) {
				keys.add(path.substring(prefix.length()));
			}
		}

		Map<String, String> merged = new LinkedHashMap<>();
		for (String key : keys) {
			String path = prefix + key;
			String value;
			if (patches.containsKey(path)) {
				Object v = patches.get(path);
				value = v != null ? String.valueOf(v) : yml.get(key);
			}
			else {
				// current() 已含 yml 默认 + settings.json 覆盖；缺失时兜底 yml（引擎从未配置过参数的场景）
				value = cur.containsKey(key) ? cur.get(key) : yml.get(key);
			}
			if (value != null) {
				merged.put(key, value);
			}
		}
		return merged;
	}

	/** 从 memory 段提取指定引擎的连接参数（vectorStore.engineParams.<code>；未配置返回空 Map） */
	private static Map<String, String> engineParamsOf(ChatSettings.MemorySection memory, String engineCode) {
		if (memory == null || memory.vectorStore() == null || memory.vectorStore().engineParams() == null) {
			return Map.of();
		}
		return memory.vectorStore().engineParams().getOrDefault(engineCode, Map.of());
	}

	/** 从 patches 读取字符串值（仅支持扁平 key；null/缺失返回 null） */
	private String readString(Map<String, Object> patches, String key) {
		if (!patches.containsKey(key)) {
			return null;
		}
		Object v = patches.get(key);
		return v == null ? null : String.valueOf(v);
	}

}