package com.yuemo.ai.chat.domain.model.capability.tool.filewrite;

import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * FileWrite 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 FileWrite 的领域决策规则：workspace 注入检查、content 非空检查、路径安全解析。 返回
 * {@link FileWriteDecision}（携带执行参数）或 {@link Reject}（携带拒绝原因）。 真正的文件写入 IO 由
 * infrastructure 层的 {@code FileWriteToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：决策层不做 IO 操作（不检查文件存在性、不检查目标是否目录、不做大小预检）。 这些 IO 校验由
 * executor 处理，保持 domain 层纯净与可独立单元测试。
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
 *     B -- 是 --> C{"content != null?"}
 *     C -- 否 --> R2["Reject(content 不能为 null)"]
 *     C -- 是 --> D["resolveWithinMainDir(file_path)"]
 *     D --> E{"路径解析成功?"}
 *     E -- 否 --> R3["Reject(路径越权)"]
 *     E -- 是 --> F["WriteFile(path, rawFilePath, content)"]
 * ```
 * @formatter:on
 */
public class FileWriteToolPolicy implements ToolPolicy<FileWriteInput, FileWriteDecision> {

	/**
	 * FileWrite 的权限匹配输入为 file_path，供 PermissionRule.matchesPattern 匹配文件路径模式。
	 */
	@Override
	public String extractPermissionInput(FileWriteInput input) {
		return input == null ? null : input.file_path();
	}

	/**
	 * FileWrite 的路径预检查输入为 file_path（与 extractPermissionInput 一致）。
	 */
	@Override
	public String extractToolPath(FileWriteInput input) {
		return input == null ? null : input.file_path();
	}

	/**
	 * 领域决策：参数校验 + 路径安全解析。
	 * <p>
	 * 不做任何 IO 操作（不检查文件存在性、不检查目标是否目录、不做大小预检）。 这些 IO 校验由 executor 处理。
	 * </p>
	 * @param tool 工具聚合根（当前 FileWrite 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link FileWriteDecision}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<FileWriteInput> req) {
		FileWriteInput in = req.input();

		// 1. workspace 注入检查（自检场景可能未注入）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}

		// 2. content 非空检查（inputschema.json 声明 content 为 required）
		if (in.content() == null) {
			return new Reject("错误: content 不能为 null");
		}

		// 3. 路径解析（仅 resolvePath，安全检查由外层 ParallelToolCallingManager 负责）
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

		// 4. rawFilePath 随 Decision 传递，让执行器自包含，无需回溯 request
		return new FileWriteDecision.WriteFile(filePath, in.file_path(), in.content());
	}

}
