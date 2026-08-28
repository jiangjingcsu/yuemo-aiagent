package com.yuemo.ai.chat.domain.constants;

/**
 * toolContext 跨层协议常量
 *
 * <p>
 * 集中存放 toolContext map 中的 key 约定，供写入端（infra 层）与读取端（infra 层工具适配器）共享。这些 key 是 yuemo
 * 内部协议常量，不暴露给 yml 外部配置--外部用户改它没有任何意义， 反而会破坏写入端与读取端的约定。
 *
 * <p>
 * <b>历史</b>：6.0 早期，部分 key 曾定义在 {@code AbstractCodingTool} 工具基类中。DDD 工具迁移完成后，
 * {@code AbstractCodingTool} 已删除，所有 toolContext key 统一回归本类管理。
 * </p>
 *
 * <p>
 * <b>领域 ID 隔离</b>：6.0 阶段 5 改造后，sessionId/turnId/stepId/parentSessionId/rootTurnId 等领域 ID
 * <b>不再</b>经 ToolContext 透传——由 application 层
 * {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks} 实现内聚 Session
 * 聚合根自查（{@code session.currentTurnId()}/{@code currentStepId()}/{@code parentInfo()}）。
 * ToolContext 仅保留 LLM 调用与工具执行必需的标量、Workspace 与监听器实例。对齐 "Spring AI 只管 LLM 产生数据 + 回调通知领域"
 * 的隔离原则。
 * </p>
 *
 * <p>
 * <b>当前 key 清单</b>：
 * <ul>
 * <li>{@link #TOOL_CALL_ID_KEY} - toolContext 中当前 toolCallId 的 key（与 LLM tool_call.id
 * 配对）</li>
 * </ul>
 *
 * <p>
 * <b>写入/读取关系</b>：
 * <table>
 * <caption>toolContext key 的写入端与读取端对应关系</caption>
 * <tr>
 * <th>key</th>
 * <th>写入端</th>
 * <th>读取端</th>
 * </tr>
 * <tr>
 * <td>TOOL_CALL_ID_KEY</td>
 * <td>ParallelToolCallingManager</td>
 * <td>DomainToolCallbackAdapter</td>
 * </tr>
 * </table>
 *
 * <p>
 * <b>workspace / subagentDepth 不再经 ToolContext 透传</b>：6.0 阶段改造后，工作区聚合根与子 Agent 递归深度 由
 * application 层 {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks} 经
 * {@code currentWorkspace()}/{@code currentSubagentDepth()} 端口向工具执行侧提供，不再塞入 ToolContext
 * Map。
 * </p>
 */
public final class ToolContextKeys {

	/**
	 * toolContext 中当前 toolCallId 的 key（ParallelToolCallingManager 写入，
	 * DomainToolCallbackAdapter 读取，与 LLM tool_call.id 配对）。
	 *
	 * <p>
	 * 用于 DomainToolCallbackAdapter 构造 ToolCallRequest 时透传 LLM 原生 tool_call.id， 保证
	 * ToolStarted/ToolSuccess/ToolFailed 事件的 callId 与 LLM 返回的 tool_call.id 一致。
	 * </p>
	 */
	public static final String TOOL_CALL_ID_KEY = "toolCallId";

	private ToolContextKeys() {
		// 防止实例化
	}

}
