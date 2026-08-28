package com.yuemo.ai.chat.domain.model.capability.tool.fileread;

import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.FileTypes;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * FileRead 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 FileRead 的领域决策规则：workspace 注入检查、路径安全解析、offset/limit 参数校验、文件类型分流。 返回
 * {@link FileReadDecision}（携带执行参数）或 {@link Reject}（携带拒绝原因）。 真正的文件读取 IO 由 infrastructure 层的
 * {@code FileReadToolExecutor} 执行。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"workspace != null?"}
 *     B -- 否 --> R1["Reject(缺少工作区上下文)"]
 *     B -- 是 --> C["resolveWithinMainDir(file_path)"]
 *     C --> D{"路径解析成功?"}
 *     D -- 否 --> R2["Reject(路径越权)"]
 *     D -- 是 --> E{"offset/limit 合法?"}
 *     E -- 否 --> R3["Reject(参数错误)"]
 *     E -- 是 --> F{"二进制扩展名?"}
 *     F -- 是 --> R4["Reject(二进制文件)"]
 *     F -- 否 --> G{"文件扩展名?"}
 *     G -- ".pdf" --> D1["ReadPdf(path, pages)"]
 *     G -- 图片扩展名 --> D2["ReadImage(path)"]
 *     G -- 其他 --> D3["ReadText(path, offset, limit)"]
 * ```
 * @formatter:on
 */
public class FileReadToolPolicy implements ToolPolicy<FileReadInput, FileReadDecision> {

	/**
	 * FileRead 的权限匹配输入为 file_path，供 PermissionRule.matchesPattern 匹配文件路径模式。
	 */
	@Override
	public String extractPermissionInput(FileReadInput input) {
		return input == null ? null : input.file_path();
	}

	/**
	 * FileRead 的路径预检查输入为 file_path（与 extractPermissionInput 一致，FileRead 的权限匹配与路径越权检查都用
	 * file_path）。
	 */
	@Override
	public String extractToolPath(FileReadInput input) {
		return input == null ? null : input.file_path();
	}

	/**
	 * 领域决策：参数校验 + 路径安全解析 + 文件类型分流。
	 * <p>
	 * 不做任何 IO 操作（不检查文件存在性、不读取文件内容）。文件存在性等 IO 错误由 executor 处理。
	 * </p>
	 * @param tool 工具聚合根（当前 FileRead 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link FileReadDecision}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<FileReadInput> req) {
		FileReadInput in = req.input();

		// 1. workspace 注入检查（自检场景可能未注入）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}

		// 2. 路径解析（仅 resolvePath，安全检查由外层 ParallelToolCallingManager 负责）
		// 可能抛 SecurityException（URL 拒绝）/ IllegalArgumentException（null/blank）
		Path filePath;
		try {
			filePath = req.workspace().resolvePath(in.file_path());
		}
		catch (SecurityException e) {
			return new Reject("错误: 安全错误: " + e.getMessage());
		}
		catch (IllegalArgumentException e) {
			return new Reject("错误: " + e.getMessage());
		}

		// 3. 参数校验（负值/零值直接返回参数错误，不做静默纠正，让 LLM 察觉参数错误）
		// offset 为 1-based，最小值为 1
		if (in.offset() != null && in.offset() < 1) {
			return new Reject("错误: offset 必须 >= 1（1-based 起始行）: " + in.offset());
		}
		if (in.limit() != null && in.limit() < 1) {
			return new Reject("错误: limit 必须 >= 1: " + in.limit());
		}

		// 4. 二进制扩展名黑名单检查（对齐 opencode read 工具的 extensions 集合，直接拒绝而非尝试读取）
		// ponytail: 仅按扩展名黑名单判断，无法覆盖无扩展名/伪装扩展名的二进制；内容级检测（NUL/非打印字符比例）由执行器兜底
		if (FileTypes.isBinary(filePath)) {
			return new Reject("错误: 二进制文件，无法以文本方式读取: " + in.file_path());
		}

		// 5. 文件类型分流（基于扩展名的纯字符串判断，无 IO）
		// rawFilePath 随 Decision 传递，让执行器自包含，无需回溯 request
		String rawFilePath = in.file_path();
		if (FileTypes.isPdf(filePath)) {
			return new FileReadDecision.ReadPdf(filePath, rawFilePath, in.pages());
		}
		if (FileTypes.isImage(filePath)) {
			return new FileReadDecision.ReadImage(filePath, rawFilePath);
		}
		return new FileReadDecision.ReadText(filePath, rawFilePath, in.offset(), in.limit());
	}

}
