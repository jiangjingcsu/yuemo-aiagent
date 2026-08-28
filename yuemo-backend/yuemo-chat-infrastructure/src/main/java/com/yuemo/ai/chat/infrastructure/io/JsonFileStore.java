package com.yuemo.ai.chat.infrastructure.io;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.infrastructure.persistence.AtomicFileWriter;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * 基础设施层通用 JSON 文件存储抽象基类：封装 load/save 的 IO 与异常处理模板。
 *
 * <p>
 * 供 MCP（{@code McpConfigLoader}/{@code McpAuthFileStore}）、Chat
 * （{@code ChatSettingsLoader}）等多个加载器复用，消除 load（exists→readString→isBlank→readValue）与
 * save（createDirectories→writeValueAsString→writeString）的重复代码。子类只需提供文件路径、根类型与 empty 兜底值。
 * </p>
 *
 * <p>
 * <b>加载策略</b>（fail-fast）：文件不存在/为空时返回 {@link #emptyValue()}，应用仍可启动； 文件存在但 JSON 格式错误时抛
 * {@link IllegalStateException}，明确告知用户修复配置。
 * </p>
 *
 * <p>
 * <b>保存策略</b>：{@link ReentrantLock} + {@link AtomicFileWriter#atomicWrite(Path, String)}
 * 原子替换， 避免崩溃时留下半截 JSON。父目录不存在时自动创建。 选 ReentrantLock 而非 synchronized：本服务运行在虚拟线程池上，
 * synchronized 在持锁阻塞时会 pin 虚拟线程到载体线程，ReentrantLock 不触发 pinning。
 * </p>
 *
 * @param <T> 根 JSON 类型
 */
@Slf4j
public abstract class JsonFileStore<T> {

	private final ObjectMapper objectMapper;

	private final Path filePath;

	private final Class<T> rootType;

	/** 日志标识（如 {@code "mcp.json"} / {@code "settings.json"}），用于异常与日志消息 */
	private final String fileDescription;

	/** 保护 save 的读-改-写复合操作（load -> 修改 -> save），避免并发覆盖 */
	private final ReentrantLock saveLock = new ReentrantLock();

	protected JsonFileStore(ObjectMapper objectMapper, Path filePath, Class<T> rootType, String fileDescription) {
		this.objectMapper = objectMapper;
		this.filePath = filePath;
		this.rootType = rootType;
		this.fileDescription = fileDescription;
	}

	/**
	 * 文件不存在或为空时的兜底返回值（通常为 empty 配置对象，如 {@code McpConfigFile.empty()}）。
	 */
	protected abstract T emptyValue();

	/**
	 * 加载完整 JSON 配置。
	 * <p>
	 * 文件不存在或为空时返回 {@link #emptyValue()}，应用仍可启动； 文件存在但 JSON 格式错误时抛
	 * {@link IllegalStateException}。
	 * </p>
	 */
	protected T load() {
		if (!Files.exists(filePath)) {
			log.warn("{} 不存在: {}，加载为空。", fileDescription, filePath);
			return emptyValue();
		}
		String content;
		try {
			content = Files.readString(filePath);
		}
		catch (IOException e) {
			throw new IllegalStateException("读取 " + fileDescription + " 失败: " + filePath, e);
		}
		if (content.isBlank()) {
			log.warn("{} 内容为空: {}，加载为空。", fileDescription, filePath);
			return emptyValue();
		}
		try {
			return objectMapper.readValue(content, rootType);
		}
		catch (Exception e) {
			throw new IllegalStateException(fileDescription + " 格式错误，请检查文件内容: " + filePath + "（" + e.getMessage() + "）",
					e);
		}
	}

	/**
	 * 保存完整配置到文件（{@link ReentrantLock} + 原子替换写）。
	 * <p>
	 * 父目录不存在时自动创建，文件以缩进 2 空格写入。 子类的 saveXxx 方法（如 saveServer/saveToken）内部 load → 修改 → save
	 * 调用此方法实现全量覆盖。
	 * </p>
	 * <p>
	 * 实现使用 {@link AtomicFileWriter#atomicWrite(Path, String)}：先写临时文件再原子替换， 避免崩溃时留下半截 JSON
	 * 导致下次启动反序列化失败。
	 * </p>
	 */
	public void save(T value) {
		saveLock.lock();
		try {
			try {
				Files.createDirectories(filePath.getParent());
			}
			catch (IOException e) {
				throw new IllegalStateException("创建 " + fileDescription + " 父目录失败: " + filePath.getParent(), e);
			}
			String content;
			try {
				// ponytail: Jackson 3.x 的 ObjectMapper 不可变（无 copy()），用
				// writerWithDefaultPrettyPrinter() 获得缩进输出
				content = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(value);
			}
			catch (Exception e) {
				throw new IllegalStateException("序列化 " + fileDescription + " 失败: " + e.getMessage(), e);
			}
			try {
				AtomicFileWriter.atomicWrite(filePath, content);
			}
			catch (IOException e) {
				throw new IllegalStateException("写入 " + fileDescription + " 失败: " + filePath, e);
			}
		}
		finally {
			saveLock.unlock();
		}
	}

	/**
	 * 宽松读取 JSON 配置文件（静态工具方法）：文件不存在/为空/IO 异常时返回 {@link Optional#empty()}， JSON 格式错误时抛
	 * {@link IllegalStateException}（fail-fast）。
	 * <p>
	 * 供无法直接继承本基类（如多路径加载、IOException 不抛异常语义）的调用方复用， 例如 {@code PermissionConfigLoader}
	 * 加载全局/项目级 permissions.json：读取失败不能阻断业务， 但格式错误必须抛异常避免安全配置被静默忽略。
	 * </p>
	 * <p>
	 * ponytail: 静态方法不打"文件不存在/为空"日志——由调用方按业务语义自行打日志（不同业务对"无配置"的日志级别不同）。
	 * </p>
	 * @param filePath 文件路径
	 * @param objectMapper Jackson 3.x ObjectMapper
	 * @param rootType 根 JSON 类型
	 * @param fileDescription 日志/异常描述（如 {@code "权限配置文件"}）
	 * @param <T> 根 JSON 类型
	 * @return 解析后的配置对象；文件不存在/为空/IO 异常时返回 {@link Optional#empty()}
	 * @throws IllegalStateException 文件存在但 JSON 格式错误
	 */
	public static <T> Optional<T> readJsonFile(Path filePath, ObjectMapper objectMapper, Class<T> rootType,
			String fileDescription) {
		if (!Files.exists(filePath)) {
			return Optional.empty();
		}
		String content;
		try {
			content = Files.readString(filePath);
		}
		catch (IOException e) {
			log.warn("读取 {} 失败: {}", fileDescription, filePath, e);
			return Optional.empty();
		}
		if (content.isBlank()) {
			return Optional.empty();
		}
		try {
			return Optional.of(objectMapper.readValue(content, rootType));
		}
		catch (Exception e) {
			throw new IllegalStateException(fileDescription + " 格式错误，请检查文件内容: " + filePath + "（" + e.getMessage() + "）",
					e);
		}
	}

}
