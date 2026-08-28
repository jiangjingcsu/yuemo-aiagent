package com.yuemo.ai.chat.domain.model.capability.tool.todoread;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * TodoRead 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 *
 * <p>
 * 封装 TodoRead 的领域决策规则：workspace 注入检查。 校验通过后返回
 * {@link TodoReadDecision.ReadTodos}，真正的文件读取 IO 由 infrastructure 层的
 * {@code TodoReadToolExecutor} 经
 * {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks#onReadTodos()} 回调 application 层执行。
 * </p>
 *
 * <p>
 * <b>不参与 pattern 匹配</b>：无文件路径/命令参数，按工具名 permission 匹配即可（继承
 * {@link ToolPolicy#extractPermissionInput} 默认实现返回 null）。
 * </p>
 *
 * <p>
 * <b>领域 ID 隔离</b>：sessionId 不再由 ToolContext 透传—— 由 application 层 callbacks 实现自查
 * Session 聚合根，对齐 "Spring AI 只管 LLM 产生数据 + 回调通知领域"的隔离原则。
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
 *     B -- 是 --> D["ReadTodos()"]
 * ```
 * @formatter:on
 */
public class TodoReadToolPolicy implements ToolPolicy<TodoReadInput, TodoReadDecision> {

	/**
	 * 领域决策：workspace 检查。
	 * <p>
	 * 不做任何 IO 操作。todos 文件按 session 隔离，由 application 层 callbacks 实现自查 sessionId 定位文件。
	 * </p>
	 * @param tool 工具聚合根（当前 TodoRead 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link TodoReadDecision.ReadTodos}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<TodoReadInput> req) {
		// 1. workspace 注入检查（todos 文件按 workspace 定位项目目录）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}

		// sessionId 不再由 ToolContext 透传——application 层 callbacks.onReadTodos 实现自查
		// session
		return new TodoReadDecision.ReadTodos();
	}

}
