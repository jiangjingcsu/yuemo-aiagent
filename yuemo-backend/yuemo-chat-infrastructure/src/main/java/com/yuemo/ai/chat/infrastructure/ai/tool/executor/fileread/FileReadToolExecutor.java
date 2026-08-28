package com.yuemo.ai.chat.infrastructure.ai.tool.executor.fileread;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.fileread.FileReadDecision;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.FileReadStateRegistry;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ReadOutput;
import com.yuemo.ai.chat.infrastructure.util.FileSizeFormatter;

import lombok.extern.slf4j.Slf4j;

/**
 * 文件读取工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link FileReadDecision}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.fileread.FileReadToolPolicy}
 * 决策产生），通过 {@code switch} 穷尽匹配三种决策类型，分别执行文本读取、PDF 解析、图片元信息返回。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（文件读取、PDFBox 解析、文件大小获取），不含任何领域决策逻辑
 * （参数校验、路径安全、类型分流已在 domain 层完成）。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(FileReadDecision, ctx)"] --> B{"Decision 类型?"}
 *     B -- ReadText --> C["readText: 检查存在性 → BufferedReader 读取 → 二进制检测 → 格式化"]
 *     B -- ReadPdf --> D["readPdf: 大小预检 → PDFBox 提取文本 → 页码范围解析"]
 *     B -- ReadImage --> E["imageInfo: Files.size → 返回元信息"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class FileReadToolExecutor implements ToolExecutor<FileReadDecision> {

	/** 二进制检测抽样行数（前 N 行 + 实际读取范围内的行） */
	private static final int BINARY_DETECT_HEAD_LINES = 100;

	@Override
	public ToolType supportType() {
		return ToolType.FILE_READ;
	}

	/**
	 * 执行文件读取决策（IO 操作）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link FileReadDecision} 的三个 sealed 子类型，编译期保证覆盖所有情况。
	 * Decision 自携带 {@code rawFilePath}，执行器无需回溯 {@code ToolCallRequest}。
	 * </p>
	 * @param decision 领域决策（携带 path/rawFilePath 等执行参数）
	 * @param ctx 执行上下文（携带配置端口、原始 request）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(FileReadDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case FileReadDecision.ReadText t -> readText(t, ctx);
			case FileReadDecision.ReadPdf p -> readPdf(p, ctx);
			case FileReadDecision.ReadImage i -> imageInfo(i, ctx);
		};
	}

	/**
	 * 读取文本文件（流式按 offset/limit 读取，含二进制检测）。
	 * @param d 读取文本决策（携带 path/rawFilePath/offset/limit）
	 * @param ctx 执行上下文
	 * @return 带行号的文件内容（成功路径附带 ReadOutput 结构化数据，错误兜底仅文本）
	 */
	private ToolExecutionResult readText(FileReadDecision.ReadText d, ToolExecutionContext ctx) {
		Path path = d.path();
		String filePath = d.rawFilePath();

		log.info("[READ] path={} offset={} limit={}", path, d.offset(), d.limit());

		if (!Files.exists(path)) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "文件不存在: " + filePath);
		}
		if (!Files.isRegularFile(path)) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 不是常规文件: " + filePath);
		}

		int start = d.offset() != null ? d.offset() : 1; // 1-based 起始行（对齐 Claude
															// Code/opencode）
		int startLine = start - 1; // 0-based 内部行计数
		int maxLines = ctx.toolConfigPort().read().maxLines();
		int lineCount = d.limit() != null ? d.limit() : maxLines;
		// 动态预算：read 单次输出（含行号前缀）占 maxOutputLength 的比例，随外置阈值联动，让单次 read 尽量多读且不触发外置
		double outputRatio = ctx.toolConfigPort().read().outputRatio();
		int budget = (int) (ctx.toolConfigPort().common().maxOutputLength() * outputRatio);

		List<String> result = new ArrayList<>(lineCount);
		boolean hasMore = false;
		boolean binary = false;
		boolean fileEmpty = true;
		boolean budgetSkipped = false;
		int selectedBytes = 0;

		try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			String line;
			int lineIdx = 0;
			while ((line = reader.readLine()) != null) {
				fileEmpty = false;
				// 二进制检测覆盖前 100 行 + 实际读取范围内的行
				// ponytail: 天花板——100 行外且不在读取范围内的行不检测；混合文件（前文本后二进制且 start 远离 0）极少见
				// 检测维度对齐 opencode binary()：NUL 字节 + 非打印字符比例 > 0.3
				if ((lineIdx < BINARY_DETECT_HEAD_LINES || (lineIdx >= startLine && lineIdx < startLine + lineCount))
						&& (line.contains("\0") || hasHighNonPrintableRatio(line))) {
					binary = true;
					break;
				}
				boolean inRange = lineIdx >= startLine;
				// 双维度上限：行数与预算累计（内容+行号前缀）任一先到即停，保证含行号的总输出不超过动态预算
				if (inRange) {
					// 行数或预算已满：探测是否还有后续行，供 LLM 用 offset 分页继续
					if (result.size() >= lineCount || selectedBytes >= budget) {
						hasMore = reader.readLine() != null;
						break;
					}
					// 对齐 claude code：整行完整返回，不做固定长度截断（jsonl 等超长单行可读全）
					// 预算计入本行行号宽度 + "→" + 内容 + 换行；右对齐补空格少量未计，由 outputRatio 余量吸收
					int lineNumWidth = String.valueOf(start + result.size()).length();
					int nextBytes = selectedBytes + lineNumWidth + 1 + line.length() + 1;
					if (nextBytes > budget) {
						// 单行超预算：整行跳过不返回（对齐 claude code tryPush 的 truncated 语义），
						// 避免超外置阈值反向触发"读→再外置"循环
						budgetSkipped = true;
						hasMore = true;
						break;
					}
					result.add(line);
					selectedBytes = nextBytes;
				}
				lineIdx++;
			}
		}
		catch (IOException e) {
			log.error("[READ] 读取失败", e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 读取失败: " + e.getMessage());
		}

		if (binary) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 二进制文件，无法读取: " + filePath);
		}

		if (result.isEmpty()) {
			if (fileEmpty) {
				return ToolExecutionResult.successText("文件为空: " + filePath);
			}
			if (budgetSkipped) {
				return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
						"错误: 起始行超长，单行内容超过单次读取预算，无法读取。请改用 grep 搜索关键字定位内容: " + filePath);
			}
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 起始偏移量超出文件行数: offset=" + start);
		}

		int readCount = result.size();
		int maxLineNumWidth = String.valueOf(start + readCount - 1).length();
		StringBuilder outputBuf = new StringBuilder(readCount * 80);
		for (int i = 0; i < readCount; i++) {
			String numStr = String.valueOf(start + i);
			outputBuf.append(" ".repeat(maxLineNumWidth - numStr.length()));
			outputBuf.append(numStr);
			outputBuf.append("→");
			outputBuf.append(result.get(i));
			if (i < readCount - 1) {
				outputBuf.append("\n");
			}
		}

		String output = outputBuf.toString();
		if (hasMore) {
			// 提示还有更多内容，并给出下次读取的 offset（分页指针），让 LLM 用 offset 参数继续读取
			output += "\n\n[已读取 " + readCount + " 行，还有更多行。可使用 read 工具的 offset=" + (start + readCount) + " 参数继续读取]";
		}

		log.info("[READ] 读取 {} 行", readCount);

		// F-9: 记录读取状态（read-before-write 校验的数据源，对齐 Claude Code readFileState）
		// 全文读取（offset/limit 均未指定且未截断）记录内容供内容兜底；分页/截断仅记录 mtime
		try {
			boolean fullRead = d.offset() == null && d.limit() == null && !hasMore;
			if (fullRead) {
				FileReadStateRegistry.recordFullRead(path, Files.readString(path));
			}
			else {
				FileReadStateRegistry.recordPartialRead(path);
			}
		}
		catch (IOException e) {
			// 状态记录失败不影响读取结果（后续写操作按未读取处理），仅告警
			log.warn("[READ] 记录读取状态失败: {}", e.getMessage());
		}

		return ToolExecutionResult.success(new ReadOutput(filePath), List.of(new ToolTextContent(output)));
	}

	/**
	 * 判断一行文本中非打印字符（控制字符）占比是否超过 0.3（对齐 opencode binary() 的阈值）。
	 * <p>
	 * 非打印字符指 ASCII 控制字符（C0 控制字符除 \t、\n、\r 外，即 char < 9 或 14~31）。 中文字符（>127）与常规可打印 ASCII
	 * 均不计入，避免误判 UTF-8 文本。 空行返回 false。
	 * </p>
	 * @param line 单行文本
	 * @return 非打印字符占比 > 0.3 返回 true
	 */
	private boolean hasHighNonPrintableRatio(String line) {
		if (line.isEmpty()) {
			return false;
		}
		int nonPrintable = 0;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (c < 9 || (c > 13 && c < 32)) {
				nonPrintable++;
			}
		}
		return (double) nonPrintable / line.length() > 0.3;
	}

	/**
	 * 读取 PDF 文件指定页码范围的文本。
	 * @param d 读取 PDF 决策（携带 path/rawFilePath/pages）
	 * @param ctx 执行上下文
	 * @return PDF 文本（所有分支均附带 ReadOutput 结构化数据）
	 */
	private ToolExecutionResult readPdf(FileReadDecision.ReadPdf d, ToolExecutionContext ctx) {
		Path path = d.path();
		String filePath = d.rawFilePath();

		// PDF 文件大小预检，防止 Loader.loadPDF 将整个 PDF 加载到内存导致 OOM
		long maxPdfSize = ctx.toolConfigPort().read().pdf().maxSizeBytes();
		long pdfSize;
		try {
			pdfSize = Files.size(path);
		}
		catch (IOException e) {
			log.error("[READ] PDF 文件大小获取失败", e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: PDF 文件大小获取失败: " + e.getMessage());
		}
		if (pdfSize > maxPdfSize) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
					"错误: PDF 文件过大 (" + FileSizeFormatter.formatSize(pdfSize) + ")，超过上限 "
							+ FileSizeFormatter.formatSize(maxPdfSize) + "，请分段处理或使用专用 PDF 工具: " + path.getFileName());
		}

		// ponytail: Loader.loadPDF(path.toFile()) 将整个 PDF 加载到内存，单文件上限 maxPdfSize（默认
		// 50MB）已规避 OOM 风险。
		// 天花板：超过 50MB 的 PDF 需拆分或改用 PDFStream 流式加载；当前满足单 Agent 场景。
		try (PDDocument doc = Loader.loadPDF(path.toFile())) {
			int totalPages = doc.getNumberOfPages();
			if (totalPages == 0) {
				return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
						"错误: PDF 文件无页或已损坏: " + path.getFileName());
			}

			int maxPdfPages = ctx.toolConfigPort().read().pdf().maxPages();
			int startPage;
			int endPage;
			if (d.pages() == null || d.pages().isBlank()) {
				startPage = 1;
				endPage = Math.min(totalPages, maxPdfPages);
			}
			else {
				int[] range = parsePageRange(d.pages(), totalPages, maxPdfPages);
				startPage = range[0];
				endPage = range[1];
			}

			PDFTextStripper stripper = new PDFTextStripper();
			stripper.setStartPage(startPage);
			stripper.setEndPage(endPage);
			String text = stripper.getText(doc);

			String header = "[PDF] " + path.getFileName() + " | 第 " + startPage + "-" + endPage + " 页 / 共 " + totalPages
					+ " 页\n\n";
			return ToolExecutionResult.success(new ReadOutput(filePath), List.of(new ToolTextContent(header + text)));
		}
		catch (IOException e) {
			log.error("[READ] PDF 读取失败", e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: PDF 读取失败: " + e.getMessage());
		}
	}

	/**
	 * 返回图片文件元信息（不读取内容）。
	 * @param d 读取图片决策（携带 path/rawFilePath）
	 * @param ctx 执行上下文
	 * @return 图片元信息字符串（所有分支均附带 ReadOutput 结构化数据）
	 */
	private ToolExecutionResult imageInfo(FileReadDecision.ReadImage d, ToolExecutionContext ctx) {
		Path path = d.path();
		try {
			long size = Files.size(path);
			String name = path.getFileName().toString();
			String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT) : "未知";
			return ToolExecutionResult.success(new ReadOutput(d.rawFilePath()), List.of(new ToolTextContent("图片文件: "
					+ name + " | 格式: " + ext + " | 大小: " + FileSizeFormatter.formatSize(size) + "（暂不支持图片内容读取）")));
		}
		catch (IOException e) {
			log.error("[READ] 图片元信息获取失败", e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 图片元信息获取失败: " + e.getMessage());
		}
	}

	/**
	 * 解析页码范围字符串。
	 * @param pages 页码范围（如 "1-5"、"3"、"10-20"）
	 * @param totalPages PDF 总页数
	 * @param maxPdfPages 单次请求最大页数上限
	 * @return int[2]，[0]=起始页，[1]=结束页
	 * @throws IllegalArgumentException 页码格式错误或 startPage > endPage 时抛出
	 */
	private int[] parsePageRange(String pages, int totalPages, int maxPdfPages) {
		String trimmed = pages.trim();
		int startPage;
		int endPage;

		int dashIdx = trimmed.indexOf('-');
		if (dashIdx >= 0) {
			startPage = Integer.parseInt(trimmed.substring(0, dashIdx).trim());
			endPage = Integer.parseInt(trimmed.substring(dashIdx + 1).trim());
		}
		else {
			startPage = endPage = Integer.parseInt(trimmed);
		}

		// 校验 startPage <= endPage（如 "5-3" 视为参数错误而非静默处理）
		if (startPage > endPage) {
			throw new IllegalArgumentException("页码范围错误: startPage(" + startPage + ") > endPage(" + endPage + ")");
		}
		if (startPage < 1) {
			startPage = 1;
		}
		if (endPage > totalPages) {
			endPage = totalPages;
		}
		if (endPage - startPage + 1 > maxPdfPages) {
			endPage = startPage + maxPdfPages - 1;
		}

		return new int[] { startPage, endPage };
	}

}
