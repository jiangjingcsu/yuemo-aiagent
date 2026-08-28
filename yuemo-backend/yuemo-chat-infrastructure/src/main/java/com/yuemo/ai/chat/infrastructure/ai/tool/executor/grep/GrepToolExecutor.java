package com.yuemo.ai.chat.infrastructure.ai.tool.executor.grep;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.grep.GrepDecision;
import com.yuemo.ai.chat.domain.model.capability.tool.grep.GrepInput;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.GrepOutput;
import com.yuemo.ai.chat.infrastructure.util.ToolScanConstants;

import lombok.extern.slf4j.Slf4j;

/**
 * Grep 内容搜索工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link GrepDecision}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.grep.GrepToolPolicy}
 * 决策产生），按正则表达式递归搜索文件内容，支持上下文行（-A/-B/-C）、大小写不敏感（-i）、 行号控制（-n）、
 * 仅匹配（-o）、文件类型过滤（type）、分页（head_limit/offset）、多行模式（multiline）。
 * </p>
 *
 * <p>
 * <b>输出模式（策略模式）</b>：三种模式由 {@link GrepOutputStrategy} 的四个实现承担，{@link #selectStrategy}
 * 按 mode+multiline 选择，{@link #searchInFile} 仅做 symlink/二进制检测后委托策略。
 * </p>
 *
 * <p>
 * <b>路径基准</b>（对齐 Glob 工具）：遍历与目录跳过判断基于 searchRoot（搜索语义）， 输出路径基于相对
 * cwd（同盘符且在 cwd 子树内）或绝对路径（越出 cwd/跨盘符）。 避免「相对 searchRoot」基准漂移导致 LLM
 * 照抄出不可解析的纯文件名。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（目录存在性检查、Pattern 编译、目录树遍历、文件内容搜索）， 不含任何领域决策逻辑
 * （参数校验、路径安全、type/mode 合法性已在 domain 层完成）。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Adp as DomainToolCallbackAdapter
 *     participant Exec as GrepToolExecutor
 *     participant S as GrepOutputStrategy
 *     participant FS as FileSystem
 *     Adp->>Exec: execute(SearchContent, ctx)
 *     Exec->>Exec: 检查 searchRoot 是目录
 *     Exec->>Exec: 编译 Pattern + 解析参数
 *     Exec->>FS: walkFileTree 遍历目录树（SKIP_DIRS + symlink 目录跳过）
 *     loop 每个文件
 *         Exec->>FS: symlink 逃逸校验 + 二进制检测
 *         Exec->>S: searchFile(reader, opts, sink)
 *         S->>S: 流式正则匹配 + 上下文窗口 + 配额检查
 *         S-->>Exec: 返回（sink.globalTerminated 判定终止）
 *     end
 *     Exec->>Exec: applyPagination + 返回 ToolExecutionResult(text, GrepOutput)
 *     Exec-->>Adp: 返回结果
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class GrepToolExecutor implements ToolExecutor<GrepDecision> {

	/** 文件类型 → glob 扩展名映射（对齐 rg --type 常见类型），供构建 PathMatcher 用 */
	private static final Map<String, List<String>> TYPE_EXTENSIONS = Map.ofEntries(
			Map.entry("js", List.of("*.js", "*.mjs", "*.cjs")), Map.entry("ts", List.of("*.ts")),
			Map.entry("tsx", List.of("*.tsx")), Map.entry("jsx", List.of("*.jsx")), Map.entry("py", List.of("*.py")),
			Map.entry("rust", List.of("*.rs")), Map.entry("go", List.of("*.go")), Map.entry("java", List.of("*.java")),
			Map.entry("c", List.of("*.c")), Map.entry("cpp", List.of("*.cpp", "*.cxx", "*.cc")),
			Map.entry("h", List.of("*.h", "*.hpp")), Map.entry("cs", List.of("*.cs")), Map.entry("rb", List.of("*.rb")),
			Map.entry("php", List.of("*.php")), Map.entry("swift", List.of("*.swift")),
			Map.entry("kt", List.of("*.kt", "*.kts")), Map.entry("scala", List.of("*.scala")),
			Map.entry("sh", List.of("*.sh", "*.bash")), Map.entry("sql", List.of("*.sql")),
			Map.entry("html", List.of("*.html", "*.htm")), Map.entry("css", List.of("*.css")),
			Map.entry("xml", List.of("*.xml")), Map.entry("json", List.of("*.json")),
			Map.entry("yaml", List.of("*.yaml", "*.yml")), Map.entry("md", List.of("*.md", "*.markdown")),
			Map.entry("txt", List.of("*.txt")));

	/** 二进制检测读取的文件头部字节数（对齐 rg 默认值） */
	private static final int BINARY_DETECT_BYTES = 8192;

	/**
	 * 多行模式滑动窗口行数。
	 * <p>
	 * ponytail: 天花板——超过该跨度的 pattern 不匹配；窗口内每读一行重建字符串做正则匹配，对超大文件有 O(N×W) 开销。 升级方向：分块流式匹配 +
	 * 全文正则索引（需 OOM 防护）。
	 * </p>
	 */
	private static final int MULTILINE_WINDOW_LINES = 100;

	/**
	 * content 模式每文件结果配额。
	 * <p>
	 * 防止单文件独占全局 head_limit 配额导致后续文件不被搜索。超限后提前终止该文件，继续搜索下一文件。
	 * </p>
	 */
	private static final int PER_FILE_RESULT_QUOTA = 50;

	/**
	 * 单行最大长度（字节）。
	 * <p>
	 * ponytail: 天花板——超过该长度的单行文件（如压缩 JS、minified CSS）会被跳过该行；防止 BufferedReader.readLine()
	 * 将超大单行读入内存导致 OOM。
	 * </p>
	 */
	private static final int MAX_LINE_LENGTH = 1024 * 1024;

	/** head_limit 默认值（对齐协议） */
	private static final int DEFAULT_HEAD_LIMIT = 250;

	/** files_with_matches 默认模式 */
	private static final String DEFAULT_MODE = "files_with_matches";

	/** 无状态策略单例（策略无字段，复用避免重复 new） */
	private static final GrepOutputStrategy FILES_WITH_MATCHES_STRATEGY = new FilesWithMatchesStrategy();

	private static final GrepOutputStrategy COUNT_STRATEGY = new CountStrategy();

	private static final GrepOutputStrategy CONTENT_STRATEGY = new ContentStrategy();

	private static final GrepOutputStrategy CONTENT_MULTILINE_STRATEGY = new ContentMultilineStrategy();

	@Override
	public ToolType supportType() {
		return ToolType.GREP;
	}

	/**
	 * 执行内容搜索决策（IO 操作）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link GrepDecision} 的 sealed 子类型（当前仅
	 * {@link GrepDecision.SearchContent}）。 Decision 自携带
	 * {@code searchRoot/rawPattern/input}，执行器无需回溯 {@code ToolCallRequest}，
	 * 也无需重复路径解析与参数校验。
	 * </p>
	 * @param decision 领域决策（携带 searchRoot/rawPattern/input）
	 * @param ctx 执行上下文（携带配置端口、原始 request）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(GrepDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case GrepDecision.SearchContent s -> searchContent(s, ctx);
		};
	}

	/**
	 * 内容搜索：目录检查 → Pattern 编译 → 参数聚合 → 遍历搜索 → 分页输出。
	 * @param d 搜索决策（携带 searchRoot/rawPattern/input）
	 * @param ctx 执行上下文
	 * @return 执行结果（成功路径附带 GrepOutput 结构化数据，错误兜底仅文本）
	 */
	private ToolExecutionResult searchContent(GrepDecision.SearchContent d, ToolExecutionContext ctx) {
		Path cwd = d.cwd();
		Path searchRoot = d.searchRoot();
		GrepInput input = d.input();
		String rawPattern = d.rawPattern();

		// F-1: 校验 searchRoot 是目录（决策层未做 IO 检查，由 executor 处理）
		if (!Files.isDirectory(searchRoot)) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 搜索根目录不存在或不是目录: " + input.path());
		}
		Path searchRootReal = resolveSearchRootReal(searchRoot);

		// F-2: 编译正则（带 flags）
		Pattern regex;
		try {
			regex = Pattern.compile(rawPattern, buildFlags(input));
		}
		catch (PatternSyntaxException e) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 正则表达式语法错误: " + e.getMessage());
		}

		// F-3: 聚合搜索选项 + 分页参数 + 文件过滤器
		String mode = resolveMode(input);
		SearchOptions options = buildOptions(input, regex);
		int headLimit = (input.head_limit() != null) ? input.head_limit() : DEFAULT_HEAD_LIMIT;
		int offset = (input.offset() != null) ? Math.max(0, input.offset()) : 0;
		int maxResults = (headLimit > 0) ? offset + headLimit : Integer.MAX_VALUE;
		int perFileQuota = (maxResults == Integer.MAX_VALUE) ? PER_FILE_RESULT_QUOTA
				: Math.min(PER_FILE_RESULT_QUOTA, maxResults);
		List<PathMatcher> typeMatchers = buildTypeMatchers(input.type());
		PathMatcher globMatcher = buildGlobMatcher(input.glob());

		log.info(
				"[GREP] pattern={} root={} mode={} type={} glob={} -i={} -n={} -o={} -A={} -B={} head={} offset={} multiline={}",
				rawPattern, searchRoot, mode, input.type(), input.glob(), input.caseInsensitive(),
				options.showLineNumbers(), options.onlyMatching(), options.afterCtx(), options.beforeCtx(), headLimit,
				offset, options.multiline());

		// F-4: 遍历搜索
		ResultSink sink = new ResultSink(maxResults, perFileQuota);
		GrepOutputStrategy strategy = selectStrategy(mode, options.multiline());
		String walkError = walkAndSearch(cwd, searchRoot, searchRootReal, typeMatchers, globMatcher, strategy, options,
				sink);
		if (walkError != null) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, walkError);
		}

		// F-5: 分页 + 结构化输出
		return buildResponse(sink, rawPattern, mode, offset, headLimit);
	}

	// ============ 参数解析 ============

	/**
	 * 解析输出模式：output_mode 非空用原值，否则默认 files_with_matches。
	 */
	private static String resolveMode(GrepInput input) {
		return (input.output_mode() != null && !input.output_mode().isBlank()) ? input.output_mode() : DEFAULT_MODE;
	}

	/**
	 * 构建正则 flags：-i 加 CASE_INSENSITIVE，multiline 加 MULTILINE+DOTALL。
	 */
	private int buildFlags(GrepInput input) {
		int flags = 0;
		if (Boolean.TRUE.equals(input.caseInsensitive())) {
			flags |= Pattern.CASE_INSENSITIVE;
		}
		if (Boolean.TRUE.equals(input.multiline())) {
			flags |= Pattern.MULTILINE | Pattern.DOTALL;
		}
		return flags;
	}

	/**
	 * 聚合搜索选项为 {@link SearchOptions} 值对象，消除长参数列表。
	 * <p>
	 * 上下文行数解析：-C/context 设基准，-A/-B 分别覆盖。
	 * </p>
	 */
	private SearchOptions buildOptions(GrepInput input, Pattern regex) {
		int contextLines = 0;
		if (input.context() != null) {
			contextLines = input.context();
		}
		if (input.contextAlias() != null) {
			contextLines = input.contextAlias();
		}
		int beforeCtx = input.beforeContext() != null ? input.beforeContext() : contextLines;
		int afterCtx = input.afterContext() != null ? input.afterContext() : contextLines;
		boolean showLineNumbers = input.showLineNumbers() != null ? input.showLineNumbers() : true;
		boolean onlyMatching = Boolean.TRUE.equals(input.onlyMatching());
		boolean multiline = Boolean.TRUE.equals(input.multiline());
		return new SearchOptions(regex, beforeCtx, afterCtx, showLineNumbers, onlyMatching, multiline);
	}

	// ============ 策略选择 ============

	/**
	 * 按 mode + multiline 选择输出策略。
	 * <p>
	 * mode 已由 {@code GrepToolPolicy} 校验，default 分支理论不可达，保留以闭合 switch 表达式。
	 * </p>
	 */
	private static GrepOutputStrategy selectStrategy(String mode, boolean multiline) {
		return switch (mode) {
			case "files_with_matches" -> FILES_WITH_MATCHES_STRATEGY;
			case "count" -> COUNT_STRATEGY;
			case "content" -> multiline ? CONTENT_MULTILINE_STRATEGY : CONTENT_STRATEGY;
			default -> throw new IllegalStateException("不支持的输出模式: " + mode);
		};
	}

	// ============ 目录遍历编排 ============

	/**
	 * 遍历目录树并对每个合格文件委托策略搜索。
	 * <p>
	 * 用 walkFileTree 而非 Files.walk：Files.walk 内部 FileTreeIterator 遇到无效目录条目（如 pnpm 在
	 * Windows 创建的 fsevents 空条目）会抛 UncheckedIOException(NoSuchFileException)，无法跳过；
	 * walkFileTree 提供 visitFileFailed 回调，可优雅返回 CONTINUE 跳过。 preVisitDirectory 中提前
	 * SKIP_SUBTREE，避免进入 node_modules 等目录。
	 * </p>
	 * @return 错误提示字符串（遍历异常时）；null 表示正常完成
	 */
	private String walkAndSearch(Path cwd, Path searchRoot, Path searchRootReal, List<PathMatcher> typeMatchers,
			PathMatcher globMatcher, GrepOutputStrategy strategy, SearchOptions options, ResultSink sink) {
		try {
			Files.walkFileTree(searchRoot, new SimpleFileVisitor<>() {
				@Override
				public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
					if (!dir.equals(searchRoot) && isInSkippedDir(searchRoot, dir)) {
						return FileVisitResult.SKIP_SUBTREE;
					}
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFileFailed(Path file, IOException exc) {
					// 跳过无效目录条目（如 pnpm fsevents 残留链接），不中断整个遍历
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
					if (sink.globalTerminated()) {
						return FileVisitResult.TERMINATE;
					}
					if (!Files.isRegularFile(file) || isInSkippedDir(searchRoot, file)) {
						return FileVisitResult.CONTINUE;
					}
					if (!matchesType(file.getFileName(), typeMatchers)) {
						return FileVisitResult.CONTINUE;
					}
					if (globMatcher != null && !globMatcher.matches(file.getFileName())) {
						return FileVisitResult.CONTINUE;
					}
					searchInFile(file, cwd, strategy, options, sink, searchRoot, searchRootReal);
					if (sink.globalTerminated()) {
						return FileVisitResult.TERMINATE;
					}
					return FileVisitResult.CONTINUE;
				}
			});
		}
		catch (SecurityException e) {
			log.error("[GREP] 安全错误", e);
			return "错误: 安全错误: " + e.getMessage();
		}
		catch (IOException e) {
			log.error("[GREP] 遍历失败", e);
			return "错误: 遍历失败: " + e.getMessage();
		}
		catch (Exception e) {
			log.error("[GREP] 执行异常", e);
			return "错误: 执行异常: " + e.getMessage();
		}
		return null;
	}

	/**
	 * 在单个文件中搜索匹配：symlink 逃逸校验 → 二进制检测 → 委托策略。
	 * @param file 待搜索文件
	 * @param cwd 会话工作目录（输出路径的相对化基准）
	 * @param strategy 输出策略
	 * @param options 搜索选项（正则/上下文/行号等）
	 * @param sink 结果收集器（封装配额检查）
	 * @param searchRoot 搜索根目录（用于目录跳过判断与 relativize 兜底）
	 * @param searchRootReal searchRoot 的真实路径（用于 symlink 逃逸校验）
	 */
	private void searchInFile(Path file, Path cwd, GrepOutputStrategy strategy, SearchOptions options, ResultSink sink,
			Path searchRoot, Path searchRootReal) {
		String outputPath = toOutputPath(cwd, file);

		// F-1: symlink 文件做 toRealPath 校验，逃逸 searchRoot 子树的 symlink 跳过
		// （Files.walk 默认不跟随目录 symlink，但 symlink 文件会被 Files.isRegularFile 跟随判定为常规文件）
		if (Files.isSymbolicLink(file)) {
			try {
				Path realFile = file.toRealPath();
				if (!realFile.startsWith(searchRootReal)) {
					log.info("[GREP] 跳过逃逸 symlink 文件: {} -> {}", file, realFile);
					return;
				}
			}
			catch (IOException e) {
				log.info("[GREP] 跳过 symlink 文件（无法解析真实路径）: {}", file);
				return;
			}
		}

		// F-2: 二进制检测（前 BINARY_DETECT_BYTES 字节扫描 null 字节）
		if (isBinaryFile(file)) {
			log.info("[GREP] 跳过二进制文件: {}", file);
			return;
		}

		sink.enterFile(outputPath);
		try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			strategy.searchFile(reader, outputPath, options, sink);
		}
		catch (SecurityException e) {
			log.info("[GREP] 安全错误跳过文件: {}", file);
		}
		catch (IOException e) {
			// F-3: UTF-8 解码失败（MalformedInputException）视为二进制文件跳过
			log.info("[GREP] 跳过文件（读取失败，疑似二进制或编码异常）: {}", file);
		}
		catch (Exception e) {
			log.info("[GREP] 文件搜索异常跳过: {}", file, e);
		}
	}

	// ============ 结果后处理 ============

	/**
	 * 分页 + 提取匹配文件列表 + 结构化输出 + 拼接返回字符串。
	 */
	private ToolExecutionResult buildResponse(ResultSink sink, String rawPattern, String mode, int offset,
			int headLimit) {
		List<String> allResults = sink.results();
		List<String> paged = applyPagination(allResults, offset, headLimit);
		if (paged.isEmpty()) {
			return ToolExecutionResult.successText("未找到匹配内容: pattern=" + rawPattern);
		}
		// 从完整结果中提取匹配的文件列表（去重），避免分页截断导致文件列表不全；
		// Windows 盘符路径（D:/...）首个冒号是盘符分隔符需跳过，其余形态首个冒号即路径与行号/数量的分隔
		List<String> matchedFiles = allResults.stream().map(line -> {
			int colonIdx = (line.length() > 1 && line.charAt(1) == ':') ? line.indexOf(':', 2) : line.indexOf(':');
			return colonIdx > 0 ? line.substring(0, colonIdx) : line;
		}).distinct().toList();

		log.info("[GREP] 返回 {} 条结果（总匹配 {}，mode={}）", paged.size(), allResults.size(), mode);
		return ToolExecutionResult.success(new GrepOutput(rawPattern, matchedFiles),
				List.of(new ToolTextContent(String.join("\n", paged))));
	}

	// ============ 文件检测辅助 ============

	/**
	 * 把匹配文件转换为输出路径（对齐 GlobToolExecutor 的双基准策略）。
	 * <p>
	 * 同根（同盘符）且位于 cwd 子树内 → 相对 cwd 的路径；越出 cwd（相对路径以 {@code ..} 开头）或跨盘符 → 绝对路径。保证 LLM
	 * 照抄输出后可被 read/edit 工具及前端链接（按 cwd 解析相对路径）直接解析， 消除「相对 searchRoot」基准漂移导致的纯文件名不可定位问题。
	 * </p>
	 * @param cwd 会话工作目录（相对化基准）
	 * @param file 匹配文件
	 * @return 输出路径（正斜杠分隔）
	 */
	private static String toOutputPath(Path cwd, Path file) {
		Path cwdRoot = cwd.getRoot();
		Path fileRoot = file.getRoot();
		// ponytail: 跨盘符时 relativize 会抛 IllegalArgumentException（"'other' has different
		// root"），
		// 先比较 root 再相对化；Windows 盘符可能大小写不同，用 equalsIgnoreCase
		if (cwdRoot != null && fileRoot != null && cwdRoot.toString().equalsIgnoreCase(fileRoot.toString())) {
			String relative = cwd.relativize(file).toString().replace('\\', '/');
			if (!relative.startsWith("../") && !relative.equals("..")) {
				return relative;
			}
		}
		return file.toString().replace('\\', '/');
	}

	/**
	 * 解析 searchRoot 的真实路径（用于 F-1 symlink 逃逸校验）。
	 * <p>
	 * 解析失败时回退到原路径（不做 symlink 校验），保证功能性优先。
	 * </p>
	 * @param searchRoot 搜索根目录
	 * @return searchRoot 的真实路径；解析失败时返回原路径
	 */
	private Path resolveSearchRootReal(Path searchRoot) {
		try {
			return searchRoot.toRealPath();
		}
		catch (IOException e) {
			log.warn("[GREP] 解析 searchRoot 真实路径失败，跳过 symlink 校验: {}", searchRoot, e);
			return searchRoot;
		}
	}

	/**
	 * 读取文件头部字节扫描 null 字节，判断是否为二进制文件（对齐 rg 二进制检测策略）。
	 * @param file 待检测文件
	 * @return true 表示含 null 字节（二进制）；false 表示未检测到 null 字节
	 */
	private boolean isBinaryFile(Path file) {
		byte[] buffer = new byte[BINARY_DETECT_BYTES];
		int read;
		try (var input = Files.newInputStream(file)) {
			read = input.read(buffer);
		}
		catch (IOException e) {
			// 读取失败保守视为非二进制，让后续 BufferedReader 抛 IOException 时再跳过
			return false;
		}
		if (read <= 0) {
			return false;
		}
		for (int i = 0; i < read; i++) {
			if (buffer[i] == 0) {
				return true;
			}
		}
		return false;
	}

	// ============ 文件过滤器辅助 ============

	/**
	 * 构建文件类型对应的 PathMatcher 列表
	 */
	private List<PathMatcher> buildTypeMatchers(String type) {
		if (type == null || type.isBlank()) {
			return List.of();
		}
		List<String> extensions = TYPE_EXTENSIONS.get(type.toLowerCase());
		if (extensions == null) {
			// F-1: GrepToolPolicy 已校验 type 合法性，理论不会走到这里；防御性返回空列表
			return List.of();
		}
		return extensions.stream().map(ext -> FileSystems.getDefault().getPathMatcher("glob:" + ext)).toList();
	}

	/**
	 * 构建 glob 过滤器
	 */
	private PathMatcher buildGlobMatcher(String glob) {
		if (glob == null || glob.isBlank()) {
			return null;
		}
		try {
			return FileSystems.getDefault().getPathMatcher("glob:" + glob);
		}
		catch (IllegalArgumentException e) {
			log.debug("[GREP] glob 模式语法错误，忽略: {}", glob);
			return null;
		}
	}

	/**
	 * 检查文件名是否匹配类型过滤器
	 */
	private boolean matchesType(Path fileName, List<PathMatcher> typeMatchers) {
		if (typeMatchers.isEmpty()) {
			return true;
		}
		return typeMatchers.stream().anyMatch(m -> m.matches(fileName));
	}

	/**
	 * 应用 offset + head_limit 分页
	 * @param results 全部结果
	 * @param offset 跳过前 N 条
	 * @param headLimit 取 N 条（0=不限）
	 * @return 分页后的结果
	 */
	private List<String> applyPagination(List<String> results, int offset, int headLimit) {
		if (offset >= results.size()) {
			return List.of();
		}
		int to = (headLimit > 0) ? Math.min(results.size(), offset + headLimit) : results.size();
		return results.subList(offset, to);
	}

	/**
	 * 检查文件路径是否位于跳过的目录中（精确匹配 SKIP_DIRS）。
	 * @param searchRoot 搜索根目录
	 * @param path 待检查文件路径
	 * @return true 表示路径中含 SKIP_DIRS 中的目录段
	 */
	private boolean isInSkippedDir(Path searchRoot, Path path) {
		Path relative = searchRoot.relativize(path);
		for (Path segment : relative) {
			if (ToolScanConstants.SKIP_DIRS.contains(segment.toString())) {
				return true;
			}
		}
		return false;
	}

	// ============ 策略模式：输出策略接口与实现 ============

	/**
	 * Grep 输出策略接口（策略模式）。
	 * <p>
	 * 三种输出模式（files_with_matches/count/content）与 content 的多行变体各自封装为独立策略实现， 共享"流式读取 +
	 * 正则匹配"流程，仅"如何收集结果"不同。策略无状态，由 {@link #selectStrategy} 选用单例。
	 * </p>
	 */
	@FunctionalInterface
	interface GrepOutputStrategy {

		/**
		 * 流式搜索单文件。
		 * @param reader 文件 BufferedReader（流式逐行读取，避免 readAllLines OOM）
		 * @param outputPath 文件相对路径（用于输出前缀）
		 * @param options 搜索选项
		 * @param sink 结果收集器（add 返回 false 时应立即 return 终止当前文件）
		 * @throws IOException 读取失败
		 */
		void searchFile(BufferedReader reader, String outputPath, SearchOptions options, ResultSink sink)
				throws IOException;

	}

	/**
	 * files_with_matches 策略：首匹配即记录文件路径并返回。
	 */
	static final class FilesWithMatchesStrategy implements GrepOutputStrategy {

		@Override
		public void searchFile(BufferedReader reader, String outputPath, SearchOptions options, ResultSink sink)
				throws IOException {
			String line;
			while ((line = reader.readLine()) != null) {
				// F-1: 单行长度上限保护，防止 minified 文件超长行浪费正则匹配 CPU
				if (line.length() > MAX_LINE_LENGTH) {
					log.info("[GREP] 跳过超长单行（{} 字符 > 上限 {}）: {}", line.length(), MAX_LINE_LENGTH, outputPath);
					continue;
				}
				if (options.regex().matcher(line).find()) {
					sink.add(outputPath);
					return;
				}
			}
		}

	}

	/**
	 * count 策略：统计匹配行数，结束时记录 {@code 文件:数量}。
	 */
	static final class CountStrategy implements GrepOutputStrategy {

		@Override
		public void searchFile(BufferedReader reader, String outputPath, SearchOptions options, ResultSink sink)
				throws IOException {
			int count = 0;
			String line;
			while ((line = reader.readLine()) != null) {
				// F-1: 单行长度上限保护，防止 minified 文件超长行浪费正则匹配 CPU
				if (line.length() > MAX_LINE_LENGTH) {
					log.info("[GREP] 跳过超长单行（{} 字符 > 上限 {}）: {}", line.length(), MAX_LINE_LENGTH, outputPath);
					continue;
				}
				if (options.regex().matcher(line).find()) {
					count++;
				}
			}
			if (count > 0) {
				sink.add(outputPath + ":" + count);
			}
		}

	}

	/**
	 * content 策略（单行模式）：支持上下文行（-A/-B/-C）、-n 行号、-o 仅匹配。
	 * <p>
	 * ponytail: 滑动窗口流式实现，避免 readAllLines 加载整个文件导致 OOM。
	 * </p>
	 */
	static final class ContentStrategy implements GrepOutputStrategy {

		@Override
		public void searchFile(BufferedReader reader, String outputPath, SearchOptions options, ResultSink sink)
				throws IOException {
			Deque<String> beforeWindow = new ArrayDeque<>();
			int lastEmittedIdx = -1;
			int afterRemaining = 0;
			int lineIdx = 0;
			String line;

			while ((line = reader.readLine()) != null) {
				// F-1: 单行长度上限保护，防止超大单行（如 minified JS）OOM
				if (line.length() > MAX_LINE_LENGTH) {
					log.info("[GREP] 跳过超长单行（{} 字符 > 上限 {}）: {}:{}", line.length(), MAX_LINE_LENGTH, outputPath,
							lineIdx + 1);
					// 清空 beforeWindow，避免跨超长行匹配上下文
					beforeWindow.clear();
					lineIdx++;
					continue;
				}

				boolean isMatch = options.regex().matcher(line).find();

				if (isMatch) {
					// 输出 before context（窗口中尚未输出的行）；for 循环内不检查配额，循环后统一检查
					int ctxIdx = lineIdx - beforeWindow.size();
					for (String ctxLine : beforeWindow) {
						if (ctxIdx > lastEmittedIdx) {
							sink.add(options.formatLine(outputPath, ctxIdx, ctxLine));
							lastEmittedIdx = ctxIdx;
						}
						ctxIdx++;
					}
					if (!sink.checkQuota()) {
						return;
					}
					// 输出匹配行（-o 模式仅输出匹配部分）
					if (options.onlyMatching()) {
						Matcher m = options.regex().matcher(line);
						// F-2: while(m.find()) 循环内每次 add 后检查配额，防止单行多匹配超出配额
						while (m.find()) {
							String matched = m.group();
							if (!matched.isEmpty()) {
								if (!sink.add(options.formatLine(outputPath, lineIdx, matched))) {
									return;
								}
							}
						}
					}
					else {
						if (!sink.add(options.formatLine(outputPath, lineIdx, line))) {
							return;
						}
					}
					lastEmittedIdx = lineIdx;
					afterRemaining = options.afterCtx();
				}
				else if (afterRemaining > 0) {
					// after context 行（尚未输出时才输出）
					if (lineIdx > lastEmittedIdx) {
						if (!sink.add(options.formatLine(outputPath, lineIdx, line))) {
							return;
						}
						lastEmittedIdx = lineIdx;
					}
					afterRemaining--;
				}

				// 更新 before window（保留最近 beforeCtx 行）
				beforeWindow.addLast(line);
				if (beforeWindow.size() > options.beforeCtx()) {
					beforeWindow.removeFirst();
				}
				lineIdx++;
			}
		}

	}

	/**
	 * content 多行策略：滑动窗口匹配，支持跨行 pattern（multiline=true 时使用）。
	 * <p>
	 * <b>实现策略</b>：维护 {@link #MULTILINE_WINDOW_LINES} 行的滑动窗口，每读一行追加到窗口并重建字符串做正则匹配。
	 * 命中时输出窗口内尚未输出的所有行（含匹配行及跨行匹配涉及的中间行）。
	 * </p>
	 * <p>
	 * ponytail: 天花板——窗口大小固定为 {@value #MULTILINE_WINDOW_LINES} 行，超过该跨度的 pattern 不匹配；
	 * 窗口内每读一行重建字符串做正则匹配，对超大文件有 O(N×W) 开销。升级方向：分块流式匹配 + 全文正则索引（需 OOM 防护）。
	 * </p>
	 * <p>
	 * <b>不支持 -o 仅匹配</b>：多行模式下 -o 语义不明确（跨行匹配的"匹配部分"如何切分），忽略 -o 标志输出完整行。
	 * </p>
	 */
	static final class ContentMultilineStrategy implements GrepOutputStrategy {

		@Override
		public void searchFile(BufferedReader reader, String outputPath, SearchOptions options, ResultSink sink)
				throws IOException {
			// ponytail: 多行模式上下文行（-A/-B/-C）由窗口本身覆盖，故 beforeCtx/afterCtx/onlyMatching 被忽略
			// 使用 ArrayDeque 作为滑动窗口，addLast/pollFirst 均为 O(1)，避免 ArrayList remove(0) 的
			// O(n) 头部删除
			Deque<String> window = new ArrayDeque<>();
			int lineIdx = 0;
			int lastEmittedLineIdx = -1;
			String line;

			while ((line = reader.readLine()) != null) {
				// F-1: 单行长度上限保护
				if (line.length() > MAX_LINE_LENGTH) {
					log.info("[GREP] 跳过超长单行（{} 字符 > 上限 {}）: {}:{}", line.length(), MAX_LINE_LENGTH, outputPath,
							lineIdx + 1);
					lineIdx++;
					continue;
				}

				window.addLast(line);
				if (window.size() > MULTILINE_WINDOW_LINES) {
					window.pollFirst();
				}

				// 对当前窗口做匹配（窗口大小 < MULTILINE_WINDOW_LINES 时也匹配，覆盖小文件场景）
				String windowStr = String.join("\n", window);
				Matcher m = options.regex().matcher(windowStr);
				if (m.find()) {
					// 输出窗口内 lastEmittedLineIdx 之后的行；for 循环内不检查配额，循环后统一检查
					int currentLineIdx = lineIdx - window.size() + 1;
					for (String windowLine : window) {
						if (currentLineIdx > lastEmittedLineIdx) {
							sink.add(options.formatLine(outputPath, currentLineIdx, windowLine));
							lastEmittedLineIdx = currentLineIdx;
						}
						currentLineIdx++;
					}
					if (!sink.checkQuota()) {
						return;
					}
				}

				lineIdx++;
			}
		}

	}

	// ============ 值对象与结果收集器 ============

	/**
	 * 搜索选项值对象，聚合正则与展示参数，消除策略方法的长参数列表。
	 *
	 * @param regex 编译后的正则（含 flags）
	 * @param beforeCtx 匹配前上下文行数（仅 content 单行模式）
	 * @param afterCtx 匹配后上下文行数（仅 content 单行模式）
	 * @param showLineNumbers 是否显示行号
	 * @param onlyMatching 是否仅输出匹配部分（仅 content 单行模式）
	 * @param multiline 是否多行模式
	 */
	record SearchOptions(Pattern regex, int beforeCtx, int afterCtx, boolean showLineNumbers, boolean onlyMatching,
			boolean multiline) {

		/**
		 * 按行号开关格式化输出行。
		 * @param relPath 文件相对路径
		 * @param idx 0 基行号
		 * @param content 行内容
		 * @return {@code relPath:(idx+1):content} 或仅 content
		 */
		String formatLine(String relPath, int idx, String content) {
			return showLineNumbers ? relPath + ":" + (idx + 1) + ":" + content : content;
		}
	}

	/**
	 * 结果收集器，封装全局配额与 per-file 配额检查，消除散落在策略实现中的重复样板代码。
	 */
	static final class ResultSink {

		private final List<String> results = new ArrayList<>();

		private final int maxResults;

		private final int perFileQuota;

		private String currentFile;

		private int fileStart;

		private boolean perFileExhausted;

		private boolean globalTerminated;

		ResultSink(int maxResults, int perFileQuota) {
			this.maxResults = maxResults;
			this.perFileQuota = perFileQuota;
		}

		/**
		 * 进入新文件时调用，记录当前 results 大小作为 per-file 配额基准，并重置 perFileExhausted 标志。
		 * @param outputPath 当前文件相对路径（用于配额日志）
		 */
		void enterFile(String outputPath) {
			this.currentFile = outputPath;
			this.fileStart = results.size();
			this.perFileExhausted = false;
		}

		/**
		 * 添加结果并检查配额。
		 * @param line 结果行
		 * @return true 表示可继续当前文件；false 表示已达配额应终止当前文件（per-file 满或全局满）
		 */
		boolean add(String line) {
			results.add(line);
			return checkQuota();
		}

		/**
		 * 检查当前配额状态（不添加结果），用于 for 循环内批量 add 后的统一检查。
		 * @return true 表示可继续当前文件；false 表示已满应终止
		 */
		boolean checkQuota() {
			if (perFileExhausted) {
				return false;
			}
			if (results.size() - fileStart >= perFileQuota) {
				perFileExhausted = true;
				log.info("[GREP] 文件 {} 达到 per-file 配额 {}，提前终止", currentFile, perFileQuota);
				return false;
			}
			if (results.size() >= maxResults) {
				globalTerminated = true;
				return false;
			}
			return true;
		}

		/** 全局 maxResults 是否已满，遍历编排层据此 TERMINATE 整个遍历 */
		boolean globalTerminated() {
			return globalTerminated;
		}

		/** 已收集的全部结果（含未分页） */
		List<String> results() {
			return results;
		}

	}

}
