package com.yuemo.ai.chat.infrastructure.channel.lark;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.model.configuration.LarkConfigChangedEvent;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.AtomicFileWriter;
import com.yuemo.ai.chat.infrastructure.persistence.mapper.SettingsMapper;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 飞书配置加载器（infrastructure 实现）。
 * <p>
 * 实现 domain 端口 {@link LarkConfigStore}，从 {@link WorkspaceLayout#settingsFile()} 读取
 * {@code ~/.yuemoagent/settings.json} 的 {@code lark} 字段并反序列化为 {@link LarkConfig}。
 * <b>缓存策略</b>（对齐 {@code ChatSettingsLoader} 策略 A）：首次 {@link #current()} 读盘后缓存到
 * {@link #cache}（volatile），后续直接返回内存值不读盘。缓存由 {@link #patchAndSave} 写盘后失效，
 * 因此一致性由写路径保证（项目所有写 settings.json 的入口均走 {@link #patchAndSave}，外部手改文件不触发事件，
 * 与缓存前语义一致）。
 * </p>
 * <p>
 * {@link #patchAndSave} 使用 {@link SettingsMapper} 做 PATCH 合并（null 删除 / 非 null 覆盖），
 * 写盘后发布 {@link LarkConfigChangedEvent} 触发 {@code LarkChannelService.reconfigure()}。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["current()"] --> B{"cache 非空?"}
 *     B -- 是 --> C["直接返回 cache"]
 *     B -- 否 --> D["读 settings.json"]
 *     D --> E{"lark 字段存在?"}
 *     E -- 否 --> F["返回 LarkConfig.empty()"]
 *     E -- 是 --> G["反序列化 → LarkConfig"]
 *     G --> H["写入 cache"]
 *     H --> I["返回"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class LarkConfigSettingsLoader implements LarkConfigStore {

	/** settings.json 中飞书配置段字段名 */
	private static final String FIELD = "lark";

	/** PATCH 路径前缀（patches 的 key 相对 lark 段根，需加前缀拼成完整路径） */
	private static final String PATCH_PREFIX = FIELD + ".";

	private final ObjectMapper objectMapper;

	private final SettingsMapper settingsMapper;

	private final ApplicationEventPublisher eventPublisher;

	/** 内存缓存，volatile 保证多线程可见性。PATCH 写盘后失效，下次 {@link #current()} 重新读盘填充 */
	private volatile LarkConfig cache;

	public LarkConfigSettingsLoader(ObjectMapper objectMapper, SettingsMapper settingsMapper,
			ApplicationEventPublisher eventPublisher) {
		this.objectMapper = objectMapper;
		this.settingsMapper = settingsMapper;
		this.eventPublisher = eventPublisher;
	}

	@Override
	public LarkConfig current() {
		LarkConfig cached = cache;
		if (cached != null) {
			return cached;
		}
		LarkConfig config = readFromDisk();
		cache = config;
		return config;
	}

	/** 从 settings.json 读取并反序列化 lark 段（文件缺失 / 无 lark 段时返回空配置） */
	private LarkConfig readFromDisk() {
		Path settingsFile = WorkspaceLayout.settingsFile();
		if (!Files.exists(settingsFile)) {
			return LarkConfig.empty();
		}
		JsonNode root;
		try {
			String content = Files.readString(settingsFile);
			if (content.isBlank()) {
				return LarkConfig.empty();
			}
			root = objectMapper.readTree(content);
		}
		catch (IOException e) {
			throw new IllegalStateException("读取 settings.json 失败: " + settingsFile, e);
		}
		JsonNode node = root.get(FIELD);
		if (node == null || node.isNull()) {
			return LarkConfig.empty();
		}
		try {
			LarkConfig config = objectMapper.treeToValue(node, LarkConfig.class);
			if (config == null) {
				return LarkConfig.empty();
			}
			if (config.enabled()) {
				log.info("已加载 LarkConfig: enabled=true | appId={}", mask(config.appId()));
			}
			return config;
		}
		catch (Exception e) {
			throw new IllegalStateException("settings.json 的 lark 字段反序列化失败: " + e.getMessage(), e);
		}
	}

	@Override
	public LarkConfig patchAndSave(Map<String, Object> patches) {
		Path settingsFile = WorkspaceLayout.settingsFile();
		String originalJson;
		try {
			originalJson = Files.exists(settingsFile) ? Files.readString(settingsFile) : "";
		}
		catch (IOException e) {
			throw new IllegalStateException("读取 settings.json 失败: " + settingsFile, e);
		}
		// 拼接段前缀：patches 的 key 相对 lark 段根，需加 "lark." 前缀
		Map<String, Object> prefixedPatches = new HashMap<>();
		for (var entry : patches.entrySet()) {
			prefixedPatches.put(PATCH_PREFIX + entry.getKey(), entry.getValue());
		}
		String patchedJson = settingsMapper.patch(originalJson, prefixedPatches);
		try {
			AtomicFileWriter.atomicWrite(settingsFile, patchedJson);
			log.info("[LARK-CONFIG] PATCH 保存完成 → {}", settingsFile);
		}
		catch (IOException e) {
			throw new IllegalStateException("写入 settings.json 失败: " + settingsFile, e);
		}
		// 先失效缓存再发布事件：Spring 同步派发事件，reconfigure 监听器内调 current() 必须读到刚写入的新值
		cache = null;
		eventPublisher.publishEvent(new LarkConfigChangedEvent(Instant.now()));
		return current();
	}

	/** 脱敏：App ID 过长时截断中间段，避免在日志中明文暴露完整凭证 */
	private static String mask(String appId) {
		if (appId == null || appId.length() <= 4) {
			return "***";
		}
		return appId.substring(0, 4) + "****";
	}

}