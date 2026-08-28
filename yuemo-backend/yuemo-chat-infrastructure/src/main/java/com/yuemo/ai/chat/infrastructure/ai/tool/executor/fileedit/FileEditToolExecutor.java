package com.yuemo.ai.chat.infrastructure.ai.tool.executor.fileedit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.fileedit.FileEditDecision;
import com.yuemo.ai.chat.domain.model.session.identity.SnapshotId;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.FileOperationLock;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.FileReadStateRegistry;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.EditOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.FileChangeDiff;
import com.yuemo.ai.chat.infrastructure.persistence.AtomicFileWriter;
import com.yuemo.ai.chat.infrastructure.util.FileSizeFormatter;

import lombok.extern.slf4j.Slf4j;

/**
 * 文件精确替换工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link FileEditDecision}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.fileedit.FileEditToolPolicy}
 * 决策产生），执行精确替换：存在性检查 → 大小预检 → 读取内容 → BOM 处理 → 行尾归一化 → 匹配数统计 →
 * 快照备份 → 替换 → 原子写入 → 结构化输出。
 * </p>
 *
 * <p>
 * 支持 UTF-8 BOM 保留和行尾风格自动归一化（\n / \r\n），避免行尾差异导致匹配失败。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（文件存在性检查、大小预检、读取、BOM/行尾处理、匹配数统计、快照创建、原子写入），
 * 不含任何领域决策逻辑（参数校验、路径安全已在 domain 层完成）。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(EditFile, ctx)"] --> B{"Files.exists(path)?"}
 *     B -- 否 --> B1["返回错误: 文件不存在"]
 *     B -- 是 --> C{"size > maxFileSize?"}
 *     C -- 是 --> C1["返回错误: 文件过大"]
 *     C -- 否 --> D["读取文件内容"]
 *     D --> E["BOM 剥离 + 行尾检测"]
 *     E --> F["old/new_string 行尾归一化"]
 *     F --> G["统计匹配数"]
 *     G --> H{"匹配数 == 0?"}
 *     H -- 是 --> H1["返回错误: 未找到 old_string"]
 *     H -- 否 --> I{"匹配数 > 1 且 !replaceAll?"}
 *     I -- 是 --> I1["返回错误: 匹配不唯一"]
 *     I -- 否 --> J["snapshotPort.createSnapshot"]
 *     J --> K["执行替换 + BOM 重组"]
 *     K --> L["AtomicFileWriter.atomicWrite"]
 *     L --> M["返回 ToolExecutionResult(text, EditOutput)"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class FileEditToolExecutor implements ToolExecutor<FileEditDecision> {

	/** UTF-8 BOM 标记 */
	private static final String UTF8_BOM = "\uFEFF";

	/** Unix 行尾 */
	private static final String LF = "\n";

	/** Windows 行尾 */
	private static final String CRLF = "\r\n";

	private final FileOperationLock fileOperationLock;

	/**
	 * 构造 FileEditToolExecutor，注入文件操作锁。
	 * @param fileOperationLock 文件操作锁（串行化同一文件的读-改-写，防止并发 lost update）
	 */
	public FileEditToolExecutor(FileOperationLock fileOperationLock) {
		this.fileOperationLock = fileOperationLock;
	}

	@Override
	public ToolType supportType() {
		return ToolType.FILE_EDIT;
	}

	/**
	 * 执行文件精确替换决策（IO 操作）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link FileEditDecision} 的 sealed 子类型（当前仅
	 * {@link FileEditDecision.EditFile}）。 Decision 自携带
	 * {@code rawFilePath/oldStr/newStr/replaceAll}，执行器无需回溯 {@code ToolCallRequest}。
	 * </p>
	 * @param decision 领域决策（携带 path/rawFilePath/oldStr/newStr/replaceAll）
	 * @param ctx 执行上下文（携带配置端口、原始 request）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(FileEditDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case FileEditDecision.EditFile e -> editFile(e, ctx);
		};
	}

	/**
	 * 精确替换文件内容：存在性检查 → 大小预检 → 读取 → BOM/行尾处理 → 匹配数统计 → 快照 → 替换 → 原子写入 → 结构化输出。
	 * @param d 编辑文件决策（携带 path/rawFilePath/oldStr/newStr/replaceAll）
	 * @param ctx 执行上下文
	 * @return 执行结果（成功路径附带 EditOutput 结构化数据，错误兜底仅文本）
	 */
	private ToolExecutionResult editFile(FileEditDecision.EditFile d, ToolExecutionContext ctx) {
		Path path = d.path();
		String filePath = d.rawFilePath();
		String oldStr = d.oldStr();
		String newStr = d.newStr();
		boolean replaceAll = d.replaceAll();

		log.info("[EDIT] path={} replaceAll={}", path, replaceAll);

		// 文件锁：串行化同一文件的读-改-写，防止并发编辑导致 lost update
		return fileOperationLock.withFileLock(filePath, () -> {
			try {
				// F-1: 文件不存在直接拒绝（不再支持新建文件分支）
				if (!Files.exists(path)) {
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 文件不存在: " + filePath);
				}

				// F-2: 大文件预检（从 ToolConfigPort 实时读取，支持运行时 PATCH 热更新），防止 Files.readString
				// OOM
				long maxFileSize = ctx.toolConfigPort().fileEdit().maxFileSizeBytes();
				long fileSize = Files.size(path);
				if (fileSize > maxFileSize) {
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
							"错误: 文件过大 (" + FileSizeFormatter.formatSize(fileSize) + ")，超过编辑上限 "
									+ FileSizeFormatter.formatSize(maxFileSize) + "，请使用 Write 全量覆盖或分段处理: " + filePath);
				}

				// F-3: 读取文件内容
				String rawContent = Files.readString(path);

				// F-4: read-before-write 校验（对齐 Claude Code readFileState）
				// 编辑已存在文件前必须已 Read 且文件未被外部修改（人/IDE/其他进程/Bash 旁路），
				// 防止基于过期认知的替换丢失外部修改；校验通过后才建快照，避免孤儿快照
				FileReadStateRegistry.VerifyResult verify = FileReadStateRegistry.verify(path, rawContent);
				if (verify == FileReadStateRegistry.VerifyResult.NOT_READ) {
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
							"错误: 文件已存在但尚未读取，请先 read 确认当前内容后再编辑: " + filePath);
				}
				if (verify == FileReadStateRegistry.VerifyResult.STALE) {
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
							"错误: 文件自上次读取后被外部修改，请重新读取后再编辑: " + filePath);
				}

				// F-5: BOM 处理：检测并剥离 UTF-8 BOM，写回时按原状保留
				boolean hasBom = rawContent.startsWith(UTF8_BOM);
				String content = hasBom ? rawContent.substring(UTF8_BOM.length()) : rawContent;

				// F-6: 行尾归一化：检测文件原有行尾风格，将 old/new_string 转换为一致风格后匹配
				String lineEnding = detectLineEnding(content);
				String oldStrNorm = convertToLineEnding(oldStr, lineEnding);
				String newStrNorm = convertToLineEnding(newStr, lineEnding);

				// F-7: 统计匹配次数（用归一化后的 old_string）
				int matchCount = countMatches(content, oldStrNorm);
				if (matchCount == 0) {
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
							"错误: 未在文件中找到 old_string，必须精确匹配包括空白和缩进: " + filePath);
				}
				if (matchCount > 1 && !replaceAll) {
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
							"错误: old_string 在文件中出现 " + matchCount + " 次，请提供更多上下文以唯一匹配，或设置 replace_all=true");
				}

				// F-8: 快照创建移到所有校验通过之后、写入之前（避免孤儿快照）
				// 数据安全原则：快照失败必须拒绝编辑，防止原文件被覆盖后无回滚点
				// 通过 ctx.callbacks().onCreateFileSnapshot 委托 application 层：application 层从
				// session 查询
				// sessionId/turnId/rootTurnId 后调 FileSnapshotPort，infra 层不接触领域 ID。
				SnapshotId snapshotId;
				try {
					snapshotId = ctx.callbacks().onCreateFileSnapshot(path.toString());
				}
				catch (Exception e) {
					log.error("[EDIT] 创建快照失败，为防止数据丢失已拒绝编辑: {}", e.getMessage());
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
							"错误: 快照创建失败,为防止数据丢失已拒绝编辑: " + e.getMessage());
				}
				if (snapshotId == null) {
					// 兜底：callbacks 默认实现返回 null（未覆写时），按快照失败拒绝编辑
					log.error("[EDIT] callbacks.onCreateFileSnapshot 返回 null，为防止数据丢失已拒绝编辑");
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 快照创建失败,为防止数据丢失已拒绝编辑");
				}

				// F-9: 执行替换（使用归一化后的字符串）
				String newContent;
				int replaced;
				if (replaceAll) {
					newContent = content.replace(oldStrNorm, newStrNorm);
					replaced = matchCount;
				}
				else {
					// 用 indexOf + substring 实现首次替换，避免 replaceFirst 的正则编译开销
					int idx = content.indexOf(oldStrNorm);
					if (idx < 0) {
						// 理论上不会走到这里（前面 countMatches 已校验匹配数 > 0），防御性返回错误
						return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
								"错误: 未在文件中找到 old_string: " + filePath);
					}
					newContent = content.substring(0, idx) + newStrNorm + content.substring(idx + oldStrNorm.length());
					replaced = 1;
				}

				// 在 BOM 重组前计算 diff：content(BOM 剥离) 为改前、newContent 为改后，两者行级对比最准确
				FileChangeDiff fileChangeDiff = FileChangeDiff.compute(filePath, FileChangeDiff.MODIFIED, content,
						newContent);

				// F-10: BOM 重组：写回时按原状恢复 BOM
				newContent = restoreBom(newContent, hasBom);

				// F-11: 原子写入（写临时文件 + ATOMIC_MOVE），防止 JVM 崩溃导致文件截断
				AtomicFileWriter.atomicWrite(path, newContent);

				// F-12: 更新读取状态为写入后的内容（编辑工具自视为一次全文读取），供后续 Write/Edit 校验
				FileReadStateRegistry.recordWrite(path, newContent);

				// fileChangeDiff 供前端消息末尾「N 个文件已更改」汇总，old/new_string 供前端块内 diff 兜底
				return ToolExecutionResult.success(
						new EditOutput(filePath, oldStr, newStr, replaceAll, replaced, fileChangeDiff),
						List.of(new ToolTextContent("成功: 已在 " + filePath + " 中替换 " + replaced + " 处")));
			}
			catch (SecurityException e) {
				return ToolExecutionResult.failure(ToolResultCode.PERMISSION_DENIED, "错误: " + e.getMessage());
			}
			catch (IOException e) {
				return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 编辑文件失败: " + e.getMessage());
			}
			catch (IllegalArgumentException e) {
				return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 参数错误: " + e.getMessage());
			}
		});
	}

	/**
	 * 检测文本主导行尾风格。
	 * <p>
	 * 统计 CRLF 与独立 LF 出现次数，以多数决定文件行尾风格；避免 contains(CRLF) 在混合行尾文件中误判。
	 * </p>
	 * @param text 文件内容
	 * @return {@link #CRLF} 或 {@link #LF}
	 */
	private static String detectLineEnding(String text) {
		int crlfCount = 0;
		int lfCount = 0;
		int i = 0;
		int len = text.length();
		while (i < len) {
			char c = text.charAt(i);
			if (c == '\r') {
				if (i + 1 < len && text.charAt(i + 1) == '\n') {
					crlfCount++;
					i += 2;
					continue;
				}
			}
			else if (c == '\n') {
				lfCount++;
			}
			i++;
		}
		return crlfCount >= lfCount ? CRLF : LF;
	}

	/**
	 * 将文本行尾统一转换为目标风格。
	 * @param text 待转换文本
	 * @param ending 目标行尾（{@link #CRLF} 或 {@link #LF}）
	 * @return 转换后的文本
	 */
	private static String convertToLineEnding(String text, String ending) {
		String normalized = text.replace(CRLF, LF);
		return CRLF.equals(ending) ? normalized.replace(LF, CRLF) : normalized;
	}

	/**
	 * 写回时按原状恢复 BOM 前缀。
	 * @param content 替换后的内容
	 * @param hasBom 原文件是否有 BOM
	 * @return 带 BOM 前缀的内容（仅在原文件有 BOM 且内容未以 BOM 开头时添加）
	 */
	private static String restoreBom(String content, boolean hasBom) {
		return hasBom && !content.startsWith(UTF8_BOM) ? UTF8_BOM + content : content;
	}

	/**
	 * 统计子串在内容中出现次数（用 indexOf 循环，避免 split 产生大数组）。
	 * @param content 文件内容
	 * @param substr 待统计子串（非空）
	 * @return 出现次数
	 */
	private static int countMatches(String content, String substr) {
		if (substr.isEmpty()) {
			return 0;
		}
		int count = 0;
		int idx = 0;
		while ((idx = content.indexOf(substr, idx)) != -1) {
			count++;
			idx += substr.length();
		}
		return count;
	}

}
