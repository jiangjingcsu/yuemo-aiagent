package com.yuemo.ai.chat.infrastructure.memory.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.configuration.EmbeddingSettings;
import com.yuemo.ai.chat.domain.port.gateway.EmbeddingSettingsProvider;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import org.springframework.stereotype.Component;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Embedding 配置加载器（infrastructure 实现，独立于 {@code ChatSettingsLoader} 与 TTS/ASR Loader）。
 * <p>
 * 实现 domain 端口 {@link EmbeddingSettingsProvider}，从 {@link WorkspaceLayout#settingsFile()} 读取
 * {@code ~/.yuemoagent/settings.json} 的 {@code embeddingModels} 字段并反序列化为 {@link EmbeddingSettings}。
 * </p>
 * <p>
 * <b>与 {@code ChatSettingsLoader} 的关系</b>：两者读取同一个 settings.json 文件的不同字段段 ——
 * {@code ChatSettingsLoader} 读取 LLM/业务配置字段（原 memory.embedding 已移除）， 本类只读取
 * {@code embeddingModels} 字段。配置体系完全独立：各自的 record、各自的加载器、各自的事件路径。
 * </p>
 * <p>
 * <b>写盘不由本类负责</b>：Embedding 段的 PATCH 写盘由 {@code BusinessConfigHolder.patchSegment}
 * 统一协调（ReentrantLock 保证与 LLM/业务段写盘串行化），委托
 * {@code ChatSettingsProvider.patchSegmentAndSave(ConfigSegment.EMBEDDING)}
 * 拼接 {@code embeddingModels.} 前缀完成实际文件写入。本类仅负责读取。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["load()"] --> B["读 settings.json"]
 *     B --> C{"embeddingModels 字段存在?"}
 *     C -- 否 --> D["返回 EmbeddingSettings.empty()"]
 *     C -- 是 --> E["反序列化 → EmbeddingSettings"]
 *     E --> F["返回 EmbeddingSettings"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class EmbeddingSettingsLoader implements EmbeddingSettingsProvider {

	private static final String EMBEDDING_FIELD = "embeddingModels";

	private final ObjectMapper objectMapper;

	public EmbeddingSettingsLoader(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	@Override
	public EmbeddingSettings load() {
		Path settingsFile = WorkspaceLayout.settingsFile();
		if (!Files.exists(settingsFile)) {
			return EmbeddingSettings.empty();
		}
		JsonNode root;
		try {
			String content = Files.readString(settingsFile);
			if (content.isBlank()) {
				return EmbeddingSettings.empty();
			}
			root = objectMapper.readTree(content);
		}
		catch (IOException e) {
			throw new IllegalStateException("读取 settings.json 失败: " + settingsFile, e);
		}
		JsonNode node = root.get(EMBEDDING_FIELD);
		if (node == null || node.isNull()) {
			return EmbeddingSettings.empty();
		}
		try {
			EmbeddingSettings settings = objectMapper.treeToValue(node, EmbeddingSettings.class);
			if (settings == null) {
				return EmbeddingSettings.empty();
			}
			if (!settings.providers().isEmpty()) {
				log.info("已加载 EmbeddingSettings: {} 个 provider", settings.providers().size());
			}
			return settings;
		}
		catch (Exception e) {
			throw new IllegalStateException("settings.json 的 embeddingModels 字段反序列化失败: " + e.getMessage(), e);
		}
	}

	/**
	 * 重新读取 settings.json（对齐 {@link com.yuemo.ai.chat.domain.port.registry.Reloadable}
	 * 契约）。
	 * <p>
	 * ponytail: 无内存缓存（每次 load 直接读盘）， reload 仅打日志对齐语义； 真正重建 EmbeddingModel 由
	 * {@code EmbeddingProviderRegistry.reload()} 负责。
	 * </p>
	 */
	@Override
	public void reload() {
		log.info("[EMBEDDING-SETTINGS] reload 触发，下次 load() 重新读盘");
	}

}
