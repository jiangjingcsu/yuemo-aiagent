package com.yuemo.ai.chat.domain.model.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

import com.yuemo.ai.chat.domain.model.shared.Timestamps;

/**
 * 工作区聚合根。
 * <p>
 * 职责：封装一个工作目录及其附加目录集合，提供路径安全边界校验，承载项目级配置作用域。 一个 Workspace 可包含多个
 * Session，由前端选择当前活跃 Workspace（参考 TRAE Work CN 设计，后端无状态响应请求）。
 * </p>
 * <p>
 * 业务不变量：
 * <ul>
 * <li>主工作目录（cwd）不能为空</li>
 * <li>附加目录不能与主目录重复</li>
 * <li>所有路径安全检查必须通过 isInsideWorkspace 方法（防越狱）</li>
 * </ul>
 * </p>
 * <p>
 * 工作区创建与路径校验流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A1["create(name, cwd)"] --> B1["初始化 Workspace<br/>附加目录为空<br/>产出 WorkspaceCreatedEvent"]
 *     B1 --> C1["返回 Workspace"]
 *
 *     A2["addAdditionalDir(dir)"] --> B2{"dir 已存在?"}
 *     B2 -- 是 --> C2["抛出异常"]
 *     B2 -- 否 --> D2["添加到附加目录集合<br/>更新时间戳"]
 *     D2 --> E2["返回新实例"]
 *
 *     A3["isInsideWorkspace(path)"] --> B3{"path 在 cwd 下?"}
 *     B3 -- 是 --> C3["返回 true"]
 *     B3 -- 否 --> D3{"path 在任一附加目录下?"}
 *     D3 -- 是 --> C3
 *     D3 -- 否 --> E3["返回 false"]
 * ```
 * @formatter:on
 */
public final class Workspace {

	private final WorkspaceId id;

	private final String name;

	private final Path cwd;

	private final Set<Path> additionalDirs;

	private final Timestamps timestamps;

