package com.yuemo.ai.chat.infrastructure.memory.repository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;

import org.springframework.ai.util.JacksonUtils;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection.DocumentStore;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryId;
import com.yuemo.ai.chat.domain.model.memory.MemoryMetadata;
import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.domain.model.memory.ScoredMemory;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepository;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;

import lombok.extern.slf4j.Slf4j;

/**
 * MemoryRepository 实现 — 基于 Markdown 文件的文档型记忆仓储（零 embedding 依赖）。
 * <p>
 * <b>存储范式</b>：一记忆一 <code>.md</code> 文件，路径为
 * <code>&lt;storePath&gt;/&lt;id&gt;.md</code>（文件名即记忆 id，天然去重、可外部分拣）。 文件内容为「YAML 风格
 * frontmatter + 空行 + 正文」：
 *
 * <pre>
 * ---
 * id:            "mem_xxx"
 * type:          "USER_PREFERENCE"
 * scope:         "PROJECT"
 * status:        "ACTIVE"
 * importance:    0.9
 * createdAt:     "2026-08-25T12:00:00Z"
 * updatedAt:     "2026-08-25T12:00:00Z"
 * lastAccessedAt:"2026-08-25T12:00:00Z"
 * accessCount:   3
 * supersededBy:  "mem_yyy"            (仅非空时写入)
 * source:        "MANUAL"
 * workspaceId:   "ws-1"               (仅非空时写入)
 * sessionId:     "sess-1"             (仅非空时写入)
 * tags:          "tag1,tag2"          (逗号连接 + 双引号)
 * extra:         `{"k":"v"}`         (单键 JSON 字符串，反引号定界转义)
 * ---
 * 记忆正文（纯文本，类型化后作为检索/展示内容）
 * </pre>
 *
 * <b>frontmatter 为何自包含解析（不直接用 SnakeYAML）</b>：{@code extra} 字段为「反引号定界的单值 JSON 字符串」， 该写法非合法
 * YAML（无引号 JSON 会被 SnakeYAML 误判为嵌套 Map），因此本项目其余处（skill 包）复用的 {@code FrontmatterParser}（基于
 * SnakeYAML）无法直接套用。此处编解码自包含实现，仅借用 {@code ---} 定界结构，字段为扁平行的 {@code key: value}，简单可靠且无 YAML
 * 类型推断坑 （如 ISO 时间被 YAML 反序列化为 Date/BigInteger）。
 *
 * <b>相似度降级</b>：文档型范式无 embedding，语义检索能力退化为「元数据过滤 + 关键词包含匹配（大小写不敏感）」：
 *
 * <ul>
 * <li>{@link #maxSimilarity} 恒返 0：查重按新建处理（不阻断保存）。</li>
 * <li>{@link #search} 退化为元数据过滤 + 关键词包含匹配。</li>
 * <li>{@link #searchScored} 返回的每个 {@link ScoredMemory} 相似度 / 综合分 / 命中位置全填 0。</li>
 * </ul>
 *
 * <b>并发与原子写</b>：写操作（save/mutate/delete）用 {@link ReentrantLock} 串行化 （虚拟线程池下禁止
 * {@code synchronized}）；原子写 = 先写同目录临时文件，再
 * {@code Files.move(..., REPLACE_EXISTING)}（临时文件与目标同文件系统，move 即原子替换）， 覆写前先
 * {@code Files.createDirectories} 确保目录存在：
 *
 * <pre>
 * save(memory) ─► writeLock ─► createDirectories(dir)
 *               │                        │
 *               │        createTempFile(dir, "&lt;id&gt;.tmp") ─ 写 frontmatter+正文
 *               │                        │
 *               │        Files.move(tmp, "&lt;id&gt;.md", REPLACE_EXISTING) ◄─ 原子替换
 *               └────► unlock
 * </pre>
 *
 * <b>目录解析</b>：{@link #directory()} 优先读
 * {@code memory.documentStore().storePath()}；为空回退领域默认
 * {@code ~/.yuemoagent/memory-documents}（由 {@link DocumentStore#defaultStorePath()}
 * 提供）。路径解析失败直接抛异常（fail fast），不做 tmpdir 降级。 测试辅助构造可注入 {@code dirOverride} 直接覆盖，绕过配置。
 *
 * <p>
 * <b>装配</b>：本类<b>不注册为 Spring Bean</b>（无 {@code @Component}），由
 * {@code MemoryRepositoryFactoryImpl} 按存储范式创建并持有；application 层的
 * {@code MemoryBindingService} 在解析配置后经工厂获取并显式绑定 —— 不使用 Spring 自动注册。
 * </p>
 */
