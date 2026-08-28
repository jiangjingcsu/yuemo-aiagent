package com.yuemo.ai.chat.infrastructure.asr.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.configuration.AsrSettings;
import com.yuemo.ai.chat.domain.port.gateway.AsrSettingsProvider;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import org.springframework.stereotype.Component;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * ASR 配置加载器（infrastructure 实现，独立于 {@code ChatSettingsLoader} 与 {@code TtsSettingsLoader}）。
 * <p>
 * 实现 domain 端口 {@link AsrSettingsProvider}，从 {@link WorkspaceLayout#settingsFile()} 读取
 * {@code ~/.yuemoagent/settings.json} 的 {@code asr} 字段并反序列化为 {@link AsrSettings}。
 * </p>
 * <p>
 * <b>与 {@code ChatSettingsLoader} / {@code TtsSettingsLoader} 的关系</b>：三者读取同一个 settings.json 文件的不同字段段
 * —— {@code ChatSettingsLoader} 读取 LLM/业务配置字段，{@code TtsSettingsLoader} 读取 {@code tts} 字段，
 * 本类只读取 {@code asr} 字段。配置体系完全独立：各自的 record、各自的加载器、各自的事件路径。
 * </p>
 * <p>
 * <b>写盘不由本类负责</b>：ASR 段的 PATCH 写盘由 {@code BusinessConfigHolder.patchSegment}
 * 统一协调（synchronized 保证与 LLM/业务段写盘串行化），委托
 * {@code ChatSettingsProvider.patchSegmentAndSave(ConfigSegment.ASR)}
 * 拼接 {@code asrModels.} 前缀完成实际文件写入。本类仅负责读取。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["load()"] --> B["读 settings.json"]
 *     B --> C{"asr 字段存在?"}
 *     C -- 否 --> D["返回 AsrSettings.empty()"]
 *     C -- 是 --> E["反序列化 asr 字段 → AsrSettings"]
 *     E --> F["返回 AsrSettings"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class AsrSettingsLoader implements AsrSettingsProvider {

	private static final String ASR_FIELD = "asrModels";

	private final ObjectMapper objectMapper;

	public AsrSettingsLoader(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	@Override
	public AsrSettings load() {
		Path settingsFile = WorkspaceLayout.settingsFile();
		if (!Files.exists(settingsFile)) {
			return AsrSettings.empty();
		}
		JsonNode root;
		try {
			String content = Files.readString(settingsFile);
			if (content.isBlank()) {
				return AsrSettings.empty();
			}
			root = objectMapper.readTree(content);
		}
		catch (IOException e) {
			throw new IllegalStateException("读取 settings.json 失败: " + settingsFile, e);
		}
		JsonNode asrNode = root.get(ASR_FIELD);
		if (asrNode == null || asrNode.isNull()) {
			return AsrSettings.empty();
		}
		try {
			AsrSettings asr = objectMapper.treeToValue(asrNode, AsrSettings.class);
			if (asr == null) {
				return AsrSettings.empty();
			}
			if (!asr.providers().isEmpty()) {
				log.info("已加载 AsrSettings: {} 个 provider", asr.providers().size());
			}
			return asr;
		}
		catch (Exception e) {
			throw new IllegalStateException("settings.json 的 asr 字段反序列化失败: " + e.getMessage(), e);
		}
	}

	/**
	 * 重新读取 settings.json（对齐 {@link com.yuemo.ai.chat.domain.port.registry.Reloadable}
	 * 契约）。
	 * <p>
	 * ponytail: 无内存缓存（每次 load 直接读盘）， reload 仅打日志对齐语义； 真正重建 AsrProvider 由
	 * {@code AsrProviderRegistry.reload()} 负责。
	 * </p>
	 */
	@Override
	public void reload() {
		log.info("[ASR-SETTINGS] reload 触发，下次 load() 重新读盘");
	}

}