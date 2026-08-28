package com.yuemo.ai.chat.domain.model.configuration;

import com.yuemo.ai.chat.domain.enums.TodoPriority;
import com.yuemo.ai.chat.domain.enums.TodoStatus;

/**
 * Todo 任务项值对象。
 * <p>
 * 对标 Claude Code / opencode 的 TodoWrite 工具数据结构。 每个任务项包含内容、状态和优先级，由 LLM 通过 TodoWrite 工具维护。
 * </p>
 *
 * <p>
 * <b>覆盖式更新</b>：LLM 每次调用 TodoWrite 工具时传入完整任务列表替换旧列表， 不是"把 #2 改成
 * completed"，而是"这是我现在的所有任务和状态"。 这种设计让 LLM 每次重新审视整体进度，不会产生状态漂移。
 * </p>
 *
 * @param content 任务内容描述（不可为空）
 * @param status 任务状态（pending/in_progress/completed/cancelled）
 * @param priority 任务优先级（可选，null 表示未设置）
 */
public record TodoItem(String content, TodoStatus status, TodoPriority priority) {

	/**
	 * 校验任务项合法性。
	 * @throws IllegalArgumentException content 为空或 status 为 null 时抛出
	 */
	public TodoItem {
		if (content == null || content.isBlank()) {
			throw new IllegalArgumentException("任务内容不能为空");
		}
		if (status == null) {
			throw new IllegalArgumentException("任务状态不能为 null");
		}
	}

}
