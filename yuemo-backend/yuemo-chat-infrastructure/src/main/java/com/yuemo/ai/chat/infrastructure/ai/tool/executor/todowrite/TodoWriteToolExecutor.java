package com.yuemo.ai.chat.infrastructure.ai.tool.executor.todowrite;

import java.util.List;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.todowrite.TodoWriteDecision;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.Todo;
import com.yuemo.ai.chat.domain.model.configuration.TodoItem;
import com.yuemo.ai.chat.domain.model.configuration.TodoList;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.TodoOutput;

import lombok.extern.slf4j.Slf4j;

/**
 * TodoWrite 工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link TodoWriteDecision.UpdateTodos}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.todowrite.TodoWriteToolPolicy}
 * 决策产生），执行：maxItems 数量上限校验（读配置）→ 通过 {@code ctx.callbacks().onWriteTodos(todos)} 回调
 * application 层持久化 → 推送结构化结果到前端 → 返回渲染文本给 LLM。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做配置读取、回调委托与结果格式化，不接触任何领域 ID（sessionId）。 对齐
 * "Spring AI 只管 LLM 产生数据 + 回调通知领域"的隔离原则——所有领域 ID 由 application 层 {@code OrchestratorStreamCallbacks}
 * 从 session 聚合根自查。 maxItems 校验依赖运行时配置，无法放入无依赖的 Policy，故由本执行器承担。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(UpdateTodos, ctx)"] --> B["读取 maxItems 配置"]
 *     B --> C["TodoList.validate(todos, maxItems)"]
 *     C --> D{"校验通过?"}
 *     D -- 否 --> E["返回错误"]
 *     D -- 是 --> F["ctx.callbacks().onWriteTodos(todos)"]
 *     F --> G["返回 ToolExecutionResult(text, TodoOutput)"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class TodoWriteToolExecutor implements ToolExecutor<TodoWriteDecision> {

	/**
	 * 业务配置端口：用于读取 todo 列表运行时上限（chat.todo.maxItems）。
	 * <p>
	 * chat.todo 段由 BusinessConfigHolder 启动时快速失败保证非 null。
	 * </p>
	 */
	private final BusinessConfigPort businessConfigPort;

	/**
	 * 构造器，注入 BusinessConfigPort。
	 * @param businessConfigPort 业务配置端口（读取 todo maxItems 上限）
	 */
	public TodoWriteToolExecutor(BusinessConfigPort businessConfigPort) {
		this.businessConfigPort = businessConfigPort;
	}

	@Override
	public ToolType supportType() {
		return ToolType.TODO_WRITE;
	}

	/**
	 * 执行任务清单覆盖式更新决策（校验 + 回调委托）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link TodoWriteDecision} 的 sealed 子类型，编译期保证覆盖所有情况。
	 * </p>
	 * @param decision 领域决策（携带 todos）
	 * @param ctx 执行上下文（携带 callbacks）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(TodoWriteDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case TodoWriteDecision.UpdateTodos d -> persistTodos(d, ctx);
		};
	}

	/**
	 * 持久化任务清单：maxItems 校验 → callbacks 委托 → 返回 ToolExecutionResult。
	 * <p>
	 * application 层 {@code onWriteTodos} 实现内部将异常包装为 RuntimeException 抛出让本方法走 failure 路径。
	 * </p>
	 * @param d 覆盖式更新决策
	 * @param ctx 执行上下文
	 * @return 执行结果（成功路径附带 TodoOutput 结构化数据，错误兜底仅文本）
	 */
	private ToolExecutionResult persistTodos(TodoWriteDecision.UpdateTodos d, ToolExecutionContext ctx) {
		List<TodoItem> todos = d.todos();

		// maxItems 数量上限校验：依赖运行时配置，由执行器承担（Policy 无法读配置）
		// BusinessConfigHolder 启动时快速失败保证 chat.todo 段非 null
		try {
			Todo todoConfig = businessConfigPort.current().chat().todo();
			TodoList.validate(todos, todoConfig.maxItems());
		}
		catch (IllegalArgumentException e) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, e.getMessage());
		}

		try {
			ctx.callbacks().onWriteTodos(todos);
			log.info("[TODO-WRITE] count={}", todos.size());
			return ToolExecutionResult.success(new TodoOutput(todos), List.of(new ToolTextContent(renderTodos(todos))));
		}
		catch (RuntimeException e) {
			// application 层包装的保存失败（含原始 cause）
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, e.getMessage());
		}
		catch (Exception e) {
			log.error("[TODO-WRITE] 持久化失败", e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "任务清单保存失败 - " + e.getMessage());
		}
	}

	/**
	 * 渲染任务清单为文本返回给 LLM。
	 */
	private String renderTodos(List<TodoItem> todos) {
		if (todos.isEmpty()) {
			return "任务清单已清空。";
		}
		StringBuilder sb = new StringBuilder("当前任务清单：\n");
		for (int i = 0; i < todos.size(); i++) {
			TodoItem todo = todos.get(i);
			sb.append(String.format("%d. %s %s", i + 1, todo.status().icon(), todo.content()));
			if (todo.priority() != null) {
				sb.append(" (").append(todo.priority().code()).append(")");
			}
			sb.append("\n");
		}
		return sb.toString();
	}

}
