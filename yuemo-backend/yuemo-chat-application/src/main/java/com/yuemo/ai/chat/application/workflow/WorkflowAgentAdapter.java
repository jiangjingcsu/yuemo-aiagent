package com.yuemo.ai.chat.application.workflow;

import java.util.concurrent.CompletableFuture;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.application.util.LlmJsonExtractor;
import com.yuemo.ai.chat.domain.enums.AgentMode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.AgentRunResult;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.executor.SubagentResult;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowAgentPort;

import tools.jackson.databind.ObjectMapper;

/**
 * workflow {@code agent()} hook 的子代理后端适配器（application 层）。
 * <p>
 * 复用现有 {@link StreamCallbacks#onInvokeSubagent} 全套子代理能力（AgentRegistry 查找、工具白名单、
 * 递归深度、取消传播）。因 {@code StreamCallbacks} 与 {@code Workspace} 是 per-session
 * 的，本类是<b>无状态工厂</b>， 由编排层按当前会话上下文调用 {@link #forContext} 绑定得到 {@link WorkflowAgentPort}
 * 实例。
 * </p>
 *
 * <p>
 * <b>工具白名单硬约束</b>（对齐规格 6.3）：必排除 {@code AskUserQuestion}（workflow 运行期零用户交互， 询问队列按 session
 * 维度，并发询问会错配）、{@code InvokeAgent}（防递归，除非目标 agent 显式声明允许）、 {@code Workflow}（防子代理再启后台
 * workflow 无限膨胀）。
 * </p>
 *
 * <p>
 * <b>schema 模式</b>：prompt 末尾追加「最终回答必须是单个 JSON 对象」，对子代理最终文本做 {@link LlmJsonExtractor} 提取 +
 * Jackson 解析；失败判 {@link AgentRunResult.DeadReason#NO_STRUCTURED_OUTPUT}。
 * </p>
 */
@Component
public class WorkflowAgentAdapter {

	/** 内建 workflow 子代理（agentType 未指定时使用；工具白名单按需排除元工具）。 */
	private static final AgentDefinition WORKFLOW_WORKER = new AgentDefinition("workflow-worker", "workflow-worker",
			"由 workflow 脚本 agent() hook 派发的子代理", "你是工作流子代理。简洁地完成任务；你的最终文本将作为返回值回传给工作流。", 50, AgentMode.SUBAGENT);

	private final AgentRegistry agentRegistry;

	private final ToolRegistry toolRegistry;

	private final ObjectMapper objectMapper;

	/**
	 * {@code @Lazy ToolRegistry}：打破装配环 toolRegistry → workflowToolExecutor →
	 * workflowOrchestrator → workflowAgentAdapter → toolRegistry（toolRegistry 收集全部
	 * ToolExecutor，含 Workflow）。 对齐 InvokeAgentToolExecutor 等「依赖 ToolRegistry 时 @Lazy
	 * 注入」的项目惯例；运行时 {@link #buildWhitelist} 才访问，彼时 toolRegistry 已就绪。
	 */
	public WorkflowAgentAdapter(AgentRegistry agentRegistry, @Lazy ToolRegistry toolRegistry,
			ObjectMapper objectMapper) {
		this.agentRegistry = agentRegistry;
		this.toolRegistry = toolRegistry;
		this.objectMapper = objectMapper;
	}

	/**
	 * 按当前会话上下文构造绑定好的 {@link WorkflowAgentPort}（编排层每次 launch 调用一次）。
	 * @param callbacks 当前会话的 StreamCallbacks（onInvokeSubagent 走这里）
	 * @param workspace 当前工作区（agent 查找 + 白名单合并）
	 * @param cancellation 取消令牌（透传给子代理；null = 不可取消）
	 * @return 绑定实例
	 */
	public WorkflowAgentPort forContext(StreamCallbacks callbacks, Workspace workspace,
			CompletableFuture<Void> cancellation) {
		return call -> runAgent(call, callbacks, workspace, cancellation);
	}

