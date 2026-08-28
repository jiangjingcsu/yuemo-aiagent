package com.yuemo.ai.chat.domain.model.capability.tool.todowrite;

import java.util.List;
import java.util.Objects;

import com.yuemo.ai.chat.domain.enums.TodoStatus;
import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;
import com.yuemo.ai.chat.domain.model.configuration.TodoItem;

/**
 * TodoWrite 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 TodoWrite 的领域决策规则：workspace 注入检查、todos 非空检查、null 元素检查、 IN_PROGRESS 唯一性校验（纯逻辑）。
 * 返回 {@link TodoWriteDecision.UpdateTodos}（携带任务列表）或 {@link Reject}（携带拒绝原因）。 真正的持久化 IO 由
 * infrastructure 层的 {@code TodoWriteToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>不做 maxItems 数量上限校验</b>：maxItems 需运行时从 {@code BusinessConfigPort} 读取配置（非纯逻辑）， 由
 * {@code TodoWriteToolExecutor} 在执行阶段调用 {@code TodoList.validate(todos, maxItems)} 完成。 本策略仅做不依赖外部配置的纯逻辑校验。
 * </p>
 *
 * <p>
 * <b>不参与 pattern 匹配</b>：任务清单非文件路径/命令，按工具名 permission 匹配即可（继承
 * {@link ToolPolicy#extractPermissionInput} 默认实现返回 null）。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"workspace != null?"}
 *     B -- 否 --> R1["Reject(缺少工作区上下文)"]
 *     B -- 是 --> C{"todos != null?"}
 *     C -- 否 --> R2["Reject(todos 不能为 null)"]
 *     C -- 是 --> D{"含 null 元素?"}
 *     D -- 是 --> R3["Reject(含 null 元素)"]
 *     D -- 否 --> E{"IN_PROGRESS 计数 > 1?"}
 *     E -- 是 --> R4["Reject(多个 IN_PROGRESS)"]
 *     E -- 否 --> F["UpdateTodos(todos)"]
 * ```
 * @formatter:on
 */
public class TodoWriteToolPolicy implements ToolPolicy<TodoWriteInput, TodoWriteDecision> {

	/**
	 * 领域决策：workspace 检查 + todos 非空检查 + null 元素检查 + IN_PROGRESS 唯一性校验。
	 * <p>
	 * 不做任何 IO 操作（不读配置、不持久化）。maxItems 数量上限校验由 executor 在执行阶段完成。
	 * </p>
	 * @param tool 工具聚合根（当前 TodoWrite 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link TodoWriteDecision.UpdateTodos}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<TodoWriteInput> req) {
		TodoWriteInput in = req.input();

		// 1. workspace 注入检查（自检场景可能未注入）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}

		// 2. todos 非空检查
		if (in.todos() == null) {
			return new Reject("错误: todos 不能为 null");
		}

		// 3. null 元素预检查（避免 List.copyOf 抛 NPE）
		if (in.todos().stream().anyMatch(Objects::isNull)) {
			return new Reject("错误: todos 列表不能含 null 元素");
		}

		// 4. IN_PROGRESS 唯一性校验（纯逻辑，不依赖外部配置）
		// 强制 LLM 一次只专注一件事，避免"同时在做 5 件事实际一件没做完"的虚假进度
		long inProgressCount = in.todos().stream().filter(t -> t.status() == TodoStatus.IN_PROGRESS).count();
		if (inProgressCount > 1) {
			return new Reject(
					"错误: 同时只能有一个 in_progress 任务，当前有 " + inProgressCount + " 个。请先把多余的任务标记为 pending 或 completed。");
		}

		// 5. 字段合法性校验：TodoItem 构造器已校验 content 非空 + status 非 null， 到达此处说明字段已合法
		List<TodoItem> todos = List.copyOf(in.todos());
		return new TodoWriteDecision.UpdateTodos(todos);
	}

}
