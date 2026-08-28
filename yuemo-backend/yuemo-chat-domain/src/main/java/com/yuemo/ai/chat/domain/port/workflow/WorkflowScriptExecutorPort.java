package com.yuemo.ai.chat.domain.port.workflow;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowExecutionRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunResult;

/**
 * 工作流脚本执行引擎端口（infrastructure 层实现）。
 * <p>
 * application 层（WorkflowOrchestrator）只依赖本端口编排后台运行，不感知具体引擎 （GraalJS 等实现）。执行阻塞直到脚本终结或失败。
 * </p>
 */
@FunctionalInterface
public interface WorkflowScriptExecutorPort {

	/**
	 * 执行一次工作流运行（阻塞直到脚本终结或失败）。
	 * @param request 运行请求
	 * @return 运行结果（completed / failed / killed）
	 */
	WorkflowRunResult execute(WorkflowExecutionRequest request);

}