@Slf4j
public class MarkdownMemoryRepository implements MemoryRepository {

	/** 文档文件后缀 */
	private static final String MD_EXT = ".md";

	/** frontmatter 结束/起始定界符（对齐项目 FrontmatterParser 的 {@code ---} 结构） */
	private static final String FRONTMATTER_DELIMITER = "---";

	/** 缺省来源（对齐领域 MemoryMetadata.create 的默认值） */
	private static final String DEFAULT_SOURCE = "MANUAL";

	/** 会话历史类记忆类型 —— 用于 excludeSessionTypes 过滤 */
	private static final List<MemoryType> SESSION_TYPES = List.of(MemoryType.SESSION_SUMMARY,
			MemoryType.SESSION_INSIGHT);

	/** 写锁：串行化所有写操作，防止并发保存交错覆盖 */
	private final ReentrantLock writeLock = new ReentrantLock();

	private final BusinessConfigHolder configHolder;

	/** 测试辅助：非空时优先于配置直接作为存储目录 */
	private final Path dirOverride;

	/** 主构造（由 {@code MemoryRepositoryFactoryImpl} 创建）；多构造器下保留显式无注解主构造 */
	public MarkdownMemoryRepository(BusinessConfigHolder configHolder) {
		this(configHolder, null);
	}

	/** 测试辅助构造：dirOverride 优先于配置，绕过 BusinessConfigHolder（可为 null） */
	public MarkdownMemoryRepository(BusinessConfigHolder configHolder, Path dirOverride) {
		this.configHolder = configHolder;
		this.dirOverride = dirOverride;
	}

	@Override
	public Memory save(Memory memory) {
		writeLock.lock();
		try {
			atomicWrite(memory);
		}
		finally {
			writeLock.unlock();
		}
		return memory;
	}

	@Override
	public Optional<Memory> mutate(MemoryId id, UnaryOperator<Memory> mutator) {
		writeLock.lock();
		try {
			Optional<Memory> current = findById(id);
			if (current.isEmpty()) {
				return Optional.empty();
			}
			Memory result = mutator.apply(current.get());
			if (result == null) {
				return Optional.empty();
			}
			atomicWrite(result);
			return Optional.of(result);
		}
		finally {
			writeLock.unlock();
		}
	}

	@Override
	public Optional<Memory> findById(MemoryId id) {
		Path file = fileOf(id);
		if (!Files.exists(file)) {
			return Optional.empty();
		}
		return decode(file);
	}

	@Override
	public List<Memory> search(MemoryQuery query) {
		return filterQuery(loadAll(), query, true, true).stream()
			.map(Memory.class::cast)
			.sorted(Comparator.comparing(m -> m.id().value()))
			.limit(positiveTopK(query))
			.toList();
	}

	@Override
	public List<ScoredMemory> searchScored(MemoryQuery query) {
		return filterQuery(loadAll(), query, true, true).stream()
			.map(m -> new ScoredMemory(m, 0.0, 0, 0.0))
			.sorted(Comparator.comparing(m -> m.memory().id().value()))
			.limit(positiveTopK(query))
			.toList();
	}

	@Override
	public float maxSimilarity(MemoryQuery query) {
		// 文档型降级：无 embedding，恒返 0（查重按新建处理，不阻断保存）。
		return 0.0f;
	}

	@Override
	public List<Memory> listAll(MemoryQuery query) {
		return filterQuery(loadAll(), query, false, false).stream()
			.map(Memory.class::cast)
			.sorted(Comparator.comparing(m -> m.id().value()))
			.toList();
	}

	@Override
	public void delete(MemoryId id) {
		writeLock.lock();
		try {
			Files.deleteIfExists(fileOf(id));
		}
		catch (IOException e) {
			throw new UncheckedIOException("删除记忆文档失败: " + id, e);
		}
		finally {
			writeLock.unlock();
		}
	}

	@Override
	public long countByStatus(String status) {
		return loadAll().stream().filter(m -> m.status().name().equals(status)).count();
	}

	@Override
	public Map<String, Long> countByAllStatuses() {
		Map<String, Long> result = new HashMap<>();
		for (Memory m : loadAll()) {
			result.merge(m.status().name(), 1L, Long::sum);
		}
		return result;
	}

