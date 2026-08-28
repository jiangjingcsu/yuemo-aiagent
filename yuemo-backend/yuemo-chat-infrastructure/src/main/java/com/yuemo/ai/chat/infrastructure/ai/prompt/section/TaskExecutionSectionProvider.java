package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import org.springframework.stereotype.Component;

/**
 * 执行任务段拼装器（TASK_EXECUTION）。
 * <p>
 * 全场景产出（主/子 Agent 均生效）。子 Agent 场景无需裁剪：TodoWrite/TodoRead 已在
 * {@code InvokeAgentToolExecutor} 放开（todo 存储按 session 隔离，子 Agent 拥有自己的清单，不会污染主会话面板），
 * 本段强推的 TodoWrite 任务拆解工作流对子 Agent 同样适用。
 * </p>
 * <p>
 * 从 classpath 资源 {@code prompts/task-execution.md} 加载任务执行原则（TodoWrite 任务拆解工作流 + 收尾纪律；
 * 编码前思考/目标驱动执行已由项目 rules 覆盖，不在此重复），启动时一次性加载缓存。
 * </p>
 * <p>
 * 排在 {@link SectionOrders#TASK_EXECUTION}（紧随 CODE_STYLE 之后），从"如何拆解任务"过渡到
 * "如何执行任务"并涵盖收尾纪律，确保执行原则紧接规划原则，形成完整的任务处理闭环。
 * </p>
 */
@Component
public class TaskExecutionSectionProvider extends AbstractClasspathPromptSectionProvider {

	public TaskExecutionSectionProvider() {
		super(SystemSectionKey.TASK_EXECUTION, "prompts/task-execution.md");
	}

}