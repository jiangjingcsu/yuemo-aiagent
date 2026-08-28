package com.yuemo.ai.chat.infrastructure.ai.chat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.enums.ConfigFieldType;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.domain.model.configuration.FieldMeta;
import com.yuemo.ai.chat.domain.port.gateway.ChatSettingsProvider;
import com.yuemo.ai.chat.infrastructure.config.ChatSettingsMetadataProvider;
import com.yuemo.ai.chat.infrastructure.io.JsonFileStore;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.AtomicFileWriter;

import org.springframework.stereotype.Component;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * ChatSettings 加载器（infrastructure 实现）。
 * <p>
 * 实现 domain 端口 {@link ChatSettingsProvider}，从 {@link WorkspaceLayout#settingsFile()} 读取
 * {@code ~/.yuemoagent/settings.json} 并反序列化为 {@link ChatSettings}（覆盖项快照，不含 yml 默认值）。
 * {@link com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder} 调用本类读取覆盖项后合并 yml 默认值得到
 * 最终生效快照。
 * </p>
 * <p>
 * <b>缓存策略</b>（策略 A）：首次 {@link #load()} 从磁盘读取后缓存到 {@link #cache}（volatile），
 * 后续 {@link #load()} 直接返回内存值，不读盘。{@link #patchAndSave} / {@link #patchSegmentAndSave}
 * / {@link #reload} / {@link #save(ChatSettings)} 会更新或失效缓存。
 * </p>
 * <p>
 * 继承 {@link JsonFileStore} 复用 load/save 的 IO 与异常处理模板，本类只关注
 * {@link #migrateApiFormat(ChatSettings)}（老配置兼容） 与 PATCH 合并语义。
 * </p>
 * <p>
 * 加载策略：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["load()"] --> B{"cache != null?"}
 *     B -- 是 --> C["直接返回 cache"]
 *     B -- 否 --> D["super.load()（基类 IO 模板）"]
 *     D --> E["migrateApiFormat（老配置兼容）"]
 *     E --> F["写入 cache + INFO 日志"]
 *     F --> G["返回 ChatSettings"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class ChatSettingsLoader extends JsonFileStore<ChatSettings> implements ChatSettingsProvider {

	/** Ollama 提供商标识关键字（用于老配置兼容推断） */
	private static final String OLLAMA_PROVIDER = "ollama";

	private final ObjectMapper objectMapper;

	private final ChatSettingsMetadataProvider metadataProvider;

	/** 内存缓存，volatile 保证多线程可见性。PATCH/save/reload 时失效或更新 */
	private volatile ChatSettings cache;

	public ChatSettingsLoader(ObjectMapper objectMapper, ChatSettingsMetadataProvider metadataProvider) {
		super(objectMapper, WorkspaceLayout.settingsFile(), ChatSettings.class, "settings.json");
		this.objectMapper = objectMapper;
		this.metadataProvider = metadataProvider;
	}

	@Override
	protected ChatSettings emptyValue() {
		return ChatSettings.empty();
	}

	/**
	 * 加载 ChatSettings（覆盖项快照，不含 yml 默认值）。
	 * <p>
	 * 首次调用从磁盘读取（委托基类 {@link JsonFileStore#load()}）+ {@link #migrateApiFormat} 后缓存；
	 * 后续调用直接返回内存缓存，不读盘。缓存由 {@link #patchAndSave} / {@link #patchSegmentAndSave} /
	 * {@link #reload} / {@link #save(ChatSettings)} 失效或更新。
	 * </p>
	 */
	@Override
	public ChatSettings load() {
		ChatSettings cached = cache;
		if (cached != null) {
			return cached;
		}
		ChatSettings settings = super.load();
		settings = migrateApiFormat(settings);
		if (settings.chatModels() != null && !settings.chatModels().providers().isEmpty()) {
			log.info("已加载 ChatSettings（覆盖项）: {} 个 provider，默认 model={}", settings.chatModels().providers().size(),
					settings.chatModels().defaultModel());
		}
		cache = settings;
		return settings;
	}

	/**
	 * 重新读取 settings.json（对齐 Reloadable 契约）。
	 * <p>
	 * 失效内存缓存，下次 {@link #load()} 重新读盘。真正重建 ChatModel 由 {@code ChatModelRegistry.reload()}
	 * 负责。
	 * </p>
	 */
	@Override
	public void reload() {
		cache = null;
		log.info("[CHAT-SETTINGS] reload 触发，缓存已失效，下次 load() 重新读盘");
	}

	/**
	 * 整体覆盖式保存（更新缓存 + 持久化）。
	 * <p>
	 * 覆盖基类 {@link JsonFileStore#save}，在持久化后更新内存缓存，保证后续 {@link #load()} 一致。
	 * </p>
	 */
	@Override
	public void save(ChatSettings settings) {
		super.save(settings);
		cache = settings;
	}

	/**
	 * PATCH 业务配置段并保存（覆盖项语义）。
	 * <p>
	 * <b>语义</b>：
	 * </p>
	 * <ul>
	 * <li><b>null 值</b>：删除该字段（{@code parent.remove(leaf)}），下次合并时该字段自然回退到 yml 默认值</li>
	 * <li><b>非 null 值</b>：覆盖该字段</li>
	 * <li><b>空对象节点清理</b>：PATCH 完成后递归清理空对象节点（防止残留 {@code {}} 节点）</li>
	 * </ul>
	 * <p>
	 * 实现：读当前 settings.json 为 ObjectNode → 按 patches 路径深度合并（null 删除 / 非 null 覆盖） → 递归清理空节点
	 * → 校验非 null 业务字段 → 保存 → 返回反序列化的 ChatSettings（覆盖项快照）。
	 * </p>
	 * <p>
	 * ponytail: 直接操作 JSON 树而非 record 重建，避免 record 不可变导致逐层重建大量样板代码； 且 JSON 树合并能保留
	 * settings.json 中前端未涉及的其它字段（如 providers）。
	 * </p>
	 * @param patches 字段路径→值（如 {@code "chat.ask.timeoutSeconds"→120}），null 值表示删除字段
	 * @return 合并保存后的 ChatSettings 覆盖项快照
	 */
	@Override
	public ChatSettings patchAndSave(Map<String, Object> patches) {
		Path settingsFile = WorkspaceLayout.settingsFile();
		ObjectNode root = loadAsObjectNode(settingsFile);
		// 1. 深度合并 patches 到 root（null 删除 / 非 null 覆盖）
		for (var entry : patches.entrySet()) {
			applyPatch(root, entry.getKey(), entry.getValue());
		}
		// 2. 递归清理空对象节点（防止残留 {}）
		cleanupEmptyObjects(root);
		// 3. 校验合并后的非 null 业务字段（按 FieldMeta）
		validate(root);
		// 4. 反序列化为 ChatSettings（领域级校验：构造器校验 baseUrl/models 等）。
		// 校验失败抛异常，此时不写盘——先校验通过再落盘，避免用户输入错误污染 settings.json 导致下次启动失败
		ChatSettings settings = deserialize(root);
		// 5. 保存
		writeJson(settingsFile, root);
		// 6. 失效缓存，下次 load() 重新读盘
		cache = null;
		return settings;
	}

	/**
	 * PATCH 指定功能段并保存（覆盖项语义，按段过滤校验）。
	 * <p>
	 * 与 {@link #patchAndSave(Map)} 区别：
	 * </p>
	 * <ul>
	 * <li>接收<b>相对段根</b>的字段路径（如 {@code "ask.timeoutSeconds"}），按
	 * {@link ConfigSegment#settingsPrefix()}
	 * 拼接为完整路径（{@code "chat.ask.timeoutSeconds"}）</li>
	 * <li>校验仅针对该段的 FieldMeta（通过 {@link ChatSettingsMetadataProvider#byGroup(String)} 过滤），
	 * 避免改 chat 段时 tools 段残留非法值被误报</li>
	 * </ul>
	 * <p>
	 * ponytail: 不复用 {@link #patchAndSave(Map)}（内部调全量 validate），独立走 拼接前缀→合并→清理→按段校验→保存
	 * 流程，避免无关段被误校验。
	 * </p>
	 * @param segment 配置功能段
	 * @param patches 字段路径→值（相对段根），null 值表示删除字段
	 * @return 写盘后的覆盖项快照
	 */
	@Override
	public ChatSettings patchSegmentAndSave(ConfigSegment segment, Map<String, Object> patches) {
		Path settingsFile = WorkspaceLayout.settingsFile();
		ObjectNode root = loadAsObjectNode(settingsFile);
		// 1. 拼接段前缀 + 深度合并（null 删除 / 非 null 覆盖）
		String prefix = segment.settingsPrefix();
		for (var entry : patches.entrySet()) {
			String fullPath = prefix.isEmpty() ? entry.getKey() : prefix + entry.getKey();
			applyPatch(root, fullPath, entry.getValue());
		}
		// 2. 递归清理空对象节点（防止残留 {}）
		cleanupEmptyObjects(root);
		// 3. 按段校验（仅该校段的 FieldMeta，避免无关段误报）
		validateSegment(root, segment);
		// 4. 先反序列化为 ChatSettings（领域级校验：构造器校验 baseUrl 等），校验失败抛异常不落盘，
		// 避免用户输入错误污染 settings.json 导致下次启动失败（对齐 patchAndSave 的先校验后写盘）
		ChatSettings settings = deserialize(root);
		// 5. 保存
		writeJson(settingsFile, root);
		// 6. 失效缓存，下次 load() 重新读盘
		cache = null;
		// 7. 返回反序列化的 ChatSettings（覆盖项快照）
		return settings;
	}

	/** 读取 settings.json 为可修改的 ObjectNode，文件不存在时返回空对象 */
	private ObjectNode loadAsObjectNode(Path settingsFile) {
		if (!Files.exists(settingsFile)) {
			return objectMapper.createObjectNode();
		}
		try {
			String content = Files.readString(settingsFile);
			if (content.isBlank()) {
				return objectMapper.createObjectNode();
			}
			JsonNode node = objectMapper.readTree(content);
			return node.isObject() ? (ObjectNode) node : objectMapper.createObjectNode();
		}
		catch (IOException e) {
			throw new IllegalStateException("读取 settings.json 失败: " + settingsFile, e);
		}
	}

	/**
	 * 按点分路径深度合并补丁到 ObjectNode（覆盖项语义）。
	 * <p>
	 * <b>null 值</b>：删除该字段（{@code parent.remove(leaf)}），中间节点不存在时无操作。
	 * <p>
	 * <b>非 null 值</b>：逐层创建/进入子对象，叶子节点设置值（已存在的中间节点为非对象时覆盖为新对象）。
	 * </p>
	 */
	private void applyPatch(ObjectNode root, String path, Object value) {
		String[] segments = path.split("\\.");
		if (value == null) {
			// null = 删除字段：逐层进入，最后一层 remove
			ObjectNode current = root;
			for (int i = 0; i < segments.length - 1; i++) {
				JsonNode child = current.get(segments[i]);
				if (child == null || !child.isObject()) {
					return; // 中间节点不存在，删除目标已自然消失
				}
				current = (ObjectNode) child;
			}
			String leaf = segments[segments.length - 1];
			current.remove(leaf);
			return;
		}
		// 非 null = 覆盖：逐层进入，叶子节点设置值
		ObjectNode current = root;
		for (int i = 0; i < segments.length - 1; i++) {
			JsonNode child = current.get(segments[i]);
			if (child == null || !child.isObject()) {
				ObjectNode newNode = objectMapper.createObjectNode();
				current.set(segments[i], newNode);
				current = newNode;
			}
			else {
				current = (ObjectNode) child;
			}
		}
		String leaf = segments[segments.length - 1];
		setLeafValue(current, leaf, value);
	}

	/**
	 * 设置叶子节点值（按 Java 类型映射到 JsonNode）。
	 * <p>
	 * 支持标量（Boolean/Number/String）与复杂对象（Map/Collection/POJO，如 providers 整体替换、 defaultModel
	 * 对象）。复杂对象用 {@link ObjectMapper#valueToTree(Object)} 转换为 JsonNode 后 set， 避免
	 * toString() 把 Map 转成 Java toString 格式。
	 * </p>
	 * <p>
	 * <b>字符串数值容错</b>：{@code @RequestBody Map<String,Object>} 是信任边界，Jackson 默认会把 JSON
	 * 数字解析为 Integer/Double，但历史 settings.json 中可能残留字符串数值（如 {@code "maxDepth": "2"}）， 或前端
	 * 某些控件异常 emit 字符串。此处对纯数字字符串尝试解析为数值节点，避免 {@link #validateValue} 报 "期望数值" 错误。 非数字字符串（如
	 * ENUM 值 {@code "openai"}）不受影响。
	 * </p>
	 */
	private void setLeafValue(ObjectNode parent, String key, Object value) {
		if (value instanceof Boolean b) {
			parent.put(key, b);
		}
		else if (value instanceof Number n) {
			if (n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte) {
				parent.put(key, n.longValue());
			}
			else {
				parent.put(key, n.doubleValue());
			}
		}
		else if (value instanceof String s) {
			// 信任边界处类型容错：尝试解析为数值（兼容历史字符串数据/前端格式异常）
			try {
				parent.put(key, Long.parseLong(s));
			}
			catch (NumberFormatException e1) {
				try {
					parent.put(key, Double.parseDouble(s));
				}
				catch (NumberFormatException e2) {
					parent.put(key, s);
				}
			}
		}
		else {
			// Map/Collection/POJO 等复杂对象：转为 JsonNode 后 set
			parent.set(key, objectMapper.valueToTree(value));
		}
	}

	/**
	 * 递归清理空对象节点。
	 * <p>
	 * 自底向上删除空对象（{@code {}}）与 null 节点，防止 PATCH 删除字段后残留无意义空节点。 顶级 root 不删除（即使为空对象也保留）。
	 * </p>
	 * <p>
	 * ponytail: 简化实现，对每个对象节点的子节点递归处理；若清理后子节点为空则从父节点移除。 不处理数组节点中的空对象（业务段无数组类型）。
	 * </p>
	 */
	private void cleanupEmptyObjects(ObjectNode root) {
		cleanupEmptyObjectsRecursive(root);
	}

	/** 递归清理空对象节点（返回 true 表示本节点清理后为空，调用方应移除本节点） */
	private boolean cleanupEmptyObjectsRecursive(ObjectNode node) {
		Iterator<Map.Entry<String, JsonNode>> it = node.properties().iterator();
		while (it.hasNext()) {
			Map.Entry<String, JsonNode> entry = it.next();
			JsonNode child = entry.getValue();
			if (child.isObject()) {
				// 递归清理子对象
				if (cleanupEmptyObjectsRecursive((ObjectNode) child)) {
					// 子对象清理后为空，从本节点移除
					it.remove();
				}
			}
			else if (child.isNull()) {
				// null 节点直接移除（不应残留）
				it.remove();
			}
		}
		return node.isEmpty();
	}

	/**
	 * 校验合并后 JSON 树中的业务字段。
	 * <p>
	 * 遍历 {@link ChatSettingsMetadataProvider#all()} 的 FieldMeta，按 path 从 root 取值校验：
	 * NUMBER 校验 min/max，ENUM 校验 enumValues，BOOLEAN 不校验。 缺失字段或 null 字段跳过（表示回退 yml 默认值）。
	 * 校验失败抛 {@link IllegalArgumentException}。
	 * </p>
	 */
	private void validate(JsonNode root) {
		for (FieldMeta meta : metadataProvider.all()) {
			JsonNode value = getNodeByPath(root, meta.path());
			if (value == null || value.isNull()) {
				continue; // 未设置或被删除，走 yml 默认
			}
			validateValue(meta, value);
		}
	}

	/**
	 * 校验指定段的字段（按 group 过滤 FieldMeta）。
	 * <p>
	 * 仅遍历该段的 FieldMeta（通过 {@link ChatSettingsMetadataProvider#byGroup(String)} 过滤）， 避免改
	 * chat 段时 tools 段残留非法值被误报。model/workspaces
	 * 段无标量元数据（{@link ConfigSegment#hasMetadata()} 为 false）， 直接跳过。
	 * </p>
	 * @param root 合并后的 JSON 树
	 * @param segment 配置功能段
	 */
	private void validateSegment(JsonNode root, ConfigSegment segment) {
		if (!segment.hasMetadata()) {
			return; // model/workspaces 段无标量元数据，跳过校验
		}
		for (FieldMeta meta : metadataProvider.byGroup(segment.metadataGroup())) {
			JsonNode value = getNodeByPath(root, meta.path());
			if (value == null || value.isNull()) {
				continue; // 未设置或被删除，走 yml 默认
			}
			validateValue(meta, value);
		}
	}

	/** 按点分路径取节点（支持 camelCase 路径，与 settings.json 字段名一致） */
	private JsonNode getNodeByPath(JsonNode root, String path) {
		JsonNode current = root;
		for (String segment : path.split("\\.")) {
			if (current == null || !current.isObject()) {
				return null;
			}
			current = current.get(segment);
		}
		return current;
	}

	/** 校验单个字段值（按 FieldMeta 类型规则） */
	private void validateValue(FieldMeta meta, JsonNode value) {
		if (meta.type() == ConfigFieldType.NUMBER) {
			if (!value.isNumber()) {
				throw new IllegalArgumentException("字段 " + meta.path() + " 期望数值，实际: " + value);
			}
			double num = value.asDouble();
			if (meta.min() != null && num < meta.min()) {
				throw new IllegalArgumentException("字段 " + meta.path() + " 值 " + num + " 小于下限 " + meta.min());
			}
			if (meta.max() != null && num > meta.max()) {
				throw new IllegalArgumentException("字段 " + meta.path() + " 值 " + num + " 超过上限 " + meta.max());
			}
		}
		else if (meta.type() == ConfigFieldType.ENUM) {
			if (!value.isString()) {
				throw new IllegalArgumentException("字段 " + meta.path() + " 期望字符串，实际: " + value);
			}
			String str = value.asString();
			if (meta.enumValues() != null && !meta.enumValues().contains(str)) {
				throw new IllegalArgumentException("字段 " + meta.path() + " 值 " + str + " 不在可选范围 " + meta.enumValues());
			}
		}
		else if (meta.type() == ConfigFieldType.BOOLEAN) {
			if (!value.isBoolean()) {
				throw new IllegalArgumentException("字段 " + meta.path() + " 期望布尔，实际: " + value);
			}
		}
		else if (meta.type() == ConfigFieldType.LIST) {
			if (!value.isArray()) {
				throw new IllegalArgumentException("字段 " + meta.path() + " 期望数组，实际: " + value);
			}
			for (JsonNode item : value) {
				if (!item.isTextual()) {
					throw new IllegalArgumentException("字段 " + meta.path() + " 期望字符串数组，实际含非字符串元素: " + item);
				}
			}
		}
	}

	/** 写 JSON 到文件（缩进，UTF-8，原子替换写） */
	private void writeJson(Path settingsFile, JsonNode root) {
		try {
			Files.createDirectories(settingsFile.getParent());
		}
		catch (IOException e) {
			throw new IllegalStateException("创建 settings.json 父目录失败: " + settingsFile.getParent(), e);
		}
		try {
			// ponytail: 用 AtomicFileWriter.atomicWrite 原子替换，避免崩溃时留下半截 JSON
			String content = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(root);
			AtomicFileWriter.atomicWrite(settingsFile, content);
			log.info("[CHAT-SETTINGS] PATCH 保存完成 → {}", settingsFile);
		}
		catch (IOException e) {
			throw new IllegalStateException("写入 settings.json 失败: " + settingsFile, e);
		}
	}

	/** 反序列化 ObjectNode 为 ChatSettings（覆盖项快照） */
	private ChatSettings deserialize(JsonNode root) {
		try {
			ChatSettings settings = objectMapper.treeToValue(root, ChatSettings.class);
			return migrateApiFormat(settings);
		}
		catch (Exception e) {
			throw new IllegalStateException("PATCH 后反序列化 ChatSettings 失败: " + e.getMessage(), e);
		}
	}

	@Override
	public List<FieldMeta> listFieldMetadata() {
		return metadataProvider.all();
	}

	/**
	 * 老 settings.json 兼容：apiFormat 为 null/空 的 provider 按 providerName 推断协议。
	 * <p>
	 * ponytail: 老配置无 apiFormat 字段，这里按 providerName 兜底推断（包含 "ollama" → ollama 协议， 否则
	 * openai 协议），保证 ollama 老配置不破坏。新增配置走前端 UI 时 apiFormat 一定有值。 后续若完全废弃 ollama 兜底，可移除此段。
	 * </p>
	 * @param settings 原始反序列化结果
	 * @return 迁移后的 ChatSettings（无变更时原样返回）
	 */
	private static ChatSettings migrateApiFormat(ChatSettings settings) {
		if (settings.chatModels() == null || settings.chatModels().providers().isEmpty()) {
			return settings;
		}
		Map<String, ChatSettings.ProviderDefinition> migrated = new LinkedHashMap<>();
		boolean changed = false;
		for (var entry : settings.chatModels().providers().entrySet()) {
			String key = entry.getKey();
			ChatSettings.ProviderDefinition def = entry.getValue();
			if (def.apiFormat() == null || def.apiFormat().isBlank()) {
				String inferred = key.toLowerCase().contains(OLLAMA_PROVIDER) ? "ollama" : "openai";
				def = new ChatSettings.ProviderDefinition(def.baseUrl(), def.apiKey(), inferred, def.models());
				changed = true;
			}
			migrated.put(key, def);
		}
		return changed ? new ChatSettings(
				new ChatSettings.ChatModels(settings.chatModels().defaultModel(), settings.chatModels().defaultAgent(),
						migrated),
				settings.theme(), settings.trustedWorkspaces(), settings.chat(), settings.tools(), settings.mcp(),
				settings.agents(), settings.memory()) : settings;
	}

}
