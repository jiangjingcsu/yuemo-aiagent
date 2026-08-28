package com.yuemo.ai.chat.infrastructure.ai.tool.executor.invokeagent;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.capability.tool.invokeagent.InvokeAgentDecision;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.executor.SubagentResult;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.InvokeAgentOutput;

import lombok.extern.slf4j.Slf4j;

/**
 * InvokeAgent 工具执行器（infrastructure 层，负责子 Agent 调度 IO）。
 * <p>
 * 消费 {@link InvokeAgentDecision}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.invokeagent.InvokeAgentToolPolicy}
 * 决策产生），通过 {@code switch} 穷尽匹配决策类型，执行子 Agent 查找、白名单构造、子 Agent 调度等 IO 操作。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（AgentRegistry 查找、ToolRegistry 取工具名），不含任何领域决策逻辑
 * （参数校验、prompt 非空、递归深度兜底已在 domain 层完成）。
 * </p>
 *
 * <p>
 * <b>子 Agent 调度委托</b>：本类不再直接持有 {@code AgentExecutor} 端口，改为经
 * {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks#onInvokeSubagent} 回调 application 层。 application 层
 * （{@code OrchestratorStreamCallbacks}）内聚 Session 聚合根，自查 parentSessionId/parentTurnId/rootTurnId/parentStepId
 * 等领域 ID 后调 {@code AgentExecutor.execute}。infra 层不接触任何领域 ID——对齐 "Spring AI 只管 LLM 产生数据 +
 * 回调通知领域"的隔离原则。
 * </p>
 *
 * <p>
 * <b>构造期循环依赖打断</b>：{@link ToolRegistry} 通过 {@code @Lazy} 注入代理打断循环
 * （本类 → ToolRegistry → ...）。{@link AgentRegistry} 无循环依赖，直接注入。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Exec as InvokeAgentToolExecutor
 *     participant Reg as AgentRegistry
 *     participant TR as ToolRegistry
 *     participant CB as StreamCallbacks
 *     participant App as OrchestratorStreamCallbacks
 *     Exec->>Reg: findByName(subagentType, workspace)
 *     alt Agent 存在
 *         Reg-->>Exec: AgentDefinition
 *         Exec->>TR: allToolNames() 构造白名单（排除 Agent 防递归）
 *         Exec->>CB: onInvokeSubagent(agent, prompt, toolWhitelist, depth)
 *         CB->>App: 内聚 Session 自查领域 ID 及会话状态
 *         App->>App: agentExecutor.execute(...)
 *         App-->>CB: SubagentResult(text, childSessionId)
 *         CB-->>Exec: SubagentResult
 *         Exec->>Exec: 返回 ToolExecutionResult(text, InvokeAgentOutput)
 *     else Agent 不存在
 *         Reg-->>Exec: empty
 *         Exec-->>Exec: 返回错误信息 + 可用列表
 *     end
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class InvokeAgentToolExecutor implements ToolExecutor<InvokeAgentDecision> {

	private final AgentRegistry agentRegistry;

	private final ToolRegistry toolRegistry;

	/**
	 * 构造执行器。
	 * <p>
	 * {@link ToolRegistry} 用 {@code @Lazy} 注入代理打断构造期循环依赖。仅在 {@link #execute} 被实际调用时才解析，
	 * 构造期不需要。
	 * </p>
	 * @param agentRegistry Agent 注册中心端口（查询可用子 Agent）
	 * @param toolRegistry 工具注册中心端口（取 allToolNames 构造子 Agent 白名单，延迟注入打断循环）
	 */
	public InvokeAgentToolExecutor(AgentRegistry agentRegistry, @Lazy ToolRegistry toolRegistry) {
		this.agentRegistry = agentRegistry;
		this.toolRegistry = toolRegistry;
	}

	@Override
	public ToolType supportType() {
		return ToolType.INVOKE_AGENT;
	}

	/**
	 * 执行子 Agent 调度决策（IO 操作）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link InvokeAgentDecision} 的 sealed 子类型，编译期保证覆盖所有情况。
	 * Decision 自携带 subagentType/prompt/depth 等领域参数；
	 * parentSessionId/parentTurnId/rootTurnId/parentStepId/permissionMode/mainModel 等领域
	 * ID 及会话状态 不再透传--由 application 层 {@code callbacks.onInvokeSubagent} 实现内聚 Session 自查。
	 * </p>
	 * @param decision 领域决策（携带子 Agent 调度所需参数）
	 * @param ctx 执行上下文（携带 callbacks/toolConfigPort 等）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(InvokeAgentDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case InvokeAgentDecision.InvokeSubagent d -> executeInvoke(d, ctx);
		};
	}

	/**
	 * 执行子 Agent 调度。
	 * <p>
	 * 经 {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks#onInvokeSubagent} 回调
	 * application 层， 由其内聚 Session 聚合根自查领域 ID 后调 {@code AgentExecutor.execute}。infra
	 * 层不接触任何领域 ID。
	 * </p>
	 * @param d 调用子 Agent 决策
	 * @param ctx 执行上下文
	 * @return 执行结果（成功路径附带 InvokeAgentOutput 结构化数据，错误兜底仅文本）
	 */
	private ToolExecutionResult executeInvoke(InvokeAgentDecision.InvokeSubagent d, ToolExecutionContext ctx) {
		Workspace workspace = ctx.request().workspace();
		try {
			// 1. 实际递归深度检查（从 toolConfigPort 读取生效上限，支持运行时 PATCH 热更新）
			// Policy 已用硬编码 10 做兜底，此处用配置值做精确控制
			int maxDepth = ctx.toolConfigPort().subagent().maxDepth();
			if (d.depth() > maxDepth) {
				return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
						"错误: 子 Agent 递归深度超限（最大 " + maxDepth + " 层），当前 depth=" + d.depth());
			}

			// 2. 查 AgentRegistry（带 workspace 以合并项目级 Agent）
			AgentDefinition agent = agentRegistry.findByName(d.subagentType(), workspace).orElse(null);
			if (agent == null) {
				return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
						"Agent '" + d.subagentType() + "' 不存在，可用: " + listAgentNames(workspace));
			}

			// 3. 构造子 Agent 工具白名单：默认排除 InvokeAgent 防递归（TodoWrite/TodoRead 不再剔除——
			// todo 存储按 (workspaceId, sessionId) 隔离，子 Agent 拥有自己的 session 清单，写自己的
			// todos.json，
			// 不会污染主会话面板；放开以对齐 claude-code `context.agentId ?? getSessionId()` 的按 agent
			// 隔离语义）
			// 对齐 opencode deriveSubagentSessionPermission：subagent 默认 agent:*:deny，
			// 只有 subagent 自己的 permissions 里显式声明了 InvokeAgent 规则才放开（支持多级 subagent 场景）。
			// adapter 会在此基础上按 agent.permissions 二次过滤
			boolean allowNestedSubagent = agent.hasExplicitAllow(ToolType.INVOKE_AGENT.toolName());
			Set<String> subagentToolNames = toolRegistry.allToolNames()
				.stream()
				.filter(n -> allowNestedSubagent || !ToolType.INVOKE_AGENT.toolName().equals(n))
				.collect(Collectors.toSet());
			ToolWhitelist toolWhitelist = ToolWhitelist.whitelist(subagentToolNames);

			// 4. 经 callbacks.onInvokeSubagent 回调 application 层（替代原直接调
			// agentExecutor.execute）
			// application 层内聚 Session 自查
			// parentSessionId/parentTurnId/rootTurnId/parentStepId、
			// permissionMode、mainModel 等领域 ID 及会话状态，
			// infra 层不接触任何领域 ID 及会话状态--对齐 "Spring AI 只管 LLM 产生数据 + 回调通知领域" 的隔离原则
			// ponytail: description 字段当前仅用于日志，未参与业务；6.0 走 onInvokeSubagent 暂未透传
			// description，
			// 等权限/事件 UI 完善后再接入
			log.info("[AGENT] 调用子 Agent: {}（description={} | nestedSubagent={} | depth={})", d.subagentType(),
					truncateDescription(d.description(), ctx), allowNestedSubagent, d.depth());
			SubagentResult result = ctx.callbacks()
				.onInvokeSubagent(agent, d.prompt(), toolWhitelist, d.depth(), ctx.cancellation());

			// 5. 通过 ToolExecutionResult 携带 childSessionId 给前端，供前端历史回放时异步加载子 session turns
			return ToolExecutionResult.success(new InvokeAgentOutput(result.childSessionId().value(), d.subagentType()),
					List.of(new ToolTextContent(result.text())));
		}
		catch (Exception e) {
			log.error("[AGENT] 子 Agent 调度失败 | agent={}", d.subagentType(), e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "Agent 执行失败: " + e.getMessage());
		}
	}

	/** 列出所有可用 Agent 名（用于错误提示，带 workspace 合并项目级 Agent） */
	private String listAgentNames(Workspace workspace) {
		return agentRegistry.listAgents(workspace)
			.stream()
			.filter(AgentDefinition::selectableAsSubagent)
			.map(a -> a.name() + "(" + sanitizeDescription(a.description()) + ")")
			.collect(Collectors.joining(", "));
	}

	/** 截断 description 到指定长度用于日志展示（运行时从 ToolConfigPort 读取生效长度） */
	private String truncateDescription(String description, ToolExecutionContext ctx) {
		if (description == null) {
			return "";
		}
		int maxLen = ctx.toolConfigPort().subagent().descriptionLogMaxLength();
		return description.length() > maxLen ? description.substring(0, maxLen) + "..." : description;
	}

	/** 清理 description 用于列表展示：替换换行为空格，避免破坏单行列表格式 */
	private String sanitizeDescription(String description) {
		if (description == null) {
			return "";
		}
		return description.replace("\n", " ").replace("\r", " ");
	}

}
