package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import java.util.ArrayList;
import java.util.List;

import com.github.difflib.DiffUtils;
import com.github.difflib.patch.AbstractDelta;
import com.github.difflib.patch.Chunk;
import com.github.difflib.patch.Patch;

/**
 * 文件变更 diff 结构化输出（前端消息末尾「N 个文件已更改」汇总区渲染用）。
 * <p>
 * 由 Write/Edit 工具执行器在成功写入后即时计算，随 {@link EditOutput}/{@link WriteOutput} 的
 * {@code fileChangeDiff} 字段经 SSE 推送到前端。字段名、可空性必须与前端
 * {@code yuemo-frontend/src/renderer/src/types/tool-structured.ts} 的
 * {@code FileChangeDiff}/ {@code DiffHunk}/{@code DiffLine} 严格一致，避免序列化错位。
 * </p>
 *
 * <p>
 * status 用字符串字面量（{@link #ADDED}/{@link #MODIFIED}）而非 Java 枚举：Jackson 无需 @JsonValue
 * 映射，直接向前端输出 {@code "added"/"modified"}，避免枚举名与前端字符串 union 不一致。
 * </p>
 *
 * @param filePath 文件路径（与 Write/Edit 输出一致，LLM 调用的原始入参回显）
 * @param status 变更状态：added(新建) / modified(修改)
 * @param additions 新增行数
 * @param deletions 删除行数
 * @param hunks diff hunks（文件过大时为 null，前端据此显示「详情已截断」提示）
 */
public record FileChangeDiff(String filePath, String status, int additions, int deletions, List<DiffHunk> hunks) {

	/** 变更状态：新建文件 */
	public static final String ADDED = "added";

	/** 变更状态：修改已有文件 */
	public static final String MODIFIED = "modified";

	/**
	 * 超大输入安全阀，超过则视为超大 diff 截断。
	 * <p>
	 * ponytail: 用整体重写近似（deletions=旧行数、additions=新行数、hunks=null），极端超大文件走 java-diff-utils
	 * Myers 算法仍会占用较多内存；前端对 {@code hunks=null} 已显示「文件过大，diff 详情已截断」。
	 * {@code MAX_DIFF_CELLS} 取 4_000_000（旧行 × 新行），足以覆盖绝大多数源文件。
	 * </p>
	 */
	private static final long MAX_DIFF_CELLS = 4_000_000L;

	/**
	 * 计算两份文本的行级 diff，组装为多个 hunk 的 {@link FileChangeDiff}。
	 * <p>
	 * 委托 java-diff-utils（Myers/din 算法，O(ND) 时间、O(n+m) 空间）对齐旧文本/新文本的行序列，遍历其
	 * {@link AbstractDelta} 生成每个变更块对应的 {@link DiffHunk}（该块内 del+add 行为 { type
	 * }{@code del/add} 的 {@link DiffLine}），并统计新增/删除行数。站位与行号对齐前端 DiffView 的
	 * {@code extractHunksToLines}（行号从每个 hunk 的 {@code oldStart}/{@code newStart} 递增推导）。
	 * </p>
	 * <p>
	 * status 由调用方（Write/Edit 执行器）传入：Write 需区分 added/modified，Edit 恒为 modified。
	 * </p>
	 * @param filePath 文件路径
	 * @param status 变更状态（{@link #ADDED} 或 {@link #MODIFIED}）
	 * @param oldText 修改前完整内容
	 * @param newText 修改后完整内容
	 * @return 文件变更 diff（无变化时 hunks 为空列表）
	 */
	public static FileChangeDiff compute(String filePath, String status, String oldText, String newText) {
		List<String> oldLines = splitLines(oldText);
		List<String> newLines = splitLines(newText);

		// 超大输入安全阀：Myers 算法对超大文件仍耗内存，超限整体重写近似 + 截断标记（hunks=null）
		if ((long) oldLines.size() * newLines.size() > MAX_DIFF_CELLS) {
			return new FileChangeDiff(filePath, status, newLines.size(), oldLines.size(), null);
		}

		Patch<String> patch = DiffUtils.diff(oldLines, newLines);
		List<DiffHunk> hunks = new ArrayList<>();
		int additions = 0;
		int deletions = 0;
		for (AbstractDelta<String> delta : patch.getDeltas()) {
			// source=旧块，target=新块
			Chunk<String> original = delta.getSource();
			Chunk<String> revised = delta.getTarget();
			// 统计：旧块行数 → 删除，新块行数 → 新增
			additions += revised.getLines().size();
			deletions += original.getLines().size();
			// 组装该 hunk 的 diff 行：先旧块（del）后新块（add）
			List<DiffLine> lines = new ArrayList<>(original.getLines().size() + revised.getLines().size());
			for (String line : original.getLines()) {
				lines.add(new DiffLine(DiffLine.DEL, line));
			}
			for (String line : revised.getLines()) {
				lines.add(new DiffLine(DiffLine.ADD, line));
			}
			// Chunk position 为 0-based（该块在对应源列表的起始索引），统一 diff 起始行号为 1-based
			hunks.add(new DiffHunk(original.getPosition() + 1, original.getLines().size(), revised.getPosition() + 1,
					revised.getLines().size(), List.copyOf(lines)));
		}
		return new FileChangeDiff(filePath, status, additions, deletions, List.copyOf(hunks));
	}

	/**
	 * 按换行符切分为行列表。
	 * <p>
	 * 文件末尾的单个换行不产生多余空行（去掉 split(-1) 产生的尾部空串），中间空行保留。 空文本视为零行。
	 * </p>
	 */
	private static List<String> splitLines(String text) {
		if (text == null || text.isEmpty()) {
			return List.of();
		}
		String[] parts = text.split("\\n", -1);
		List<String> lines = new ArrayList<>(java.util.Arrays.asList(parts));
		// 去除 split(-1) 在「内容以换行结尾」时多产生的尾部空行
		if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
			lines.remove(lines.size() - 1);
		}
		return List.copyOf(lines);
	}

	/**
	 * diff 单行（对齐前端 DiffLine）。type 值 add/del/context 由常量引用，避免散落魔法字面量。
	 */
	public record DiffLine(String type, String text) {

		/** 新增行 */
		public static final String ADD = "add";

		/** 删除行 */
		public static final String DEL = "del";

		/** 上下文（未变）行 */
		public static final String CONTEXT = "context";

	}

	/**
	 * diff hunk（对齐前端 DiffHunk）。oldLines/newLines 为该 hunk 覆盖的旧/新总行数， 前端未使用，仅按
	 * oldStart/newStart 递增推导行号。 由 java-diff-utils 的每个变更块（Delta）生成，多个改动区为多个 hunk。
	 */
	public record DiffHunk(int oldStart, int oldLines, int newStart, int newLines, List<DiffLine> lines) {
	}
}