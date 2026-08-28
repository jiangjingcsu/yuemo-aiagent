package com.yuemo.ai.chat.domain.port.workflow;

import java.util.List;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowLaunchRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowLaunchResult;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunSnapshot;

/**
 * 工作流编排端口（application 层实现）。
 * <p>
 * 工具执行器（infra）经本端口提交后台运行，不直接依赖 application 实现 （对齐「infra 仅实现端口、不参与编排」规范）。
 * </p>
 */
public interface WorkflowOrchestratorPort {

	/**
	 * 启动工作流（后台执行，立即返回 runId）。
	 * @param request 启动请求
	 * @return 运行 ID
	 */
	WorkflowLaunchResult launch(WorkflowLaunchRequest request);

	/** 取消指定运行（协作式；脚本在下一个 agent() 检查点感知取消 → killed）。 */
	void kill(String runId);

	/** 列出全部运行快照（含历史终态，按更新时间倒序）。 */
	List<WorkflowRunSnapshot> list();

	/** 查询单个运行快照。 */
	WorkflowRunSnapshot get(String runId);

	/** 订阅快照变更（供前端/通知）。 */
	default Runnable subscribe(Runnable listener) {
		return () -> {
		};
	}

	/** 进程退出/配置卸载时终止所有运行中的 workflow（幂等）。 */
	void shutdown();

}