	@Override
	public List<Memory> listAll() {
		return loadAll().stream().sorted(Comparator.comparing(m -> m.id().value())).toList();
	}

	// ==================== 目录 ====================

	/**
	 * 解析文档存储目录：dirOverride（测试）→ 配置 storePath → 领域默认目录。
	 * <p>
	 * 配置缺失或异常时回退领域默认 {@code ~/.yuemoagent/memory-documents}（由
	 * {@link DocumentStore#defaultStorePath()} 提供）。路径解析失败直接抛异常（fail fast），不静默降级到 tmpdir。
	 * </p>
	 */
	Path directory() {
		if (dirOverride != null) {
			return dirOverride;
		}
		if (configHolder == null || configHolder.current() == null || configHolder.current().memory() == null) {
			return Path.of(DocumentStore.defaultStorePath());
		}
		var documentStore = configHolder.current().memory().documentStore();
		String storePath = documentStore == null ? DocumentStore.defaultStorePath()
				: documentStore.storePathOrDefault();
		return Path.of(storePath);
	}

	/** 记忆文件路径：&lt;dir&gt;/&lt;id&gt;.md */
	private Path fileOf(MemoryId id) {
		return directory().resolve(id.value() + MD_EXT);
	}

	// ==================== 原子写 ====================

	/**
	 * 原子写磁盘：同目录临时文件 + {@code Files.move(..., REPLACE_EXISTING)} 替换。
	 * <p>
	 * 镜像领域语义：save 即整段覆写（新文件写 frontmatter + 正文），不存在半条记录状态。 临时文件建在目标同目录保证同文件系统， move
	 * 为原子重命名；个别文件系统不支持 {@code ATOMIC_MOVE} 时退化为普通 REPLACE_EXISTING 的 move。
	 * </p>
	 */
	private void atomicWrite(Memory memory) {
		Path dir = directory();
		Path target = dir.resolve(memory.id().value() + MD_EXT);
		try {
			Files.createDirectories(dir);
			Path tmp = Files.createTempFile(dir, memory.id().value(), ".tmp");
			Files.writeString(tmp, encodeMemory(memory), StandardCharsets.UTF_8);
			try {
				Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			}
			catch (AtomicMoveNotSupportedException e) {
				// 文件系统不支持原子 move，降级为普通替换（仍是同目录 rename，绝大多数平台原子）
				Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
			}
		}
		catch (IOException e) {
			throw new UncheckedIOException("写入记忆文档失败: " + memory.id(), e);
		}
	}

	// ==================== frontmatter 编解码 ====================

	/** Memory → 完整文件内容（frontmatter + 空行 + 正文） */
	private String encodeMemory(Memory m) {
		MemoryMetadata md = m.metadata();
		StringBuilder sb = new StringBuilder();
		sb.append(FRONTMATTER_DELIMITER).append('\n');
		field(sb, "id", quote(m.id().value()));
		field(sb, "type", quote(m.type().name()));
		field(sb, "scope", quote(m.scope().name()));
		field(sb, "status", quote(m.status().name()));
		field(sb, "importance", String.valueOf(m.importance()));
		field(sb, "createdAt", quote(m.createdAt().toString()));
		field(sb, "updatedAt", quote(m.updatedAt().toString()));
		field(sb, "lastAccessedAt", quote(m.lastAccessedAt().toString()));
		field(sb, "accessCount", String.valueOf(m.accessCount()));
		if (m.supersededBy() != null) {
			field(sb, "supersededBy", quote(m.supersededBy()));
		}
		field(sb, "source", quote(md.source() != null ? md.source() : DEFAULT_SOURCE));
		if (md.workspaceId() != null) {
			field(sb, "workspaceId", quote(md.workspaceId()));
		}
		if (md.sessionId() != null) {
			field(sb, "sessionId", quote(md.sessionId()));
		}
		if (!md.tags().isEmpty()) {
			field(sb, "tags", quote(String.join(",", md.tags().keySet())));
		}
		String extraJson = encodeExtra(md.extra());
		if (extraJson != null) {
			field(sb, "extra", extraJson);
		}
		sb.append(FRONTMATTER_DELIMITER).append("\n\n");
		sb.append(m.content() != null ? m.content() : "");
		return sb.toString();
	}

	/** 追加一行 {@code key: value} */
	private static void field(StringBuilder sb, String key, String value) {
		sb.append(key).append(": ").append(value).append('\n');
	}

