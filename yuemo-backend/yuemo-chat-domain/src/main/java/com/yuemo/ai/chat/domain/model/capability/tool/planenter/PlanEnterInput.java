package com.yuemo.ai.chat.domain.model.capability.tool.planenter;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * PlanEnter 工具输入参数（无参数）。
 * <p>
 * 对齐 opencode PlanEnter 协议：coder agent 调用本工具申请切换到 plan agent，进入规划状态。 工具无业务参数，仅通过
 * {@link ToolCallRequest} 携带的 sessionId/workspace 驱动执行。
 * </p>
 */
public record PlanEnterInput() implements ToolInput {

}
