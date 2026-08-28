package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import java.util.List;

/**
 * 工作流脚本元信息（来自脚本顶部 {@code export const meta = {...}} 纯字面量）。
 * <p>
 * 对齐 Claude Code Workflow 协议的 meta 契约：{@code name} 与 {@code description} 必填，
 * {@code whenToUse} 与 {@code phases} 可选。该 record 是纯数据，由 infra 层的 GraalJS 求值字面量后构建（domain
 * 层零框架依赖，不解析 JS 字面量）。
 * </p>
 *
 * @param name 工作流名称（必填，展示/任务标识用）
 * @param description 工作流描述（必填，供 LLM 与面板展示）
 * @param whenToUse 适用场景提示（可选）
 * @param phases 声明的阶段列表（可选，面板可据此展示待办 phase）
 */
public record WorkflowMeta(String name, String description, String whenToUse, List<WorkflowMetaPhase> phases) {

	/**
	 * meta 中声明的单个阶段。
	 *
	 * @param title 阶段标题
	 * @param detail 阶段详情（可选）
	 */
	public record WorkflowMetaPhase(String title, String detail) {
	}

	/** 便捷构造：无 whenToUse 与 phases 时的最小 meta。 */
	public static WorkflowMeta minimal(String name, String description) {
		return new WorkflowMeta(name, description, null, null);
	}

}