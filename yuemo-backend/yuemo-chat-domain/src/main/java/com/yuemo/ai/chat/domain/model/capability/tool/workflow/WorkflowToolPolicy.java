package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import java.util.regex.Pattern;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * Workflow 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 Workflow 的领域决策规则：workspace 注入检查、resumeFromRunId 格式校验、
 * script/scriptPath/name 优先级与必传校验、name 合法性校验（路径遍历防护）。
 * 返回 {@link WorkflowDecision}（携带原始输入字段，由 executor 解析脚本来源）或 {@link Reject}（携带拒绝原因）。
 * 真正的脚本读取、持久化、执行由 infrastructure 层的 {@code WorkflowToolExecutor} 完成。
 * </p>
 *
 * <p>
 * <b>纯逻辑 Policy</b>：本类不依赖任何 IO 与配置端口，所有校验均为纯领域逻辑。
 * 脚本长度校验需要读 {@code ToolConfigPort.Workflow.maxScriptLength}，由 executor 处理。
 * </p>
 *
 * <p>
 * <b>不参与 pattern 匹配</b>：按工具名 permission 匹配即可（继承
 * {@link ToolPolicy#extractPermissionInput} 默认实现返回 null）。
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
 *     B -- 是 --> C{"resumeFromRunId 格式合法?"}
 *     C -- 否 --> R2["Reject(resumeFromRunId 格式不合法)"]
 *     C -- 是 --> D{"script/scriptPath/name 必传其一?"}
 *     D -- 否 --> R3["Reject(必须提供三者之一)"]
 *     D -- 是 --> E{"name 非空时合法性校验?"}
 *     E -- 否 --> R4["Reject(name 含非法字符)"]
 *     E -- 是 --> F["ExecuteWorkflow(args, name, resumeFromRunId, script, scriptPath)"]
 * ```
 * @formatter:on
 */
public class WorkflowToolPolicy implements ToolPolicy<WorkflowInput, WorkflowDecision> {

	/**
	 * resumeFromRunId 格式校验正则：{@code wf_} + 至少 6 位小写字母/数字/连字符。
	 * <p>
	 * 对齐 Claude Code Workflow 协议约定的 runId 格式。
	 * </p>
	 */
	private static final Pattern RUN_ID_PATTERN = Pattern.compile("^wf_[a-z0-9-]{6,}$");

	/**
	 * 工作流名称合法性校验正则：仅允许字母/数字/下划线/连字符，防止路径遍历攻击。
	 */
	private static final Pattern WORKFLOW_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]+$");

	/**
	 * 领域决策：workspace 检查 + resumeFromRunId 格式校验 + script/scriptPath/name 优先级与必传校验 + name
	 * 合法性校验。
	 * <p>
	 * 不做任何 IO 操作（不读取脚本文件、不查找预定义工作流、不读取配置）。脚本来源解析与持久化由 executor 处理。
	 * </p>
	 * @param tool 工具聚合根（当前 Workflow 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link WorkflowDecision}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<WorkflowInput> req) {
		WorkflowInput in = req.input();

		// 1. workspace 注入检查（自检场景可能未注入）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}

		// 2. resumeFromRunId 格式校验（若提供）；resume 机制未实现，由 executor 返回明确错误
		if (in.resumeFromRunId() != null && !in.resumeFromRunId().isBlank()) {
			if (!RUN_ID_PATTERN.matcher(in.resumeFromRunId()).matches()) {
				return new Reject("错误: resumeFromRunId 格式不合法，需匹配 ^wf_[a-z0-9-]{6,}$，实际: " + in.resumeFromRunId());
			}
			// 格式合法即放行，executor 检测到 resumeFromRunId 非空时返回"resume 机制未实现"
		}

		// 3. script/scriptPath/name 必传其一校验（优先级：scriptPath > script > name，由 executor 解析）
		boolean hasScriptPath = in.scriptPath() != null && !in.scriptPath().isBlank();
		boolean hasScript = in.script() != null && !in.script().isBlank();
		boolean hasName = in.name() != null && !in.name().isBlank();
		if (!hasScriptPath && !hasScript && !hasName) {
			return new Reject("错误: 必须提供 script、scriptPath 或 name 三者之一");
		}

		// 4. name 合法性校验（路径遍历防护）：仅含字母/数字/下划线/连字符
		if (hasName && !WORKFLOW_NAME_PATTERN.matcher(in.name()).matches()) {
			return new Reject("错误: name 含非法字符，仅允许字母/数字/下划线/连字符: " + in.name());
		}

		// 5. maxConcurrency 范围校验（1..16；null = 引擎默认 3）
		if (in.maxConcurrency() != null && (in.maxConcurrency() < 1 || in.maxConcurrency() > 16)) {
			return new Reject("错误: maxConcurrency 必须在 1..16 之间，实际: " + in.maxConcurrency());
		}

		// 6. 构造 ExecuteWorkflow，携带原始输入字段（executor 按优先级解析脚本来源）
		return new WorkflowDecision.ExecuteWorkflow(in.args(), in.name(), in.resumeFromRunId(), in.script(),
				in.scriptPath(), in.maxConcurrency());
	}

}
