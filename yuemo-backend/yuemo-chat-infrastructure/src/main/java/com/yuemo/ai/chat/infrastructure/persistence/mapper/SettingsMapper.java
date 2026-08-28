package com.yuemo.ai.chat.infrastructure.persistence.mapper;

import java.util.Iterator;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * settings.json 的 PATCH 语义映射器。
 * <p>
 * 封装 settings.json 的 PATCH 合并逻辑（null 删除 / 非 null 覆盖 + 空对象节点清理）， 从
 * {@code ChatSettingsLoader} 抽取以复用于其它需要 PATCH settings.json 的场景。 仅处理 JSON 字符串 ↔
 * ObjectNode 的 PATCH 转换，不涉及文件 IO（由调用方负责）。
 * </p>
 * <p>
 * <b>PATCH 语义</b>：
 * <ul>
 * <li><b>null 值</b>：删除该字段（逐层进入点分路径，最后一层 remove）</li>
 * <li><b>非 null 值</b>：覆盖该字段（逐层创建/进入子对象，叶子节点按类型设置值）</li>
 * <li><b>空对象节点清理</b>：PATCH 完成后递归清理空对象节点（防止残留 {@code {}} 节点）</li>
 * </ul>
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Caller as 调用方（Loader）
 *     participant Mapper as SettingsMapper
 *     participant Om as ObjectMapper
 *     participant Root as ObjectNode
 *
 *     Caller->>Mapper: patch(originalJson, patchFields)
 *     Mapper->>Om: readTree(originalJson)
 *     Om-->>Mapper: ObjectNode (root)
 *     loop 每个 patchField
 *         Mapper->>Root: applyPatch(path, value)
 *         alt value 为 null
 *             Root->>Root: 逐层进入后 remove(leaf)
 *         else value 非 null
 *             Root->>Root: 逐层进入后 setLeafValue(leaf, value)
 *         end
 *     end
 *     Mapper->>Root: cleanupEmptyObjects（递归清理 {}）
 *     Mapper->>Om: writerWithDefaultPrettyPrinter()
 *     Om-->>Caller: 返回 pretty JSON 字符串
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class SettingsMapper {

	private final ObjectMapper objectMapper;

	public SettingsMapper(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	/**
	 * 读取 JSON 字符串为可修改的 ObjectNode。
	 * <p>
	 * json 为 null/blank 时返回空 ObjectNode；JSON 合法但非对象类型（如数组/标量）时也返回空 ObjectNode（与原
	 * ChatSettingsLoader.loadAsObjectNode 行为一致）。
	 * </p>
	 * @param json JSON 字符串
	 * @return 可修改的 ObjectNode
	 */
	public ObjectNode readAsObjectNode(String json) {
		if (json == null || json.isBlank()) {
			return objectMapper.createObjectNode();
		}
		JsonNode node = objectMapper.readTree(json);
		return node.isObject() ? (ObjectNode) node : objectMapper.createObjectNode();
	}

	/**
	 * PATCH 多个字段并返回 pretty 输出的 JSON 字符串。
	 * <p>
	 * PATCH 语义：null 值删除对应键 / 非 null 值覆盖对应键；PATCH 完成后递归清理空对象节点。
	 * </p>
	 * @param originalJson 原始 JSON 字符串（null/blank 时视为空对象）
	 * @param patchFields 字段路径→值（如 {@code "chat.ask.timeoutSeconds"→120}），null 值表示删除字段
	 * @return pretty 输出的 JSON 字符串
	 */
	public String patch(String originalJson, Map<String, Object> patchFields) {
		ObjectNode root = readAsObjectNode(originalJson);
		for (var entry : patchFields.entrySet()) {
			applyPatch(root, entry.getKey(), entry.getValue());
		}
		cleanupEmptyObjects(root);
		return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(root);
	}

	/**
	 * PATCH 单个 segment 并返回 pretty 输出的 JSON 字符串。
	 * <p>
	 * {@code segmentKey} 为点分路径（如 {@code "chat.ask.timeoutSeconds"}）， {@code segmentValue}
	 * 为值（null 表示删除该路径的字段，非 null 表示覆盖）。PATCH 完成后递归清理空对象节点。
	 * </p>
	 * @param originalJson 原始 JSON 字符串（null/blank 时视为空对象）
	 * @param segmentKey 点分字段路径
	 * @param segmentValue 字段值（null 表示删除）
	 * @return pretty 输出的 JSON 字符串
	 */
	public String patchSegment(String originalJson, String segmentKey, Object segmentValue) {
		ObjectNode root = readAsObjectNode(originalJson);
		applyPatch(root, segmentKey, segmentValue);
		cleanupEmptyObjects(root);
		return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(root);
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
	 * <b>字符串数值容错</b>：信任边界处对纯数字字符串尝试解析为数值节点，避免校验报"期望数值"错误。 非数字字符串（如 ENUM 值
	 * {@code "openai"}）不受影响。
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

}