	private AgentRunResult runAgent(WorkflowAgentPort.WorkflowAgentCall call, StreamCallbacks callbacks,
			Workspace workspace, CompletableFuture<Void> cancellation) {
		AgentDefinition agent = resolveAgent(call.agentType(), workspace);
		ToolWhitelist whitelist = buildWhitelist(agent);
		String prompt = call.schema() != null ? buildSchemaPrompt(call.prompt(), call.schema()) : call.prompt();
		try {
			SubagentResult sub = callbacks.onInvokeSubagent(agent, prompt, whitelist, 1, cancellation);
			return toAgentResult(call, sub);
		}
		catch (Exception e) {
			return new AgentRunResult.Dead(AgentRunResult.DeadReason.RUN_AGENT_THREW, e.getMessage());
		}
	}

	/**
	 * 解析 agent 定义：agentType 指定则查 AgentRegistry（带 workspace 合并项目级），否则用内建 workflow-worker。
	 */
	private AgentDefinition resolveAgent(String agentType, Workspace workspace) {
		if (agentType == null || agentType.isBlank()) {
			return WORKFLOW_WORKER;
		}
		return agentRegistry.findByName(agentType, workspace).orElse(WORKFLOW_WORKER);
	}

	/** 构造子代理白名单：全量工具剔除元工具（AskUserQuestion/InvokeAgent/Workflow）。 */
	private ToolWhitelist buildWhitelist(AgentDefinition agent) {
		boolean allowNestedSubagent = agent.hasExplicitAllow(ToolType.INVOKE_AGENT.toolName());
		var names = toolRegistry.allToolNames()
			.stream()
			.filter(n -> !ToolType.ASK_USER_QUESTION.toolName().equals(n))
			.filter(n -> !ToolType.WORKFLOW.toolName().equals(n))
			.filter(n -> allowNestedSubagent || !ToolType.INVOKE_AGENT.toolName().equals(n))
			.toList();
		return ToolWhitelist.whitelist(names);
	}

	/** schema 模式：追加 JSON 输出指令（对齐 claudeCodeBackend 的 schema prompt 改写）。 */
	private String buildSchemaPrompt(String prompt, Object schema) {
		String schemaJson;
		try {
			schemaJson = objectMapper.writeValueAsString(schema);
		}
		catch (Exception e) {
			schemaJson = String.valueOf(schema);
		}
		return prompt + "\n\n完成上述任务后，将最终答案作为**单个 JSON 对象**输出（可用 markdown 代码围栏），" + "该对象必须匹配以下 JSON Schema：\n```json\n"
				+ schemaJson + "\n```\n" + "JSON 对象必须是回复的最后内容；其后的任何文字都会被忽略。";
	}

	/** 子代理结果 → 引擎三态：schema 模式提取并解析 JSON，失败判 dead。 */
	private AgentRunResult toAgentResult(WorkflowAgentPort.WorkflowAgentCall call, SubagentResult sub) {
		if (call.schema() == null) {
			return new AgentRunResult.Ok(sub.text(), estimateTokens(sub.text()));
		}
		Object parsed = tryParseStructured(sub.text());
		if (parsed != null) {
			return new AgentRunResult.Ok(parsed, estimateTokens(sub.text()));
		}
		// ponytail: 预览取末段前 200 字符，供面板/日志定位「为何没产出 JSON」
		String preview = sub.text() == null ? "" : sub.text().substring(0, Math.min(200, sub.text().length()));
		return new AgentRunResult.Dead(AgentRunResult.DeadReason.NO_STRUCTURED_OUTPUT, preview);
	}

	/** 尝试从子代理最终文本提取并解析 JSON 对象；失败返回 null。 */
	private Object tryParseStructured(String text) {
		if (text == null || text.isBlank()) {
			return null;
		}
		String json = LlmJsonExtractor.extract(text);
		try {
			Object v = objectMapper.readValue(json, Object.class);
			// schema 模式契约：仅接受纯对象（数组/标量视为跑偏）
			return v instanceof java.util.Map<?, ?> ? v : null;
		}
		catch (Exception e) {
			return null;
		}
	}

	/**
	 * 输出 token 估算（预算计数用）。
	 * <p>
	 * ponytail: {@code onInvokeSubagent} 不返回 usage，用文本长度/4 近似 token 数。 天花板：估算与真实 token
	 * 有偏差，预算为软限制（防失控），无需精确。
	 * </p>
	 */
	private static int estimateTokens(String text) {
		return text == null ? 0 : Math.max(1, text.length() / 4);
	}

}