	private Workspace(WorkspaceId id, String name, Path cwd, Set<Path> additionalDirs, Timestamps timestamps) {
		if (id == null) {
			throw new IllegalArgumentException("工作区 ID 不能为空");
		}
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("工作区名称不能为空");
		}
		if (cwd == null) {
			throw new IllegalArgumentException("主工作目录不能为空");
		}
		if (timestamps == null) {
			throw new IllegalArgumentException("时间戳不能为空");
		}
		this.id = id;
		this.name = name;
		this.cwd = cwd.toAbsolutePath().normalize();
		this.additionalDirs = new LinkedHashSet<>(additionalDirs == null ? Set.of() : additionalDirs);
		this.timestamps = timestamps;
	}

	/**
	 * 工厂方法：创建新工作区。
	 * @param name 工作区名称
	 * @param cwd 主工作目录
	 */
	public static Workspace create(String name, Path cwd) {
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("工作区名称不能为空");
		}
		if (cwd == null) {
			throw new IllegalArgumentException("主工作目录不能为空");
		}
		WorkspaceId id = WorkspaceId.generate();
		Timestamps timestamps = Timestamps.create();
		return new Workspace(id, name, cwd, Set.of(), timestamps);
	}

	/** 从持久化数据重构工作区（不产出领域事件） */
	public static Workspace reconstitute(WorkspaceId id, String name, Path cwd, Set<Path> additionalDirs,
			Timestamps timestamps) {
		return new Workspace(id, name, cwd, additionalDirs, timestamps);
	}

	/**
	 * 添加附加工作目录。
	 * @param dir 附加目录路径
	 * @return 新的工作区实例（原实例不变）
	 * @throws IllegalArgumentException 目录已存在或与主目录重复
	 */
	public Workspace addAdditionalDir(Path dir) {
		if (dir == null) {
			throw new IllegalArgumentException("附加目录不能为空");
		}
		Path normalized = dir.toAbsolutePath().normalize();
		if (normalized.equals(cwd)) {
			throw new IllegalArgumentException("附加目录不能与主目录重复");
		}
		if (additionalDirs.contains(normalized)) {
			throw new IllegalArgumentException("附加目录已存在: " + normalized);
		}
		Set<Path> newDirs = new LinkedHashSet<>(additionalDirs);
		newDirs.add(normalized);
		return new Workspace(id, name, cwd, newDirs, timestamps.touch());
	}

	/**
	 * 判断路径是否在工作区允许范围内（主目录或附加目录下）。
	 * <p>
	 * 核心安全方法：所有工具操作前的路径校验必须通过此方法，防止越狱访问。
	 * </p>
	 * @param path 待检查的路径
	 * @return 在允许范围内返回 true，否则 false
	 */
	public boolean isInsideWorkspace(Path path) {
		if (path == null) {
			return false;
		}
		Path normalized = path.toAbsolutePath().normalize();
		if (isUnder(cwd, normalized)) {
			return true;
		}
		for (Path additionalDir : additionalDirs) {
			if (isUnder(additionalDir, normalized)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 安全解析相对路径为主目录下的绝对路径。
	 * <p>
	 * 如果路径是绝对的，直接返回（前提是在工作区内）； 如果是相对的，解析为 cwd 下的绝对路径。
	 * </p>
	 * @param relative 相对路径或绝对路径字符串
	 * @return 解析后的绝对路径
	 * @throws IllegalArgumentException 路径越狱（解析后不在工作区内）
	 */
	public Path resolveSafe(String relative) {
		if (relative == null || relative.isBlank()) {
			throw new IllegalArgumentException("路径不能为空");
		}
		Path resolved = Path.of(relative);
		Path absolute = resolved.isAbsolute() ? resolved.normalize() : cwd.resolve(resolved).normalize();
		if (!isInsideWorkspace(absolute)) {
			throw new IllegalArgumentException("路径越狱，不在工作区允许范围内: " + absolute);
		}
		return absolute;
	}

	/**
	 * 安全解析路径到主工作目录（cwd）子树内（= {@link #resolvePath(String)} +
	 * {@link #checkPathSafety(Path)}）。
	 * <p>
	 * 便捷方法，供自检/直接调用场景使用。工具调用场景由外层 {@code ParallelToolCallingManager} 分开调
	 * {@link #resolvePath} + {@link #checkPathSafety}——外层做完安全决策后，内层 {@code ToolPolicy} 只调
	 * {@link #resolvePath}（不做安全检查），避免内外层重复检查的 bypass 标志透传。
	 * </p>
	 * <p>
	 * 与 {@link #resolveSafe(String)} 的差异：本方法仅检查 cwd 子树（工具沙箱场景）， resolveSafe 检查整个
	 * workspace（cwd + additionalDirs，供应用层路径解析）。
	 * </p>
	 * @param relativeOrAbsolutePath 相对路径（相对 cwd）或绝对路径
	 * @return 解析后的绝对路径（已 normalize 或为真实路径）
	 * @throws SecurityException 路径越权或解析失败时抛出
	 */
	public Path resolveWithinMainDir(String relativeOrAbsolutePath) {
		Path resolved = resolvePath(relativeOrAbsolutePath);
		return checkPathSafety(resolved);
	}

	/**
	 * 纯路径解析：相对路径 → 绝对路径 + URL 拦截 + 符号链接解析/归一化。
	 * <p>
	 * <b>不做 cwd 子树安全检查</b>——安全检查由 {@link #checkPathSafety(Path)} 或外层
	 * {@code ParallelToolCallingManager} 负责。内层 {@code ToolPolicy} 调本方法得到解析后的 Path 供
	 * executor 使用，不再需要 {@code pathSafetyBypass} 标志协调内外层重复检查。
	 * </p>
	 * <p>
	 * 已存在路径用 {@link Path#toRealPath()} 解析真实路径（防 symlink 绕过）； 不存在路径（NoSuchFileException） 走
	 * {@link Path#normalize()} 词法归一化。
	 * </p>
	 * @param relativeOrAbsolutePath 相对路径（相对 cwd）或绝对路径
	 * @return 解析后的绝对路径（已 toRealPath 或 normalize）
	 * @throws IllegalArgumentException 路径为 null 或空白
	 * @throws SecurityException 路径是 URL（http/https/ftp）
	 */
	public Path resolvePath(String relativeOrAbsolutePath) {
		// X-5: 入口 null/blank 校验，避免 isAbsolute(null) 触发 NPE（input.file_path() 为 null 时）
		if (relativeOrAbsolutePath == null || relativeOrAbsolutePath.isBlank()) {
			throw new IllegalArgumentException("路径不能为 null 或空白");
		}
		// ponytail: LLM 可能误传 URL 当本地路径，直接拒绝（不做通用协议嗅探，只挡常见 scheme）
		// 天花板：file://、mailto: 等非常见 scheme 不在拦截范围；Windows 盘符路径不会误伤
		if (relativeOrAbsolutePath.startsWith("http://") || relativeOrAbsolutePath.startsWith("https://")
				|| relativeOrAbsolutePath.startsWith("ftp://")) {
			throw new SecurityException("路径不能是 URL，仅支持本地文件路径: " + relativeOrAbsolutePath);
		}
		Path resolved = isAbsolute(relativeOrAbsolutePath) ? Path.of(relativeOrAbsolutePath)
				: cwd.resolve(relativeOrAbsolutePath);
		// 解析符号链接到真实目标 + normalize 兜底（路径不存在时 toRealPath 抛异常，走 normalize）
		try {
			return resolved.toRealPath();
		}
		catch (IOException e) {
			return resolved.normalize();
		}
	}

	/**
	 * 安全校验：检查路径是否在 cwd 子树内，含 symlink 防护。
	 * <p>
	 * 仅检查 this.cwd 子树，不检查 additionalDirs。对已存在路径用 {@link Path#toRealPath()} 解析真实路径（防
	 * symlink 绕过 startsWith 检查）； 对不存在的路径（NoSuchFileException）先做 {@link Path#normalize()}
	 * 词法检查，再向上查找已存在的祖先目录做 toRealPath 校验， 防止路径中存在指向 cwd 外的 symlink 目录时绕过词法检查。
	 * </p>
	 * <p>
	 * 由外层 {@code ParallelToolCallingManager} 在 callback.call 前调用——路径越权时调
	 * {@code handlePathSafetyViolation} 做用户询问/拒绝，Allow 时不调本方法（直接放行）。 内层
	 * {@code ToolPolicy} 不再调本方法（安全责任归外层单点）。
	 * </p>
	 * @param resolved 已解析的绝对路径（由 {@link #resolvePath(String)} 产出）
	 * @return 安全检查通过后的真实路径（已 toRealPath 或 normalize）
	 * @throws SecurityException 路径越权或解析失败时抛出
	 */
	public Path checkPathSafety(Path resolved) {
		Path normalizedCwd = cwd.normalize();
		try {
			Path realPath = resolved.toRealPath();
			Path realCwd = cwd.toRealPath();
			if (!realPath.startsWith(realCwd)) {
				throw new SecurityException("路径越权，拒绝访问 cwd 外的路径: " + resolved);
			}
			return realPath;
		}
		catch (NoSuchFileException e) {
			Path normalized = resolved.normalize();
			// 词法检查：防止 ../ 逃逸
			if (!normalized.startsWith(normalizedCwd)) {
				throw new SecurityException("路径越权，拒绝访问 cwd 外的路径: " + resolved);
			}
			// F-3/X-6: 向上查找已存在的祖先目录做 toRealPath 校验，防止 symlink 目录绕过
			Path existingAncestor = findExistingAncestor(normalized);
			if (existingAncestor == null) {
				throw new SecurityException("路径解析失败，无法找到已存在的祖先目录: " + resolved);
			}
			try {
				Path realAncestor = existingAncestor.toRealPath();
				Path realCwd = cwd.toRealPath();
				if (!realAncestor.startsWith(realCwd)) {
					throw new SecurityException("路径越权，拒绝访问 cwd 外的路径: " + resolved);
				}
			}
			catch (IOException ioe) {
				throw new SecurityException("路径解析失败: " + resolved, ioe);
			}
			return normalized;
		}
		catch (IOException e) {
			throw new SecurityException("路径解析失败: " + resolved, e);
		}
	}

	/**
	 * 查找路径的最近已存在祖先目录（含自身）。
	 * <p>
	 * 用于不存在路径的 symlink 防护：向上遍历直到找到已存在的祖先，对其做 toRealPath 校验。 ponytail: Files.exists 默认跟随
	 * symlink，已存在的 symlink 目录会被识别为存在， 其 toRealPath 会解析到真实目标。
	 * </p>
	 * @param path 待检查路径
	 * @return 最近已存在的祖先目录；若连根都不存在则返回 null
	 */
	private static Path findExistingAncestor(Path path) {
		Path current = path;
		while (current != null && !Files.exists(current)) {
			current = current.getParent();
		}
		return current;
	}

	/** 判断路径是否为绝对路径（Unix `/` 开头或 Windows `X:` 盘符） */
	private static boolean isAbsolute(String path) {
		return path.startsWith("/") || (path.length() >= 2 && path.charAt(1) == ':');
	}

	/** 判断 child 是否在 parent 目录下（含自身） */
	private boolean isUnder(Path parent, Path child) {
		return child.equals(parent) || child.startsWith(parent);
	}

	// ============ Getter ============

	public WorkspaceId id() {
		return id;
	}

	public String name() {
		return name;
	}

	public Path cwd() {
		return cwd;
	}

	/** 不可变附加目录集合 */
	public Set<Path> additionalDirs() {
		return Collections.unmodifiableSet(additionalDirs);
	}

	public Timestamps timestamps() {
		return timestamps;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}
		if (!(o instanceof Workspace other)) {
			return false;
		}
		return Objects.equals(id, other.id);
	}

	@Override
	public int hashCode() {
		return Objects.hash(id);
	}

}
