package com.yuemo.ai.chat.infrastructure.ai.tool.executor.todoread;

import java.util.List;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.todoread.TodoReadDecision;
import com.yuemo.ai.chat.domain.model.configuration.TodoItem;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.TodoOutput;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;

import lombok.extern.slf4j.Slf4j;

/**
 * TodoRead 工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link TodoReadDecision.ReadTodos}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.todoread.TodoReadToolPolicy}
 * 决策产生），执行：通过 {@code ctx.callbacks().onReadTodos()} 回调 application 层（读取持久化的任务清单）→ 返回
 * {@link TodoOutput} 结构化结果（前端 TodoPanel 渲染） + 渲染文本给 LLM。
 * </p>
 *
 * <p>
 * 典型场景：上下文压缩后 LLM 丢失了任务状态，调用本工具恢复对任务进度的认知。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做回调委托与结果格式化，不接触任何领域 ID（sessionId）。 对齐 "Spring AI 只管 LLM 产生数据 +
 * 回调通知领域"的隔离原则——所有领域 ID 由 application 层 {@code OrchestratorStreamCallbacks} 从 session 聚合根自查。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(ReadTodos, ctx)"] --> B["ctx.callbacks().onReadTodos()"]
 *     B --> C["返回 ToolExecutionResult(TodoOutput, 渲染文本)"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class TodoReadToolExecutor implements ToolExecutor<TodoReadDecision> {

	@Override
	public ToolType supportType() {
		return ToolType.TODO_READ;
	}

	/**
	 * 执行任务清单读取决策（回调委托）。
	 * @param decision 领域决策（ReadTodos，无字段）
	 * @param ctx 执行上下文（携带 callbacks）
	 * @return 执行结果（structured=TodoOutput 给前端，content=渲染文本给 LLM）
	 */
	@Override
	public ToolExecutionResult execute(TodoReadDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case TodoReadDecision.ReadTodos d -> readTodos(ctx);
		};
	}

	/**
	 * 回调 application 层读取任务清单并格式化。
	 * <p>
	 * application 层 {@code onReadTodos} 实现内部已 catch 异常并返回空列表，本方法无需再 catch。
	 * 空列表视为无任务，按"清单为空"格式化。
	 * </p>
	 * @param ctx 执行上下文
	 * @return 执行结果（成功路径附带 TodoOutput 结构化数据，错误兜底仅文本）
	 */
	private ToolExecutionResult readTodos(ToolExecutionContext ctx) {
		try {
			List<TodoItem> todos = ctx.callbacks().onReadTodos();
			log.info("[TODO-READ] count={}", todos.size());
			return ToolExecutionResult.success(new TodoOutput(todos), List.of(new ToolTextContent(renderTodos(todos))));
		}
		catch (Exception e) {
			log.error("[TODO-READ] 读取回调异常", e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "任务清单读取失败 - " + e.getMessage());
		}
	}

	/**
	 * 渲染任务清单为文本返回给 LLM。
	 * <p>
	 * ponytail: 与 TodoWriteToolExecutor.renderTodos 逻辑一致--两处都是「把 TodoItem 列表格式化为 LLM
	 * 可读文本」。 场景不同（写入后回显 vs 读取后回显），渲染格式应保持一致让 LLM 感知统一的任务视图。 提取为公共工具类需新建文件且仅 2 处调用， 暂不抽象。
	 * </p>
	 */
	private String renderTodos(List<TodoItem> todos) {
		if (todos.isEmpty()) {
			return "当前任务清单为空。";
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
