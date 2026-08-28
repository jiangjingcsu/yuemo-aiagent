package com.yuemo.ai.chat.domain.model.capability.tool.fileedit;

import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * FileEdit 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 FileEdit 的领域决策规则：workspace 注入检查、old/new_string 非空检查、old==new 检查、 old 为空检查、
 * 路径安全解析。 返回 {@link FileEditDecision}（携带执行参数）或 {@link Reject}（携带拒绝原因）。 真正的文件编辑
 * IO 由 infrastructure 层的 {@code FileEditToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：决策层不做 IO 操作（不检查文件存在性、不做大小预检、不读文件内容、不做 BOM/行尾处理、不统计匹配数）。
 * 这些 IO 校验由 executor 处理，保持 domain 层纯净与可独立单元测试。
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
 *     B -- 是 --> C{"old/new_string 非 null?"}
 *     C -- 否 --> R2["Reject(参数错误)"]
 *     C -- 是 --> D{"old == new?"}
 *     D -- 是 --> R3["Reject(无意义的编辑)"]
 *     D -- 否 --> E{"old 为空?"}
 *     E -- 是 --> R4["Reject(请用 Write 创建文件)"]
 *     E -- 否 --> F["resolveWithinMainDir(file_path)"]
 *     F --> G{"路径解析成功?"}
 *     G -- 否 --> R5["Reject(路径越权)"]
 *     G -- 是 --> H["EditFile(path, rawFilePath, oldStr, newStr, replaceAll)"]
 * ```
 * @formatter:on
 */
public class FileEditToolPolicy implements ToolPolicy<FileEditInput, FileEditDecision> {

	/**
	 * FileEdit 的权限匹配输入为 file_path，供 PermissionRule.matchesPattern 匹配文件路径模式。
	 */
	@Override
	public String extractPermissionInput(FileEditInput input) {
		return input == null ? null : input.file_path();
	}

	/**
	 * FileEdit 的路径预检查输入为 file_path（与 extractPermissionInput 一致）。
	 */
	@Override
	public String extractToolPath(FileEditInput input) {
		return input == null ? null : input.file_path();
	}

	/**
	 * 领域决策：参数校验 + 路径安全解析。
	 * <p>
	 * 不做任何 IO 操作（不检查文件存在性、不做大小预检、不读文件内容、不做 BOM/行尾处理、不统计匹配数）。 这些 IO 校验由 executor 处理。
	 * </p>
	 * @param tool 工具聚合根（当前 FileEdit 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link FileEditDecision}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<FileEditInput> req) {
		FileEditInput in = req.input();

		// 1. workspace 注入检查（自检场景可能未注入）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}

		// 2. null 参数检查（inputschema.json 声明 old_string/new_string 为 required）
		if (in.old_string() == null) {
			return new Reject("错误: old_string 不能为 null");
		}
		if (in.new_string() == null) {
			return new Reject("错误: new_string 不能为 null");
		}

		String oldStr = in.old_string();
		String newStr = in.new_string();
		boolean replaceAll = Boolean.TRUE.equals(in.replace_all());

		// 3. old_string 与 new_string 不能相同（无意义的编辑，无需 IO 即可判断）
		if (oldStr.equals(newStr)) {
			return new Reject("错误: old_string 与 new_string 相同，无意义的编辑");
		}

		// 4. old_string 不能为空（对齐 opencode：创建文件请用 Write）
		if (oldStr.isEmpty()) {
			return new Reject("错误: old_string 不能为空，如需创建新文件请使用 Write 工具");
		}

		// 5. 路径解析（仅 resolvePath，安全检查由外层 ParallelToolCallingManager 负责）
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

		// 6. rawFilePath 与 replaceAll 随 Decision 传递，让执行器自包含，无需回溯 request
		return new FileEditDecision.EditFile(filePath, in.file_path(), oldStr, newStr, replaceAll);
	}

}
