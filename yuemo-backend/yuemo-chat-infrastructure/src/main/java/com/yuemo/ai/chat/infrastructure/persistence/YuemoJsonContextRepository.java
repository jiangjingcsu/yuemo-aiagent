package com.yuemo.ai.chat.infrastructure.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.model.configuration.AppContext;
import com.yuemo.ai.chat.domain.port.repository.ContextRepository;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import org.springframework.stereotype.Component;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * JSON 文件应用上下文仓储实现（策略 A：内存缓存 + 写时加锁持久化）。
 * <p>
 * 实现 domain 层的 {@link ContextRepository} 端口，将 {@link AppContext} 持久化到
 * {@link WorkspaceLayout#contextFile()}（{@code ~/.yuemoagent/context.json}）。 原
 * {@code YuemoJsonPreferencesRepository}，因领域模型改名（UserPreferences->AppContext） 与文件改名
 * （preferences.json->context.json）而同步重命名。
 * </p>
 * <p>
 * <b>缓存策略</b>：启动时懒加载 context.json 到 {@link #cache}（volatile），后续 {@link #load()}
 * 直接返回内存值，不读盘。{@link #save(AppContext)} 和 {@link #update(Function)} 在
 * {@link #writeLock} 保护下更新缓存并持久化，保证 read-modify-write 原子性。
 * </p>
 * <p>
 * 写入策略：覆盖式写入 + 原子替换（委托 {@link AtomicFileWriter}），避免写一半崩溃导致状态损坏。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["load()"] --> B{"cache 已初始化?"}
 *     B -- 否 --> C["从文件加载 + 填充 cache"]
 *     B -- 是 --> D["直接返回 cache"]
 *     C --> D
 *     E["save(ctx)"] --> F["writeLock.lock()"]
 *     F --> G["更新 cache = ctx"]
 *     G --> H["AtomicFileWriter.atomicWrite"]
 *     H --> I["writeLock.unlock()"]
 *     J["update(fn)"] --> K["writeLock.lock()"]
 *     K --> L["读取 cache 当前值"]
 *     L --> M["fn.apply(current)"]
 *     M --> N{"引用未变?"}
 *     N -- 是 --> O["跳过持久化"]
 *     N -- 否 --> P["更新 cache + 持久化"]
 *     O --> Q["writeLock.unlock()"]
 *     P --> Q
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public final class YuemoJsonContextRepository implements ContextRepository {

	private final ObjectMapper objectMapper;

	/** 内存缓存，volatile 保证多线程可见性。首次 load 时懒加载 */
	private volatile AppContext cache;

	/** 保护 cache 读取 + 文件持久化的复合操作（read-modify-write） */
	private final ReentrantLock writeLock = new ReentrantLock();

	public YuemoJsonContextRepository(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	@Override
	public AppContext load() {
		AppContext cached = cache;
		if (cached != null) {
			return cached;
		}
		// 懒加载：首次访问从文件读取
		writeLock.lock();
		try {
			if (cache == null) {
				cache = loadFromFile();
			}
			return cache;
		}
		finally {
			writeLock.unlock();
		}
	}

	@Override
	public void save(AppContext context) {
		writeLock.lock();
		try {
			persist(context);
			cache = context;
		}
		finally {
			writeLock.unlock();
		}
	}

	@Override
	public AppContext update(Function<AppContext, AppContext> updater) {
		writeLock.lock();
		try {
			if (cache == null) {
				cache = loadFromFile();
			}
			AppContext current = cache;
			AppContext updated = updater.apply(current);
			if (updated != current) {
				persist(updated);
				cache = updated;
			}
			return updated;
		}
		finally {
			writeLock.unlock();
		}
	}

	// ============ 私有方法 ============

	/** 从磁盘文件加载 AppContext（不经过缓存） */
	private AppContext loadFromFile() {
		Path file = WorkspaceLayout.contextFile();
		if (!Files.exists(file)) {
			return AppContext.empty();
		}
		String content;
		try {
			content = Files.readString(file);
		}
		catch (IOException e) {
			throw new IllegalStateException("读取 context.json 失败: " + file, e);
		}
		if (content.isBlank()) {
			return AppContext.empty();
		}
		try {
			return objectMapper.readValue(content, AppContext.class);
		}
		catch (Exception e) {
			log.warn("context.json 格式错误，已忽略并使用空上下文: {}", file, e);
			return AppContext.empty();
		}
	}

	/** 持久化 AppContext 到磁盘文件 */
	private void persist(AppContext context) {
		Path file = WorkspaceLayout.contextFile();
		try {
			AtomicFileWriter.ensureDirectoryExists(file.getParent());
			String json = objectMapper.writeValueAsString(context);
			AtomicFileWriter.atomicWrite(file, json);
		}
		catch (IOException e) {
			throw new IllegalStateException("保存 context.json 失败: " + file, e);
		}
	}

}
