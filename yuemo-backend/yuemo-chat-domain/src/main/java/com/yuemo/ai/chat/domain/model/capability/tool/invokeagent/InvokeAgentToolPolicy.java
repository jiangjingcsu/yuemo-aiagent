package com.yuemo.ai.chat.domain.model.capability.tool.invokeagent;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * InvokeAgent 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 InvokeAgent 的领域决策规则：workspace 注入检查、prompt 非空检查、递归深度上限检查（防无限递归）、
 * subagent_type 省略回退到 "general"。返回 {@link InvokeAgentDecision}（携带执行参数）或 {@link Reject}（携带拒绝原因）。
 * </p>
 *
 * <p>
 * <b>不做 IO</b>：Agent 查找（依赖 AgentRegistry）、子 Agent 执行（依赖 callbacks.onInvokeSubagent）都是 IO，放 executor。
 * Policy 仅做纯领域校验。
 * </p>
 *
 * <p>
 * <b>递归深度兜底</b>：本 Policy 用硬编码 {@link #MAX_SUBAGENT_DEPTH} 作为绝对上限（防无限递归的最后防线）。
 * 实际生效值由 {@code InvokeAgentToolExecutor} 从 {@code ToolConfigPort.Subagent.maxDepth()} 读取并做精确控制
 * （支持运行时 PATCH 热更新）。两层检查形成纵深防御：executor 用配置值（默认 1）做实际控制， Policy 用硬编码值
 * （10）在配置异常（如 maxDepth=1000）时兜底。
 * </p>
 *
 * <p>
 * <b>不参与 pattern 匹配</b>：按工具名 permission 匹配即可（继承
 * {@link ToolPolicy#extractPermissionInput} 默认实现返回 null）。
 * </p>
 *
 * <p>
 * <b>领域 ID 隔离</b>：sessionId/parentSessionId/parentTurnId 等领域 ID 不再透传到 decision， 由 application 层
 * {@code OrchestratorStreamCallbacks.onInvokeSubagent} 实现内聚 Session 聚合根自查。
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
 *     B -- 是 --> D{"prompt 非空?"}
 *     D -- 否 --> R3["Reject(prompt 不能为空)"]
 *     D -- 是 --> E{"subagentDepth < MAX?"}
 *     E -- 否 --> R4["Reject(递归深度超限)"]
 *     E -- 是 --> F["subagentType 回退 general"]
 *     F --> G["InvokeSubagent(...)"]
 * ```
 * @formatter:on
 */
public class InvokeAgentToolPolicy implements ToolPolicy<InvokeAgentInput, InvokeAgentDecision> {

	/**
	 * 子 Agent 递归深度绝对上限（防无限递归的兜底防线）。
	 * <p>
	 * ponytail: 硬编码 10 作为绝对上限，覆盖所有合理配置场景。实际生效值由 executor 从
	 * {@code ToolConfigPort.Subagent.maxDepth()} 读取（默认 1）。两层检查形成纵深防御： executor 先用配置值拒绝（默认
	 * depth>=1 即拒），Policy 仅在配置异常（maxDepth>10）时兜底。 天花板：若未来需要支持超过 10 层嵌套（极不推荐，会耗尽
	 * boundedElastic 线程 + LLM 流式连接）， 提升此常量即可。
	 * </p>
	 */
	private static final int MAX_SUBAGENT_DEPTH = 10;

	/** subagent_type 省略时回退的默认子 Agent 名（对齐 description.md 契约：省略时回退到 general） */
	private static final String DEFAULT_SUBAGENT_TYPE = "general";

	/**
	 * 领域决策：workspace/prompt 校验 + 递归深度兜底检查 + subagent_type 回退。
	 * <p>
	 * 不做任何 IO 操作（不查 AgentRegistry、不执行子 Agent）。Agent 存在性与执行由 executor 处理。
	 * </p>
	 * @param tool 工具聚合根（当前 InvokeAgent 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link InvokeAgentDecision}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<InvokeAgentInput> req) {
		InvokeAgentInput in = req.input();

		// 1. workspace 注入检查（executor 调 agentRegistry.findByName(name, workspace) 需要
		// workspace）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}

		// 2. prompt 非空检查（record compact 构造器已校验，防御性二次检查应对 JSON 反序列化绕过场景）
		if (in.prompt() == null || in.prompt().isBlank()) {
			return new Reject("错误: prompt 不能为空");
		}

		// 3. 递归深度兜底检查（防无限递归；实际生效值由 executor 从 toolConfigPort 读取）
		int currentDepth = req.subagentDepth();
		if (currentDepth >= MAX_SUBAGENT_DEPTH) {
			return new Reject("错误: 子 Agent 递归深度超限（绝对上限 " + MAX_SUBAGENT_DEPTH + " 层），当前 depth=" + currentDepth);
		}

		// 4. subagent_type 省略回退到 general（对齐 description.md 契约）
		String subagentType = (in.subagent_type() == null || in.subagent_type().isBlank()) ? DEFAULT_SUBAGENT_TYPE
				: in.subagent_type();

		// 5. 构造 InvokeSubagent（depth = currentDepth + 1，子 Agent 的递归深度）
		// parentSessionId/parentTurnId/rootTurnId 等领域 ID 不再透传——由 application 层 callbacks
		// 内聚查询
		int childDepth = currentDepth + 1;
		return new InvokeAgentDecision.InvokeSubagent(subagentType, in.description(), in.prompt(), childDepth);
	}

}
