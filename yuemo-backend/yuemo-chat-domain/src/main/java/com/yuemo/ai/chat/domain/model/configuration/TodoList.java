package com.yuemo.ai.chat.domain.model.configuration;

import java.util.List;
import java.util.Objects;

import com.yuemo.ai.chat.domain.enums.TodoStatus;

/**
 * Todo 任务清单值对象（聚合一组 {@link TodoItem}）。
 * <p>
 * 封装任务列表的业务规则，对齐 Claude Code / opencode 的 TodoWrite 工具设计：
 * <ul>
 * <li>数量上限由调用方传入（运行时从 {@code chat.todo.maxItems} 配置读取）</li>
 * <li>同时只能有一个 {@link TodoStatus#IN_PROGRESS} 任务（强制 LLM 一次只专注一件事，避免虚假进度）</li>
 * </ul>
 * </p>
 *
 * <p>
 * <b>覆盖式更新语义</b>：LLM 每次调用 TodoWrite 工具时传入完整任务列表替换旧列表， 由本值对象统一校验合法性。
 * </p>
 *
 * @param items 任务列表（不可变）
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["validate(maxItems)"] --> B{"items.size() > maxItems?"}
 *     B -->|是| C["抛 IllegalArgumentException: 数量超限"]
 *     B -->|否| D["统计 IN_PROGRESS 数量"]
 *     D --> E{"inProgressCount > 1?"}
 *     E -->|是| F["抛 IllegalArgumentException: 多个 IN_PROGRESS"]
 *     E -->|否| G["校验通过"]
 * ```
 * @formatter:on
 */
public record TodoList(List<TodoItem> items) {

	/** todo 列表最大数量（与 description.md / inputschema.json maxItems 保持一致） */
	public static final int MAX_TODOS = 20;

	public TodoList {
		Objects.requireNonNull(items, "items 不能为 null");
		items = List.copyOf(items);
	}

	/**
	 * 校验业务规则：数量上限 + IN_PROGRESS 唯一性。
	 * <p>
	 * 调用时机：覆盖式写入持久化前。违反规则时抛出 {@link IllegalArgumentException}，
	 * 由调用方（TodoWriteTool）捕获并返回错误字符串给 LLM。
	 * </p>
	 * @param maxItems todo 列表最大数量上限（运行时从配置读取，由 BusinessConfigHolder 保证非 null）
	 * @throws IllegalArgumentException todo 数量超过上限或同时存在多个 IN_PROGRESS 任务时抛出
	 */
	public void validate(int maxItems) {
		if (items.size() > maxItems) {
			throw new IllegalArgumentException("todo 数量超过上限 " + maxItems + "，当前: " + items.size());
		}
		long inProgressCount = items.stream().filter(t -> t.status() == TodoStatus.IN_PROGRESS).count();
		if (inProgressCount > 1) {
			throw new IllegalArgumentException(
					"同时只能有一个 in_progress 任务，当前有 " + inProgressCount + " 个。请先把多余的任务标记为 pending 或 completed。");
		}
	}

	/**
	 * 静态校验入口（构造临时聚合根后委托 {@link #validate(int)}）。
	 * <p>
	 * 供仅需校验、不需持有 TodoList 实例的调用方使用（如 TodoWriteTool 仅校验语义）， 避免调用方为校验而构造聚合根的语义不清写法。
	 * </p>
	 * @param todos 待校验的任务列表
	 * @param maxItems todo 列表最大数量上限（运行时从配置读取，由 BusinessConfigHolder 保证非 null）
	 * @throws IllegalArgumentException todo 数量超过上限或同时存在多个 IN_PROGRESS 任务时抛出
	 */
	public static void validate(List<TodoItem> todos, int maxItems) {
		new TodoList(todos).validate(maxItems);
	}

}
