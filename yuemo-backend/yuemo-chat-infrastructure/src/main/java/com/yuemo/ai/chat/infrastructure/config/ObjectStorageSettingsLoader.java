package com.yuemo.ai.chat.infrastructure.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.configuration.ObjectStorageConfigChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.ObjectStorageSettings;
import com.yuemo.ai.chat.domain.port.config.ObjectStorageConfigPort;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.AtomicFileWriter;
import com.yuemo.ai.chat.infrastructure.persistence.mapper.SettingsMapper;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 对象存储配置加载器（infrastructure 实现）。
 * <p>
 * 实现 domain 端口 {@link ObjectStorageConfigPort}，从 {@link WorkspaceLayout#settingsFile()} 读取
 * {@code ~/.yuemoagent/settings.json} 的 {@code objectStorage} 字段并反序列化为 {@link ObjectStorageSettings}。
 * 对齐 {@code TtsSettingsLoader}/{@code AsrSettingsLoader} 的模式：每次 {@link #current()} 直接读盘，
 * 无内存缓存；配置消费方（{@code ObjectStorageRegistry}）按需 reload 重建实例。
 * </p>
 * <p>
 * {@link #patchAndSave} 使用 {@link SettingsMapper} 做 PATCH 合并（null 删除 / 非 null 覆盖），
 * 写盘后发布 {@link ObjectStorageConfigChangedEvent} 触发 {@code ObjectStorageRegistry.reload()}。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["current()"] --> B["读 settings.json"]
 *     B --> C{"objectStorage 字段存在?"}
 *     C -- 否 --> D["返回 ObjectStorageSettings.empty()"]
 *     C -- 是 --> E["反序列化 → ObjectStorageSettings"]
 *     E --> F["返回"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class ObjectStorageSettingsLoader implements ObjectStorageConfigPort {

	/** settings.json 中对象存储配置段字段名 */
	private static final String FIELD = "objectStorage";

	/** PATCH 路径前缀（patches 的 key 相对 objectStorage 段根，需加前缀拼成完整路径） */
	private static final String PATCH_PREFIX = FIELD + ".";

	private final ObjectMapper objectMapper;

	private final SettingsMapper settingsMapper;

	private final ApplicationEventPublisher eventPublisher;

	public ObjectStorageSettingsLoader(ObjectMapper objectMapper, SettingsMapper settingsMapper,
			ApplicationEventPublisher eventPublisher) {
		this.objectMapper = objectMapper;
		this.settingsMapper = settingsMapper;
		this.eventPublisher = eventPublisher;
	}

	@Override
	public ObjectStorageSettings current() {
		Path settingsFile = WorkspaceLayout.settingsFile();
		if (!Files.exists(settingsFile)) {
			return ObjectStorageSettings.empty();
		}
		JsonNode root;
		try {
			String content = Files.readString(settingsFile);
			if (content.isBlank()) {
				return ObjectStorageSettings.empty();
			}
			root = objectMapper.readTree(content);
		}
		catch (IOException e) {
			throw new IllegalStateException("读取 settings.json 失败: " + settingsFile, e);
		}
		JsonNode node = root.get(FIELD);
		if (node == null || node.isNull()) {
			return ObjectStorageSettings.empty();
		}
		try {
			ObjectStorageSettings settings = objectMapper.treeToValue(node, ObjectStorageSettings.class);
			if (settings == null) {
				return ObjectStorageSettings.empty();
			}
			if (!settings.isEmpty()) {
				log.info("已加载 ObjectStorageSettings: {} 个 provider", settings.providers().size());
			}
			return settings;
		}
		catch (Exception e) {
			throw new IllegalStateException("settings.json 的 objectStorage 字段反序列化失败: " + e.getMessage(), e);
		}
	}

	@Override
	public ObjectStorageSettings patchAndSave(Map<String, Object> patches) {
		Path settingsFile = WorkspaceLayout.settingsFile();
		String originalJson;
		try {
			originalJson = Files.exists(settingsFile) ? Files.readString(settingsFile) : "";
		}
		catch (IOException e) {
			throw new IllegalStateException("读取 settings.json 失败: " + settingsFile, e);
		}
		// 拼接段前缀：patches 的 key 相对 objectStorage 段根，需加 "objectStorage." 前缀
		Map<String, Object> prefixedPatches = new HashMap<>();
		for (var entry : patches.entrySet()) {
			prefixedPatches.put(PATCH_PREFIX + entry.getKey(), entry.getValue());
		}
		String patchedJson = settingsMapper.patch(originalJson, prefixedPatches);
		try {
			AtomicFileWriter.atomicWrite(settingsFile, patchedJson);
			log.info("[STORAGE-CONFIG] PATCH 保存完成 → {}", settingsFile);
		}
		catch (IOException e) {
			throw new IllegalStateException("写入 settings.json 失败: " + settingsFile, e);
		}
		// 发布事件触发 ObjectStorageRegistry.reload()
		eventPublisher.publishEvent(new ObjectStorageConfigChangedEvent(Instant.now()));
		return current();
	}

}
