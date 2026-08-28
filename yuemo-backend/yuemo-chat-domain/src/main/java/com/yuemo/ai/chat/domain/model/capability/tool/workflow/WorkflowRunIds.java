package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import java.util.UUID;

/**
 * 工作流运行 ID 生成器（runId 格式属领域契约，executor/编排器共用）。
 * <p>
 * 格式 {@code wf_} + 12 位小写十六进制，满足 {@code ^wf_[a-z0-9-]{6,}$}（对齐 {@link WorkflowToolPolicy}
 * 的 RUN_ID_PATTERN）。
 * </p>
 */
public final class WorkflowRunIds {

	private WorkflowRunIds() {
	}

	/**
	 * 生成运行 ID。
	 * <p>
	 * ponytail: UUID 去横线取前 12 位为纯小写十六进制。 12 位碰撞空间约 16^12 ≈ 2.8e14， 单进程内可视为无碰撞。
	 * </p>
	 */
	public static String generate() {
		return "wf_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

}