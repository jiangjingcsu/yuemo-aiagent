package com.yuemo.ai.chat.domain.model.capability.tool;

import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * 工具调用请求（强类型，替代 Spring AI 的 {@code Map<String, Object>} ToolContext）。
 * <p>
 * 由适配器层 {@code DomainToolCallbackAdapter} 从 Spring AI 的 {@code ToolContext} 中提取状态构造， 传入
 * {@link ToolPolicy#decide(Tool, ToolCallRequest)} 供领域层做决策。领域层不再接触 {@code Map} 或字符串键，
 * 消除类型不安全与硬编码键名。
 * </p>
 *
 * <p>
 * <b>字段说明</b>：
 * </p>
 * <ul>
 * <li>{@code input}：反序列化后的强类型输入参数（如 FileReadInput），由适配器用 Jackson 反序列化 inputJson 得到</li>
 * <li>{@code inputJson}：原始输入 JSON 字符串（事件上报与日志用）</li>
 * <li>{@code toolUseId}：LLM 返回的 tool_call.id，必须原样回传给 LLM 保证配对</li>
 * <li>{@code workspace}：工作区聚合根，提供路径解析边界（{@link Workspace#resolvePath(String)}）；自检场景可能为
 * null</li>
 * <li>{@code permissionMode}：会话级权限模式（DEFAULT/PLAN/ACCEPT_EDITS/BYPASS_PERMISSIONS）</li>
 * <li>{@code subagentDepth}：子 Agent 递归深度（主会话为 0，每嵌套一层 +1）</li>
 * </ul>
 *
 * <p>
 * <b>领域 ID 隔离</b>：sessionId/turnId/stepId/rootTurnId 等领域 ID 不再透传到本类， 由
 * {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks} 实现内聚 Session 聚合根自查。 对齐
 * "Spring AI 只管 LLM 产生数据 + 回调通知领域"的隔离原则——toolcontext/advisor 不接触领域 ID。
 * </p>
 *
 * <p>
 * <b>路径安全职责分离</b>：路径安全检查（cwd 子树越权校验）由外层 {@code ParallelToolCallingManager} 在
 * callback.call 前完成（调 {@link Workspace#resolvePath(String)} +
 * {@link Workspace#checkPathSafety(Path)}）， 内层 {@code ToolPolicy.decide} 只调
 * {@link Workspace#resolvePath(String)} 做路径解析（不做安全检查）。 原来的 {@code pathSafetyBypass}
 * 字段已删除——内外层不再需要 bypass 标志协调重复检查。
 * </p>
 *
 * @param <T> 工具输入参数类型
 * @param input 反序列化后的强类型输入参数
 * @param inputJson 原始输入 JSON 字符串
 * @param toolUseId LLM tool_call.id
 * @param workspace 工作区聚合根（可 null）
 * @param permissionMode 会话级权限模式（可 null，适配器兜底处理）
 * @param subagentDepth 子 Agent 递归深度
 */
public record ToolCallRequest<T extends ToolInput>(T input, String inputJson, String toolUseId, Workspace workspace,
		PermissionMode permissionMode, int subagentDepth) {

	/**
	 * Compact 构造器：校验必填字段。
	 * <p>
	 * input 与 toolUseId 为必填（工具无法在无输入或无配对 ID 下执行）。 workspace/permissionMode 允许
	 * null（自检或特定场景未注入）。
	 * </p>
	 * @throws IllegalArgumentException input 或 toolUseId 为 null/空白时抛出
	 */
	public ToolCallRequest {
		if (input == null) {
			throw new IllegalArgumentException("工具输入参数 input 不能为 null");
		}
		if (toolUseId == null || toolUseId.isBlank()) {
			throw new IllegalArgumentException("toolUseId 不能为 null 或空白");
		}
	}

}
