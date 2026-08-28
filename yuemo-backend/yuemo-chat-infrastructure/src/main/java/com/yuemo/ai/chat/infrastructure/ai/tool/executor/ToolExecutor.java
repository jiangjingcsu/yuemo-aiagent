package com.yuemo.ai.chat.infrastructure.ai.tool.executor;

import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutput;

/**
 * 工具执行器接口（infrastructure 层，负责 IO 执行）。
 * <p>
 * 与 domain 层的 {@link com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy} 配对：
 * Policy 做「决策」（纯领域逻辑），ToolExecutor 做「执行」（IO 操作）。 两者通过 {@link Decision} 解耦——Policy 返回
 * Decision，Executor 消费 Decision。
 * </p>
 *
 * <p>
 * <b>泛型设计</b>：{@code ToolExecutor<D extends Decision>} 将执行器与特定 Decision 类型绑定，
 * {@link #execute} 接收强类型 {@code D}，使 {@code switch} 能在 sealed Decision 子类型上获得编译期穷尽检查。
 * </p>
 *
 * <p>
 * <b>注册配对</b>：每个 {@code ToolExecutor} 实现类与一个 {@code Tool} 聚合根配对注册 （通过
 * {@link #supportType()} 返回的 {@link ToolType} 关联），由 {@code YuemoToolRegistryImpl} 按
 * {@code ToolType} 构造适配器时传入。
 * </p>
 *
 * @param <D> 工具决策类型
 */
public interface ToolExecutor<D extends Decision> {

	/**
	 * 执行器支持的工具类型（路由键，与对应 {@code Tool.type()} 一致）。
	 * <p>
	 * 用于注册时按 {@link ToolType} 与 Tool 聚合根配对。 类型安全优于字符串匹配（旧 {@code toolName()} 方案）。
	 * </p>
	 * @return 工具类型
	 */
	ToolType supportType();

	/**
	 * 执行工具决策（IO 操作）。
	 * <p>
	 * 根据 {@link Decision} 的具体类型分发执行（如 {@code switch(decision)}），返回
	 * {@link ToolExecutionResult}。 执行器负责：文件读写、命令执行、网络请求等 IO 操作，以及 IO 错误处理（文件不存在、IO 异常等）。
	 * </p>
	 * <p>
	 * <b>返回值</b>：{@link ToolExecutionResult} 同时携带「给 LLM 的文本」与「给前端的结构化数据」。 错误兜底分支可使用
	 * {@link ToolExecutionResult#text(String)} 仅返回文本； 成功路径使用
	 * {@link ToolExecutionResult#of(String, ToolOutput)}。
	 * </p>
	 * @param decision 领域决策（携带执行参数）
	 * @param ctx 执行上下文（携带配置端口等）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	ToolExecutionResult execute(D decision, ToolExecutionContext ctx);

	/**
	 * 令牌点亮时被调用的取消清理钩子（可选覆写，默认 no-op）。
	 * <p>
	 * 由 {@code DomainToolCallbackAdapter#call} 在令牌 whenComplete 上统一注册——每个内置工具执行前
	 * 自动挂接，执行器无需在自身内部各自手写 {@code cancellation.whenComplete(...)}。不同工具按自身 语义覆写：bash
	 * 覆写杀子进程（见 {@code AbstractShellExecutor}），其他工具默认空操作（如 edit 无挂起副作用、子代理由外层
	 * cancelSubtree 处理）。 MCP 工具不经过此契约（独立路径）。
	 * </p>
	 * <p>
	 * 覆盖时间语义：令牌点亮发生在 dispose 之后、execute 之后或 execute 运行中均合法——按工具副作用 生命周期决定清理方式。按 Reactor
	 * cancel 语义，此时订阅已断开，onCancel 只负责副作用清理，返回值 无消费方。
	 * </p>
	 * @param ctx 本次执行上下文（含取消令牌、request、配置端口等；可据此区分 toolUseId）
	 */
	default void onCancel(ToolExecutionContext ctx) {
		// no-op: 默认无需取消清理（如 read/edit/web 等瞬时工具）
	}

}