	/** 用双引号包裹的字符串字面量（简单值，内容不含换行/不可控引号） */
	private static String quote(String value) {
		return "\"" + value + "\"";
	}

	/**
	 * extra → 反引号定界的单值 JSON 字符串：`{"k":"v"}`；JSON 内的反引号转义为 {@code \`}。 空 map 返回
	 * null（不写该字段，读回为空 map）。
	 */
	private String encodeExtra(Map<String, Object> extra) {
		if (extra == null || extra.isEmpty()) {
			return null;
		}
		String json = JacksonUtils.getDefaultJsonMapper().writeValueAsString(extra);
		return "`" + json.replace("`", "\\`") + "`";
	}

	/** 解析单值：去双引号或反引号定界（反引号内还原 {@code \`} → {@code `}），否则返回原值 */
	private static String unquote(String raw) {
		String s = raw.trim();
		if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
			return s.substring(1, s.length() - 1);
		}
		if (s.length() >= 2 && s.startsWith("`") && s.endsWith("`")) {
			return s.substring(1, s.length() - 1).replace("\\`", "`");
		}
		return s;
	}

	/** 读取并解析单个记忆文件为领域 Memory（解析失败返回 empty 并告警） */
	private Optional<Memory> decode(Path file) {
		try {
			String content = Files.readString(file, StandardCharsets.UTF_8);
			if (!content.startsWith(FRONTMATTER_DELIMITER)) {
				log.warn("[MEMORY-MD] 记忆文件缺少 frontmatter，跳过: {}", file);
				return Optional.empty();
			}
			int second = content.indexOf('\n' + FRONTMATTER_DELIMITER, FRONTMATTER_DELIMITER.length());
			if (second < 0) {
				log.warn("[MEMORY-MD] 记忆文件 frontmatter 未闭合，跳过: {}", file);
				return Optional.empty();
			}
			String fmBlock = content.substring(FRONTMATTER_DELIMITER.length(), second);
			String body = content.substring(second + FRONTMATTER_DELIMITER.length() + 1).trim();
			Map<String, String> fields = parseFields(fmBlock);
			return Optional.of(buildMemory(fields, body));
		}
		catch (Exception e) {
			log.warn("[MEMORY-MD] 解析记忆文件失败，跳过: {} ({})", file, e.getMessage());
			return Optional.empty();
		}
	}

	/** 逐行解析 frontmatter 裸字段（key: value → key: 未去引号的原始值） */
	private static Map<String, String> parseFields(String fmBlock) {
		Map<String, String> fields = new HashMap<>();
		for (String line : fmBlock.split("\n")) {
			String t = line.strip();
			int idx = t.indexOf(':');
			if (idx <= 0) {
				continue;
			}
			fields.put(t.substring(0, idx).trim(), t.substring(idx + 1).trim());
		}
		return fields;
	}

	/** 由 frontmatter 字段 + 正文重建 Memory */
	private Memory buildMemory(Map<String, String> fields, String body) {
		MemoryType type = MemoryType.valueOf(unquote(fields.get("type")));
		MemoryScope scope = MemoryScope.valueOf(unquote(fields.get("scope")));
		MemoryStatus status = MemoryStatus.valueOf(unquote(fields.get("status")));
		float importance = unquote(fields.get("importance")).isBlank() ? 0.5f
				: Float.parseFloat(unquote(fields.get("importance")));
		Instant createdAt = Instant.parse(unquote(fields.get("createdAt")));
		Instant updatedAt = Instant.parse(unquote(fields.get("updatedAt")));
		Instant lastAccessedAt = Instant.parse(unquote(fields.get("lastAccessedAt")));
		int accessCount = fields.containsKey("accessCount") ? Integer.parseInt(unquote(fields.get("accessCount"))) : 0;
		String supersededBy = fields.containsKey("supersededBy") ? unquote(fields.get("supersededBy")) : null;

		Map<String, String> tags = new HashMap<>();
		if (fields.containsKey("tags")) {
			for (String t : unquote(fields.get("tags")).split(",")) {
				if (!t.isBlank()) {
					tags.put(t, t);
				}
			}
		}
		String source = fields.containsKey("source") ? unquote(fields.get("source")) : DEFAULT_SOURCE;
		String workspaceId = fields.containsKey("workspaceId") ? unquote(fields.get("workspaceId")) : null;
		String sessionId = fields.containsKey("sessionId") ? unquote(fields.get("sessionId")) : null;
		Map<String, Object> extra = fields.containsKey("extra") ? parseExtraJson(unquote(fields.get("extra")))
				: Map.of();

		MemoryMetadata metadata = MemoryMetadata.create(tags, source, workspaceId, sessionId, extra);
		return Memory.rebuild(MemoryId.of(unquote(fields.get("id"))), body, type, scope, metadata, createdAt, updatedAt,
				lastAccessedAt, accessCount, status, importance, supersededBy);
	}

	/** 反引号定界 JSON 串 → Map（解析失败返回空 map 并告警，不阻断单条记忆读取） */
	private Map<String, Object> parseExtraJson(String json) {
		if (json == null || json.isBlank()) {
			return Map.of();
		}
		try {
			return JacksonUtils.getDefaultJsonMapper().readValue(json, Map.class);
		}
		catch (Exception e) {
			log.warn("[MEMORY-MD] extra 字段 JSON 解析失败，忽略: {}", e.getMessage());
			return Map.of();
		}
	}

	// ==================== 查询/过滤 ====================

	/** 全量扫描目录，加载所有可解析的记忆文件 */
	private List<Memory> loadAll() {
		List<Memory> result = new ArrayList<>();
		Path dir = directory();
		if (!Files.isDirectory(dir)) {
			return result;
		}
		try (var stream = Files.list(dir)) {
			stream.filter(p -> p.getFileName().toString().endsWith(MD_EXT))
				.sorted(Comparator.comparing(p -> p.getFileName().toString()))
				.forEach(p -> decode(p).ifPresent(result::add));
		}
		catch (IOException e) {
			log.warn("[MEMORY-MD] 扫描记忆目录失败: {}", e.getMessage());
		}
		return result;
	}

	/**
	 * 按查询条件纯元数据过滤 + 可选关键词包含匹配。
	 * @param statusDefaultActive <code>true</code>（search/searchScored）时 statuses 为空默认为仅
	 * ACTIVE； <code>false</code>（listAll）时 statuses 为空不做状态过滤
	 * @param applyKeyword <code>true</code> 时使用 query.query() 做大小写不敏感的子串命中过滤
	 */
	private List<Memory> filterQuery(List<Memory> all, MemoryQuery query, boolean statusDefaultActive,
			boolean applyKeyword) {
		String keyword = applyKeyword && query.query() != null && !query.query().isBlank() ? query.query().toLowerCase()
				: null;
		return all.stream().filter(m -> matches(m, query, statusDefaultActive, keyword)).toList();
	}

	/** 单条记忆是否命中过滤/关键词条件 */
	private boolean matches(Memory m, MemoryQuery query, boolean statusDefaultActive, String keyword) {
		List<MemoryStatus> statuses = query.statuses();
		if (statuses == null || statuses.isEmpty()) {
			if (statusDefaultActive && m.status() != MemoryStatus.ACTIVE) {
				return false;
			}
		}
		else if (!statuses.contains(m.status())) {
			return false;
		}

		if (query.types() != null && !query.types().isEmpty() && !query.types().contains(m.type())) {
			return false;
		}
		if (query.scopes() != null && !query.scopes().isEmpty() && !query.scopes().contains(m.scope())) {
			return false;
		}

		if (query.workspaceId() != null) {
			if (query.includeGlobal()) {
				// 当前工作区上下文：GLOBAL 记忆（无 workspaceId）与当前工作区记忆均可见
				if (m.metadata().workspaceId() != null && !m.metadata().workspaceId().equals(query.workspaceId())) {
					return false;
				}
			}
			else if (!query.workspaceId().equals(m.metadata().workspaceId())) {
				return false;
			}
		}

		if (query.sessionId() != null && !query.sessionId().equals(m.metadata().sessionId())) {
			return false;
		}

		if (query.excludeSessionTypes() && SESSION_TYPES.contains(m.type())) {
			return false;
		}

		if (keyword != null) {
			String content = m.content() == null ? "" : m.content().toLowerCase();
			if (!content.contains(keyword)) {
				return false;
			}
		}
		return true;
	}

	/** topK <= 0 视为不限（limit 需正数，这里归并为整型极大值避免误截断） */
	private static long positiveTopK(MemoryQuery query) {
		return query.topK() > 0 ? query.topK() : Long.MAX_VALUE;
	}

}