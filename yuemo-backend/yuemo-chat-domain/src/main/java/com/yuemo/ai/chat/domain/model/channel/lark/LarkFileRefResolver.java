package com.yuemo.ai.chat.domain.model.channel.lark;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 飞书卡片「路径旁查看文件」路径识别策略（领域规则，无状态纯函数）。
 * <p>
 * 从 LLM 回复正文（markdown）中提取候选的本地文件/图片路径，供飞书通道在 turn 结束时生成「📎 文件名 查看」
 * 入口。识别口径：以已知文件扩展名结尾（.png/.jpg/.txt 等）的路径——绝对路径（Windows 盘符 / POSIX / file:///） 直接取，相对路径结合
 * workspace cwd 解析为绝对路径。
 * </p>
 * <p>
 * <b>职责边界</b>：本策略只做「从文本提取候选绝对路径」的纯字符串规则，不做文件系统 IO（是否存在由调用方用 {@code Files.exists} 校验，保持
 * domain 纯净，对齐 {@link LarkDirectoryResolver} 的既有约定）。
 * </p>
 * <p>
 * <b>口径</b>：扩展名白名单 + 路径形态（含分隔符/带扩展名）。边界宽松（宁可多候选、由存在性兜底过滤）， 避免误伤正文；相对路径解析基准由调用方注入 cwd。
 * </p>
 */
public final class LarkFileRefResolver {

	/** 已知文件扩展名白名单（大小写不敏感；覆盖常见文本/代码/图片/文档）。 */
	private static final Set<String> EXTENSIONS = Set.of("txt", "md", "markdown", "json", "yaml", "yml", "xml", "csv",
			"java", "kt", "py", "js", "ts", "tsx", "jsx", "vue", "css", "scss", "html", "go", "rs", "c", "h", "cpp",
			"sh", "bash", "bat", "sql", "toml", "properties", "ini", "log", "png", "jpg", "jpeg", "gif", "webp", "bmp",
			"ico", "svg", "pdf", "docx", "xlsx", "pptx", "zip", "tar", "gz");

	/**
	 * Windows 盘符绝对路径（D:\... 或 D:/...）。排除集：半角反引号（LLM 常用 `` `path`` 包路径，当作路径边界）+
	 * 全角中文标点；不排除半角 ~（Windows 8.3 短名如 ADMINI~1）。
	 */
	private static final Pattern WINDOWS_ABS = Pattern
		.compile("(?<![\\w./-])[a-zA-Z]:[\\\\/][^\\s`，。；：、（）《》【】“”‘’…·—～\\n\\r]+");

	/** POSIX 绝对路径（/...），要求带文件扩展名。前置排除冒号，避免把 Windows 盘符路径 C:/... 的子段误判为 POSIX。 */
	private static final Pattern POSIX_ABS = Pattern.compile("(?<![\\w./-:])/[^\\s`，。；：、（）《》【】“”‘’…·—～\\n\\r]+");

	/** file:/// 前缀绝对路径。 */
	private static final Pattern FILE_PREFIX = Pattern.compile("file:///[^\\s`，。；：、（）《》【】“”‘’…·—～\\n\\r]+");

	/** 相对路径（含分隔符且带扩展名，如 src/utils/foo.ts、..\\x.png、./a.txt）。 */
	private static final Pattern RELATIVE = Pattern.compile("(?<![\\w./-])(?:[\\w.\\-]+[\\\\/])+[\\w.\\-]+\\.\\w+");

	/** 路径尾部的行号标记（如 :12），识别时剥离。 */
	private static final Pattern TRAILING_LINE = Pattern.compile(":(\\d+)$");

	/** 无状态工具类，可实例化后复用（对齐 LarkChannelService 的字段持有用法）。 */
	public LarkFileRefResolver() {
	}

	/**
	 * 从 markdown 正文提取候选本地文件/图片绝对路径（去重、保序）。
	 * <p>
	 * 相对路径结合 {@code cwd} 解析为绝对路径；{@code cwd} 为 null/空时相对路径被跳过（无法解析基准）。 不校验存在性——调用方对返回值逐个
	 * {@code Files.exists} 过滤。
	 * </p>
	 * @param text LLM 回复正文（markdown）
	 * @param cwd workspace 项目目录（相对路径解析基准，可为 null）
	 * @return 候选绝对路径列表（去重、按首次出现顺序）
	 */
	public java.util.List<String> extractCandidates(String text, String cwd) {
		Set<String> seen = new LinkedHashSet<>();
		if (text == null || text.isBlank()) {
			return java.util.List.copyOf(seen);
		}
		// ① file:/// 片段：单独剥离前缀并收集，随后从待扫描文本中屏蔽（避免内部盘符/POSIX 被其它正则二次捕获）
		// file:///D:/a.txt 剥成 D:/a.txt；file:////tmp/x.png 剥成 /tmp/x.png
		String rest = FILE_PREFIX.matcher(text).replaceAll(m -> {
			String raw = m.group();
			// file:/// 固定前缀 8 字符：file:///D:/a.txt -> D:/a.txt，file:////tmp/x.png ->
			// /tmp/x.png
			String p = raw.substring("file:///".length()).replace('\\', '/');
			if (hasKnownExtension(p)) {
				seen.add(p);
			}
			return " ";
		});
		// ② 在剩余文本上识别 Windows 盘符 / POSIX 绝对 / 相对路径
		Matcher mw = WINDOWS_ABS.matcher(rest);
		while (mw.find()) {
			String p = stripLine(normalize(mw.group()));
			if (hasKnownExtension(p)) {
				seen.add(p);
			}
		}
		Matcher mp = POSIX_ABS.matcher(rest);
		while (mp.find()) {
			String p = stripLine(normalize(mp.group()));
			if (hasKnownExtension(p)) {
				seen.add(p);
			}
		}
		if (cwd != null && !cwd.isBlank()) {
			String base = cwd.replaceAll("[\\\\/]+$", "");
			Matcher mr = RELATIVE.matcher(rest);
			while (mr.find()) {
				String p = stripLine(normalize(mr.group()));
				if (hasKnownExtension(p) && isRelative(p)) {
					seen.add(base + "/" + p);
				}
			}
		}
		return java.util.List.copyOf(seen);
	}

	/** 路径是否以白名单内扩展名结尾（大小写不敏感）。 */
	private static boolean hasKnownExtension(String p) {
		int dot = p.lastIndexOf('.');
		if (dot < 0 || dot == p.length() - 1) {
			return false;
		}
		String ext = p.substring(dot + 1).toLowerCase();
		return EXTENSIONS.contains(ext);
	}

	/** 剥离路径尾部的 :行号 标记。 */
	private static String stripLine(String p) {
		Matcher m = TRAILING_LINE.matcher(p);
		return m.find() ? p.substring(0, m.start()) : p;
	}

	/** 归一化：去首尾空白、统一反斜杠为 /。 */
	private static String normalize(String p) {
		String t = p.trim();
		return t.replace('\\', '/');
	}

	/** 相对路径判定：非盘符、非 file://、非 / 开头。 */
	private static boolean isRelative(String p) {
		return !(p.matches("^[a-zA-Z]:/.*") || p.startsWith("/") || p.startsWith("file:"));
	}

}
