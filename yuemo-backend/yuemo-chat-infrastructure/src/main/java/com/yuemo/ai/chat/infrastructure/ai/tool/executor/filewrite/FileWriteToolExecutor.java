package com.yuemo.ai.chat.infrastructure.ai.tool.executor.filewrite;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.filewrite.FileWriteDecision;
import com.yuemo.ai.chat.domain.model.session.identity.SnapshotId;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.FileOperationLock;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.FileReadStateRegistry;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.WriteOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.FileChangeDiff;
import com.yuemo.ai.chat.infrastructure.persistence.AtomicFileWriter;

import lombok.extern.slf4j.Slf4j;

/**
 * 文件写入工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link FileWriteDecision}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.filewrite.FileWriteToolPolicy}
 * 决策产生），执行覆盖写文件：目录检查 → 父目录创建 → 大小预检 → 快照备份 → 原子写入 → 结构化输出。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（目录检查、父目录创建、文件大小预检、快照创建、原子写入）， 不含任何领域决策逻辑
 * （参数校验、路径安全已在 domain 层完成）。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(WriteFile, ctx)"] --> B{"Files.isDirectory(path)?"}
 *     B -- 是 --> B1["返回错误: 是目录"]
 *     B -- 否 --> C["Files.createDirectories(父目录)"]
 *     C --> D{"content.length > maxSize?"}
 *     D -- 是 --> D1["返回错误: 文件过大"]
 *     D -- 否 --> E{"Files.isRegularFile(path)?"}
 *     E -- 是 --> F["snapshotPort.createSnapshot"]
 *     E -- 否 --> G["跳过快照（新建文件）"]
 *     F --> F1{"快照成功?"}
 *     F1 -- 否 --> F2["返回错误: 快照失败拒绝写入"]
 *     F1 -- 是 --> H["AtomicFileWriter.atomicWrite"]
 *     G --> H
 *     H --> I["返回 ToolExecutionResult(text, WriteOutput)"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class FileWriteToolExecutor implements ToolExecutor<FileWriteDecision> {

	private final FileOperationLock fileOperationLock;

	/**
	 * 构造 FileWriteToolExecutor，注入文件操作锁。
	 * @param fileOperationLock 文件操作锁（串行化同一文件的读-改-写，防止并发写同一文件导致 lost update）
	 */
	public FileWriteToolExecutor(FileOperationLock fileOperationLock) {
		this.fileOperationLock = fileOperationLock;
	}

	@Override
	public ToolType supportType() {
		return ToolType.FILE_WRITE;
	}

	/**
	 * 执行文件写入决策（IO 操作）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link FileWriteDecision} 的 sealed 子类型（当前仅
	 * {@link FileWriteDecision.WriteFile}）。 Decision 自携带 {@code rawFilePath} 与
	 * {@code content}，执行器无需回溯 {@code ToolCallRequest}。
	 * </p>
	 * @param decision 领域决策（携带 path/rawFilePath/content）
	 * @param ctx 执行上下文（携带配置端口、原始 request）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(FileWriteDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case FileWriteDecision.WriteFile w -> writeFile(w, ctx);
		};
	}

	/**
	 * 覆盖写文件：目录检查 → 父目录创建 → 大小预检 → 快照备份 → 原子写入 → 结构化输出。
	 * @param d 写文件决策（携带 path/rawFilePath/content）
	 * @param ctx 执行上下文
	 * @return 执行结果（成功路径附带 WriteOutput 结构化数据，错误兜底仅文本）
	 */
	private ToolExecutionResult writeFile(FileWriteDecision.WriteFile d, ToolExecutionContext ctx) {
		Path path = d.path();
		String filePath = d.rawFilePath();
		String content = d.content();

		log.info("[WRITE] path={} chars={}", path, content.length());

		// 文件锁：串行化同一文件的读-改-写，防止 Write 与 Write（或 Write 与 Edit）并发改同一文件时
		// 快照/旧内容读取与原子写入互相覆盖导致 lost update。锁按文件路径分桶，不同文件互不影响。
		return fileOperationLock.withFileLock(filePath, () -> {
			try {
				// F-1: 目标路径是目录时返回明确提示（而非让 writeString 抛 IOException "Is a directory"）
				if (Files.isDirectory(path)) {
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
							"错误: 目标路径是目录，无法写入: " + filePath);
				}

				// F-2: 自动创建父目录
				Path parent = path.getParent();
				if (parent != null) {
					Files.createDirectories(parent);
				}

				// F-3: 文件大小预检（从 ToolConfigPort 实时读取，支持运行时 PATCH 热更新）
				int maxWriteSize = ctx.toolConfigPort().fileWrite().maxSize();
				if (content.length() > maxWriteSize) {
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 文件过大 (" + content.length()
							+ " 字符)，超过写入上限 " + maxWriteSize + " 字符，请分段写入或使用专用工具: " + filePath);
				}

				// F-4: 读取改前内容（read-before-write 校验与 diff 共用），并判定变更状态
				// 存在 → modified（对照旧内容行级 diff）；不存在（新建）→ added（全新增）
				boolean existed = Files.isRegularFile(path);
				String oldContent = existed ? Files.readString(path) : null;

				// F-5: read-before-write 校验（对齐 Claude Code readFileState）
				// 写已存在文件前必须已 Read 且文件未被外部修改（人/IDE/其他进程），
				// 防止基于过期认知的全量覆盖丢失外部修改；校验通过后才建快照，避免孤儿快照
				if (existed) {
					FileReadStateRegistry.VerifyResult verify = FileReadStateRegistry.verify(path, oldContent);
					if (verify == FileReadStateRegistry.VerifyResult.NOT_READ) {
						return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
								"错误: 文件已存在但尚未读取，请先 read 确认当前内容后再写入: " + filePath);
					}
					if (verify == FileReadStateRegistry.VerifyResult.STALE) {
						return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
								"错误: 文件自上次读取后被外部修改，请重新读取后再写入: " + filePath);
					}
				}

				// F-6: 创建快照（无论文件是否存在）。
				// 文件存在：deleted=false，回滚时恢复 content。
				// 文件不存在（新建文件）：deleted=true 标记，回滚时删除文件还原"turn 开始前不存在"状态。
				// 数据安全原则：快照失败必须拒绝写入，防止原文件被覆盖后无回滚点。
				// 通过 ctx.callbacks().onCreateFileSnapshot 委托 application 层：application 层从
				// session 查询
				// sessionId/turnId/rootTurnId 后调 FileSnapshotPort，infra 层不接触领域 ID。
				// ponytail: 若未来需多用户并发，需在写入失败后检查文件是否被他人修改并补快照。
				SnapshotId snapshotId;
				try {
					snapshotId = ctx.callbacks().onCreateFileSnapshot(path.toString());
				}
				catch (Exception e) {
					log.error("[WRITE] 创建快照失败，为防止数据丢失已拒绝写入: {}", e.getMessage());
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
							"错误: 快照创建失败,为防止数据丢失已拒绝写入: " + e.getMessage());
				}
				if (snapshotId == null) {
					// 兜底：callbacks 默认实现返回 null（未覆写时），按快照失败拒绝写入
					log.error("[WRITE] callbacks.onCreateFileSnapshot 返回 null，为防止数据丢失已拒绝写入");
					return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 快照创建失败,为防止数据丢失已拒绝写入");
				}

				// F-7: 原子写入（写临时文件 + ATOMIC_MOVE），防止 JVM 崩溃导致文件截断
				AtomicFileWriter.atomicWrite(path, content);

				// F-8: 更新读取状态为写入后的内容（写入工具自视为一次全文读取），供后续 Write/Edit 校验
				FileReadStateRegistry.recordWrite(path, content);

				FileChangeDiff fileChangeDiff = FileChangeDiff.compute(filePath,
						existed ? FileChangeDiff.MODIFIED : FileChangeDiff.ADDED, oldContent, content);

				// 前端代码视图用：携带 content 供前端按扩展名做语法高亮展示
				// 大文件（>structuredContentLimit）只推送前 structuredContentLineLimit 行 +
				// truncated
				// 标记，避免 SSE 推送过大影响渲染性能
				int structuredLimit = ctx.toolConfigPort().fileWrite().structuredContentLimit();
				int structuredLineLimit = ctx.toolConfigPort().fileWrite().structuredContentLineLimit();
				String structuredContent = content;
				boolean truncated = false;
				if (content.length() > structuredLimit) {
					structuredContent = truncateFirstNLines(content, structuredLineLimit);
					truncated = true;
				}
				return ToolExecutionResult.success(
						new WriteOutput(filePath, structuredContent, content.length(), truncated, fileChangeDiff),
						List.of(new ToolTextContent("成功: 已写入 " + filePath + " (" + content.length() + " 字符)")));
			}
			catch (SecurityException e) {
				return ToolExecutionResult.failure(ToolResultCode.PERMISSION_DENIED, "错误: " + e.getMessage());
			}
			catch (IOException e) {
				return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 写入文件失败: " + e.getMessage());
			}
			catch (IllegalArgumentException e) {
				return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: 参数错误: " + e.getMessage());
			}
		});
	}

	/**
	 * 截取文本前 N 行（保留行尾），用于大文件 structured 推送截断。
	 * @param text 原始文本
	 * @param lineLimit 保留的行数
	 * @return 前 lineLimit 行的子串（含最后一行行尾），不足则原样返回
	 */
	private static String truncateFirstNLines(String text, int lineLimit) {
		int lineEnd = 0;
		int lineCount = 0;
		int len = text.length();
		while (lineEnd < len && lineCount < lineLimit) {
			int nextLf = text.indexOf('\n', lineEnd);
			if (nextLf < 0) {
				return text;
			}
			lineEnd = nextLf + 1;
			lineCount++;
		}
		return lineEnd > 0 ? text.substring(0, lineEnd) : text;
	}

}
