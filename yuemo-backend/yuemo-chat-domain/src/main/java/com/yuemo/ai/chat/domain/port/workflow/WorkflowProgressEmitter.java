package com.yuemo.ai.chat.domain.port.workflow;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowProgressEvent;

/**
 * 工作流进度事件出口（引擎 emit → 宿主消费）。
 * <p>
 * 引擎对消费方无感：宿主可把事件转为 SessionEvent（SSE）、状态快照或埋点。
 * </p>
 */
@FunctionalInterface
public interface WorkflowProgressEmitter {

	/** 输出一条进度事件（实现须为线程安全——agent 任务可能在多线程完成） */
	void emit(WorkflowProgressEvent event);

}