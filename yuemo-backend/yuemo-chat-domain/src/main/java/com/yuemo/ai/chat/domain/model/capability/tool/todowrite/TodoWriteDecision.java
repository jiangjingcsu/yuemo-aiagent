package com.yuemo.ai.chat.domain.model.capability.tool.todowrite;

import java.util.List;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.configuration.TodoItem;

/**
 * TodoWrite 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link TodoWriteToolPolicy#decide} 在领域校验通过后返回，{@code TodoWriteToolExecutor} 通过
 * {@code switch} 穷尽匹配 {@link UpdateTodos} 子类型，执行持久化与前端推送。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：TodoWrite 决策类型固定单一（覆盖式更新），sealed 带来编译期穷尽检查，未来若新增增量更新语义可扩展 permits 列表。
 * </p>
 */
public sealed interface TodoWriteDecision extends Decision permits TodoWriteDecision.UpdateTodos {

	/**
	 * 覆盖式更新任务清单决策。
	 *
	 * @param todos 完整任务列表（已通过领域校验：非空、无 null 元素、IN_PROGRESS 唯一）
	 */
	record UpdateTodos(List<TodoItem> todos) implements TodoWriteDecision {

	}

}
