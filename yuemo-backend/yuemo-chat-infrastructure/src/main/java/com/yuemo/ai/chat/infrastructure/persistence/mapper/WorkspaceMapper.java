package com.yuemo.ai.chat.infrastructure.persistence.mapper;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.yuemo.ai.chat.domain.model.shared.Timestamps;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import org.springframework.stereotype.Component;

/**
 * Workspace 序列化/反序列化映射器。
 * <p>
 * 负责将 Workspace 聚合根列表与 workspaces.json 文件内容（{@code {"workspaces":[...]}}）相互转换， 从
 * {@code YuemoJsonlWorkspaceRepository} 抽取以复用于其它需要读写 workspaces.json 的场景。 仅处理 JSON ↔
 * List&lt;Workspace&gt; 转换，不涉及文件 IO（由调用方 Repository 负责）。
 * </p>
 * <p>
 * 字段顺序（与原 Repository 保持一致）：id → name → cwd → additionalDirs → createdAt → updatedAt。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Caller as 调用方（Repository）
 *     participant Mapper as WorkspaceMapper
 *     participant Om as ObjectMapper
 *     participant Json as JSON 字符串
 *
 *     Caller->>Mapper: toJsonList(workspaces)
 *     Mapper->>Om: createObjectNode + createArrayNode
 *     loop 每个 workspace
 *         Mapper->>Mapper: toJson(workspace) 构造 ObjectNode
 *     end
 *     Mapper->>Om: writerWithDefaultPrettyPrinter()
 *     Om-->>Mapper: pretty JSON 字符串
 *     Mapper-->>Caller: 返回 JSON 字符串
 *
 *     Caller->>Mapper: fromJsonList(json)
 *     Mapper->>Om: readTree(json)
 *     Om-->>Mapper: ObjectNode
 *     Mapper->>Mapper: 取 workspaces 数组
 *     loop 每个元素
 *         Mapper->>Mapper: fromJson(node) 重构 Workspace
 *     end
 *     Mapper-->>Caller: 返回 List<Workspace>
 * ```
 * @formatter:on
 */
@Component
public class WorkspaceMapper {

	/** workspaces.json 顶层字段名 */
	private static final String FIELD_WORKSPACES = "workspaces";

	/** workspace 字段名常量 */
	private static final String FIELD_ID = "id";

	private static final String FIELD_NAME = "name";

	private static final String FIELD_CWD = "cwd";

	private static final String FIELD_ADDITIONAL_DIRS = "additionalDirs";

	private static final String FIELD_CREATED_AT = "createdAt";

	private static final String FIELD_UPDATED_AT = "updatedAt";

	private final ObjectMapper objectMapper;

	public WorkspaceMapper(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	/**
	 * 序列化 workspace 列表为 {@code {"workspaces":[...]}} 格式的 JSON 字符串（pretty 输出）。
	 * @param workspaces 工作区列表
	 * @return pretty 格式的 JSON 字符串
	 */
	public String toJsonList(List<Workspace> workspaces) {
		ObjectNode root = objectMapper.createObjectNode();
		ArrayNode array = objectMapper.createArrayNode();
		for (Workspace w : workspaces) {
			array.add(toJson(w));
		}
		root.set(FIELD_WORKSPACES, array);
		return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(root);
	}

	/**
	 * 从 {@code {"workspaces":[...]}} 格式的 JSON 字符串反序列化为 workspace 列表。
	 * <p>
	 * JSON 格式错误（无法解析为 JSON 树）或单条 workspace 记录损坏均抛 {@link IllegalStateException}
	 * （fail-fast，避免脏数据静默丢失）。
	 * </p>
	 * @param json JSON 字符串
	 * @return workspace 列表（JSON 缺少 workspaces 字段或为 null 时返回空列表）
	 * @throws IllegalStateException JSON 格式错误或单条记录损坏
	 */
	public List<Workspace> fromJsonList(String json) {
		ObjectNode root;
		try {
			root = (ObjectNode) objectMapper.readTree(json);
		}
		catch (Exception e) {
			throw new IllegalStateException("workspaces.json 格式错误: " + e.getMessage(), e);
		}
		if (!root.has(FIELD_WORKSPACES) || root.get(FIELD_WORKSPACES).isNull()) {
			return new ArrayList<>();
		}
		ArrayNode array = (ArrayNode) root.get(FIELD_WORKSPACES);
		List<Workspace> workspaces = new ArrayList<>();
		for (int i = 0; i < array.size(); i++) {
			try {
				workspaces.add(fromJson((ObjectNode) array.get(i)));
			}
			catch (Exception e) {
				throw new IllegalStateException("workspaces.json 第 " + i + " 条记录损坏: " + e.getMessage(), e);
			}
		}
		return workspaces;
	}

	/** 将 Workspace 序列化为 JSON 节点（保持字段顺序：id/name/cwd/additionalDirs/createdAt/updatedAt） */
	private ObjectNode toJson(Workspace workspace) {
		ObjectNode node = objectMapper.createObjectNode();
		node.put(FIELD_ID, workspace.id().toString());
		node.put(FIELD_NAME, workspace.name());
		node.put(FIELD_CWD, workspace.cwd().toString());
		ArrayNode dirsNode = objectMapper.createArrayNode();
		for (Path dir : workspace.additionalDirs()) {
			dirsNode.add(dir.toString());
		}
		node.set(FIELD_ADDITIONAL_DIRS, dirsNode);
		node.put(FIELD_CREATED_AT, workspace.timestamps().createdAt().toString());
		node.put(FIELD_UPDATED_AT, workspace.timestamps().updatedAt().toString());
		return node;
	}

	/** 从 JSON 节点反序列化为 Workspace */
	private Workspace fromJson(ObjectNode node) {
		WorkspaceId id = WorkspaceId.of(node.get(FIELD_ID).asString());
		String name = node.get(FIELD_NAME).asString();
		Path cwd = Path.of(node.get(FIELD_CWD).asString());
		Set<Path> additionalDirs = parseAdditionalDirs(node);
		Instant createdAt = Instant.parse(node.get(FIELD_CREATED_AT).asString());
		Instant updatedAt = Instant.parse(node.get(FIELD_UPDATED_AT).asString());
		return Workspace.reconstitute(id, name, cwd, additionalDirs, Timestamps.of(createdAt, updatedAt));
	}

	/** 解析附加目录集合（List<String> ↔ JsonNode） */
	private Set<Path> parseAdditionalDirs(ObjectNode node) {
		Set<Path> dirs = new LinkedHashSet<>();
		if (node.has(FIELD_ADDITIONAL_DIRS) && !node.get(FIELD_ADDITIONAL_DIRS).isNull()) {
			ArrayNode dirsNode = (ArrayNode) node.get(FIELD_ADDITIONAL_DIRS);
			for (int i = 0; i < dirsNode.size(); i++) {
				dirs.add(Path.of(dirsNode.get(i).asString()));
			}
		}
		return dirs;
	}

}
