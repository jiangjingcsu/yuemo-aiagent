package com.yuemo.ai.chat.domain.model.capability.tool;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/**
 * 文件类型判断工具（domain 层，基于扩展名的纯字符串判断，无 IO）。
 * <p>
 * 供领域策略在 {@link ToolPolicy#decide} 中做文件类型分流（如 FileReadToolPolicy 区分 PDF/图片/文本）。 放在 domain
 * 层是因为类型分流是领域决策，domain 决策需要直接调用；infrastructure 执行器也可复用（infra 依赖 domain）。
 * </p>
 * <p>
 * <b>纯字符串判断</b>：仅按文件扩展名判断，不读取文件内容、不检查文件存在性。 文件存在性与真实类型检测（如 magic number）属于 IO 操作，由
 * infrastructure 执行器负责。
 * </p>
 */
public final class FileTypes {

	/** 支持的图片扩展名（检测到图片文件时返回元信息，不读取内容） */
	private static final Set<String> IMAGE_EXTENSIONS = Set.of(".png", ".jpg", ".jpeg", ".gif", ".bmp", ".webp");

	/** PDF 文件扩展名 */
	private static final String PDF_EXTENSION = ".pdf";

	/** 二进制文件扩展名黑名单（对齐 opencode read 工具的 extensions 集合，检测到这些扩展名直接拒绝以文本方式读取） */
	private static final Set<String> BINARY_EXTENSIONS = Set.of(".zip", ".tar", ".gz", ".exe", ".dll", ".so", ".class",
			".jar", ".war", ".7z", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".odt", ".ods", ".odp", ".bin",
			".dat", ".obj", ".o", ".a", ".lib", ".wasm", ".pyc", ".pyo");

	private FileTypes() {
	}

	/**
	 * 判断路径是否为 PDF 文件（按扩展名，纯字符串判断无 IO）。
	 * @param path 文件路径
	 * @return 扩展名为 .pdf 返回 true
	 */
	public static boolean isPdf(Path path) {
		return path.toString().toLowerCase(Locale.ROOT).endsWith(PDF_EXTENSION);
	}

	/**
	 * 判断路径是否为图片文件（按扩展名，纯字符串判断无 IO）。
	 * @param path 文件路径
	 * @return 扩展名为 png/jpg/jpeg/gif/bmp/webp 返回 true
	 */
	public static boolean isImage(Path path) {
		String name = path.toString().toLowerCase(Locale.ROOT);
		return IMAGE_EXTENSIONS.stream().anyMatch(name::endsWith);
	}

	/**
	 * 判断路径是否为二进制文件（按扩展名黑名单，纯字符串判断无 IO，对齐 opencode read 工具的 extensions 集合）。
	 * @param path 文件路径
	 * @return 扩展名命中二进制黑名单返回 true
	 */
	public static boolean isBinary(Path path) {
		String name = path.toString().toLowerCase(Locale.ROOT);
		return BINARY_EXTENSIONS.stream().anyMatch(name::endsWith);
	}

}
