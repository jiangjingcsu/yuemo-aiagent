package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowDecision;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowLaunchRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunIds;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowScript;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowScriptParseException;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowScriptParser;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowOrchestratorPort;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.WorkflowOutput;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.AtomicFileWriter;

import lombok.extern.slf4j.Slf4j;

/**
 * Workflow 工作流编排工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link WorkflowDecision}，执行脚本来源解析 → 长度校验 → {@link WorkflowScriptParser} 快速校验
 * → 脚本持久化 → 经 {@link WorkflowOrchestratorPort} <b>后台启动</b> → 立即返回 runId。
 * 引擎在后台虚拟线程执行，完成/失败时经进度快照可查。
 * </p>
 *
 * <p>
 * <b>resume</b>：resumeFromRunId 非空时，同样解析脚本并校验，以 {@code resume=true} 提交；
 * 引擎按 journal 回放命中的 agent()（脚本未变时），仅重跑变更部分。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类做 IO（文件读取、脚本持久化、runs 目录构造）与运行时配置读取（脚本长度上限），
 * 不含领域决策（workspace 检查、参数校验已在 domain 层 Policy 完成）。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(ExecuteWorkflow, ctx)"] --> B["解析脚本来源 scriptPath>script>name"]
 *     B --> C["脚本长度校验"]
 *     C --> D["WorkflowScriptParser.parse 校验"]
 *     D -- 失败 --> E["返回错误文本"]
 *     D -- 通过 --> F["内联脚本持久化到 workflows/{runId}.js"]
 *     F --> G["构造 WorkflowLaunchRequest(resume=resumeFromRunId非空)"]
 *     G --> H["orchestratorPort.launch → 后台启动"]
 *     H --> I["返回 runId + scriptPath"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class WorkflowToolExecutor implements ToolExecutor<WorkflowDecision> {

	private final WorkflowOrchestratorPort orchestrator;

	public WorkflowToolExecutor(WorkflowOrchestratorPort orchestrator) {
		this.orchestrator = orchestrator;
	}

	@Override
	public ToolType supportType() {
		return ToolType.WORKFLOW;
	}

	/**
	 * 执行工作流决策。
	 * @param decision 领域决策（携带 args/name/resumeFromRunId/script/scriptPath/maxConcurrency）
	 * @param ctx 执行上下文（携带 workspace、配置端口、callbacks）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(WorkflowDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case WorkflowDecision.ExecuteWorkflow d -> executeWorkflow(d, ctx);
		};
	}

	/**
	 * 执行工作流：脚本来源解析 → 长度校验 → parse 校验 → 持久化 → 后台启动 → 返回结果。
	 */
	private ToolExecutionResult executeWorkflow(WorkflowDecision.ExecuteWorkflow d, ToolExecutionContext ctx) {
		// workspace 由 ParallelToolCallingManager 注入契约保证非 null（fast-fail）
		Workspace workspace = ctx.request().workspace();
		Path cwd = workspace.cwd();

		// 1. 解析脚本内容（优先级：scriptPath > script > name）
		ScriptSource source = resolveScriptSource(d, workspace);
		if (source.error() != null) {
			return ToolExecutionResult.failure(source.errorCode(), source.error());
		}
		String scriptContent = source.content();
		String resolvedScriptPath = source.resolvedPath();

		// 2. 脚本长度校验（运行时从 ToolConfigPort 读取生效上限）
		int maxScriptLength = ctx.toolConfigPort().workflow().maxScriptLength();
		if (scriptContent.length() > maxScriptLength) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
					"script 长度超出上限 " + maxScriptLength + "（实际 " + scriptContent.length() + "）");
		}

		// 3. 快速校验（meta 结构 + 常见错误分类）：失败直接返回文本，不进后台
		WorkflowScript parsed;
		try {
			parsed = WorkflowScriptParser.parse(scriptContent);
		}
		catch (WorkflowScriptParseException e) {
			log.warn("[WORKFLOW] 脚本校验失败: {}", e.getMessage());
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: " + e.getMessage());
		}

		// 4. 生成 runId（resume 复用传入 ID）
		String runId = d.resumeFromRunId() != null && !d.resumeFromRunId().isBlank() ? d.resumeFromRunId()
				: WorkflowRunIds.generate();

		// 5. 持久化脚本到项目 workflows 目录（若未通过 scriptPath 读取；路径解析必须用 WorkspaceLayout）
		if (resolvedScriptPath == null) {
			Path scriptFile = WorkspaceLayout.resolveWorkflowScriptFile(cwd, runId);
			try {
				Files.createDirectories(scriptFile.getParent());
				AtomicFileWriter.atomicWrite(scriptFile, scriptContent);
				resolvedScriptPath = scriptFile.toString();
				log.info("[WORKFLOW] 脚本已持久化: {}", resolvedScriptPath);
			}
			catch (IOException e) {
				log.warn("[WORKFLOW] 脚本持久化失败: {}", e.getMessage());
			}
		}

		// 6. 后台启动（经端口提交编排层）
		String workflowName = d.name() != null && !d.name().isBlank() ? d.name() : "workflow";
		WorkflowLaunchRequest launchReq = new WorkflowLaunchRequest(parsed.body(), d.args(), runId, workflowName,
				d.maxConcurrency(), d.resumeFromRunId() != null && !d.resumeFromRunId().isBlank(), ctx.callbacks(),
				workspace, new FileWorkflowJournalStore(WorkspaceLayout.workflowRunsDir(cwd)),
				new CompletableFuture<>());
		orchestrator.launch(launchReq);

		// 7. 返回结果
		StringBuilder result = new StringBuilder();
		if (d.resumeFromRunId() != null && !d.resumeFromRunId().isBlank()) {
			result.append("工作流已恢复运行：\n");
		}
		else {
			result.append("工作流已在后台启动：\n");
		}
		result.append("- run_id: ").append(runId).append("\n");
		result.append("- scriptPath: ")
			.append(resolvedScriptPath != null ? resolvedScriptPath : "（持久化失败）")
			.append("\n");
		if (workflowName != null) {
			result.append("- name: ").append(workflowName).append("\n");
		}
		result.append("\n完成时你将收到通知。可继续以相同 scriptPath 修改后重新调用 Workflow 迭代，"
				+ "或用 resumeFromRunId 恢复本次运行（已完成的 agent() 调用将从 journal 回放，不重跑）。");

		return ToolExecutionResult.success(new WorkflowOutput(runId, resolvedScriptPath),
				List.of(new ToolTextContent(result.toString())));
	}

	/**
	 * 按优先级 {@code scriptPath > script > name} 解析脚本来源。
	 */
	private ScriptSource resolveScriptSource(WorkflowDecision.ExecuteWorkflow d, Workspace workspace) {
		if (d.scriptPath() != null && !d.scriptPath().isBlank()) {
			try {
				Path safePath = workspace.resolveSafe(d.scriptPath());
				String content = Files.readString(safePath);
				log.info("[WORKFLOW] 从 scriptPath 读取脚本: {}", safePath);
				return new ScriptSource(content, safePath.toString(), null, null);
			}
			catch (SecurityException e) {
				return new ScriptSource(null, null, "scriptPath 路径越权，拒绝读取: " + d.scriptPath() + " — " + e.getMessage(),
						ToolResultCode.PERMISSION_DENIED);
			}
			catch (IllegalArgumentException e) {
				return new ScriptSource(null, null, "scriptPath 参数无效: " + e.getMessage(),
						ToolResultCode.EXECUTION_FAILED);
			}
			catch (IOException e) {
				return new ScriptSource(null, null,
						"无法读取 scriptPath 指向的脚本文件: " + d.scriptPath() + " — " + e.getMessage(),
						ToolResultCode.EXECUTION_FAILED);
			}
		}

		if (d.script() != null && !d.script().isBlank()) {
			log.info("[WORKFLOW] 使用传入的 script 字段，长度={}", d.script().length());
			return new ScriptSource(d.script(), null, null, null);
		}

		if (d.name() != null && !d.name().isBlank()) {
			String content = resolvePredefinedWorkflow(d.name(), workspace.cwd());
			if (content == null) {
				return new ScriptSource(null, null, "未找到预定义工作流: " + d.name() + "（已在全局和项目级 workflows 目录查找）",
						ToolResultCode.EXECUTION_FAILED);
			}
			log.info("[WORKFLOW] 从 name 解析预定义工作流: {}", d.name());
			return new ScriptSource(content, null, null, null);
		}

		return new ScriptSource(null, null, "必须提供 script、scriptPath 或 name 三者之一", ToolResultCode.EXECUTION_FAILED);
	}

	/**
	 * 从全局和项目级 workflows 目录查找预定义工作流脚本（项目级优先）。
	 */
	private String resolvePredefinedWorkflow(String name, Path cwd) {
		Path projectFile = WorkspaceLayout.resolvePredefinedWorkflowFile(WorkspaceLayout.projectWorkflowsDir(cwd),
				name);
		Path globalFile = WorkspaceLayout.resolvePredefinedWorkflowFile(WorkspaceLayout.globalWorkflowsDir(), name);
		Path resolved = Files.exists(projectFile) ? projectFile : (Files.exists(globalFile) ? globalFile : null);
		if (resolved == null) {
			return null;
		}
		try {
			return Files.readString(resolved);
		}
		catch (IOException e) {
			log.warn("[WORKFLOW] 读取预定义工作流失败: {}", resolved, e);
			return null;
		}
	}

	/**
	 * 脚本来源解析结果。
	 *
	 * @param content 脚本内容（解析成功时非空）
	 * @param resolvedPath 已解析的脚本文件路径（scriptPath 模式非空，script/name 模式为 null）
	 * @param error 错误信息（解析失败时非空）
	 * @param errorCode 错误码（解析失败时非 null）
	 */
	private record ScriptSource(String content, String resolvedPath, String error, ToolResultCode errorCode) {

	}

}