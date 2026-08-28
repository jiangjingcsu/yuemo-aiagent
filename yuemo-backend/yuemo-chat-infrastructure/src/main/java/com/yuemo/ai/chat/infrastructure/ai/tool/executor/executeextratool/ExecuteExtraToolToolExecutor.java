package com.yuemo.ai.chat.infrastructure.ai.tool.executor.executeextratool;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.constants.HiddenToolsConstants;
import com.yuemo.ai.chat.domain.constants.ToolContextKeys;
import com.yuemo.ai.chat.domain.enums.McpConnectionStatus;
import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerStatus;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolInfo;
import com.yuemo.ai.chat.domain.model.capability.tool.executeextratool.ExecuteExtraToolDecision;
import com.yuemo.ai.chat.domain.port.gateway.ToolGateResult;
import com.yuemo.ai.chat.domain.port.registry.McpClientManager;
import com.yuemo.ai.chat.infrastructure.ai.chat.gateway.AdvisorConstants;
import com.yuemo.ai.chat.infrastructure.ai.tool.ToolCallbackProvider;
import com.yuemo.ai.chat.infrastructure.ai.tool.YuemoToolCallback;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * ExecuteExtraTool 工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link ExecuteExtraToolDecision.ExecuteTool}（由
 * {@link com.yuemo.ai.chat.domain.model.capability.tool.executeextratool.ExecuteExtraToolToolPolicy}
 * 决策产生），执行中转调用：按 {@code toolName} 从注册中心查找目标工具回调，委托
 * {@link ToolCallback#call(String, ToolContext)} 执行，绕过「未声明工具不能调用」的协议限制。
 * </p>
 *
 * <p>
 * <b>协议层桥梁</b>：隐藏工具不进 tools 数组，LLM 无法直接 emit 其 tool_use。ExecuteExtraTool 自身在 declared
 * tools 中有合法身份，LLM 在其中传 {@code toolName + params}，本执行器内部用代码直接调目标隐藏工具的 callback， 实现
 * claude-code 两步工作流的第二步。
 * </p>
 *
 * <p>
 * <b>ToolContext 构造</b>：委托执行的目标 callback 需要 {@link ToolContext}（含 TOOL_CALL_ID_KEY 与
 * CTX_STREAM_CALLBACKS）。本执行器从 {@link ToolExecutionContext} 的 callbacks 与 request 推导， 构造仅含这两个
 * key 的 minimal ToolContext，委托给目标工具。目标工具自身会经 callbacks 上报其 ToolSuccess/ToolFailed。
 * </p>
 *
 * <p>
 * <b>not found 兜底</b>：目标工具名未注册时返回错误 tool_result（不抛异常），让 LLM 知道该工具不存在并自行修正。
 * </p>
 *
 * <p>
 * <b>权限门禁（P0-1）</b>：隐藏工具不进 tools 数组、从不触发外层 {@code onToolGate} 门禁，若直接委托执行会绕过
 * 整个权限系统。故委托前复用 {@link YuemoToolCallback} 权限元信息提取 + {@code callbacks.onToolGate} 补一次
 * 门禁（权限矩阵 + 白名单 + 路径安全 + 权限询问），Deny 时返回 {@code PERMISSION_DENIED} 失败结果。
 * </p>
 *
 * <p>
 * <b>事件上报（P0-2）</b>：目标工具自身会上报 ToolSuccess/ToolFailed，故委托成功用
 * {@code ToolExecutionResult.successReported} 标记「已上报」，外层适配器跳过本层上报，避免同一 toolCallId
 * 双报导致失败工具被成功覆盖。
 * </p>
 *
 * <p>
 * <b>已加载工具拦截</b>：已固定注入 tools 数组的工具（内置 {@code ToolType.coreTool()=true} 或 MCP
 * {@code _meta.alwaysLoad}；隐藏工具关闭时为全量允许工具）LLM 可直接 emit 其 tool_use，无需经本工具中转。
 * 若 LLM 仍尝试经 ExecuteExtraTool 中转调用，直接返回 {@code EXECUTION_FAILED} 并提示直接调用——避免同一
 * 工具「两套身份」与多余中转，对齐 claude-code 的核心工具直调语义。判定经
 * {@code ctx.callbacks().isLoadedTool} 回调编排层，与 tools 数组注入口径（{@code resolveLoadedToolNames}）
 * 完全一致（单一事实源，避免 infra 层重复实现核心判定导致口径漂移）。
 * </p>
 *
 * <p>
 * <b>参数 schema 校验</b>：委托前解析目标工具 inputSchema 的 {@code required} 数组，校验 LLM 传入的 params
 * 必填参数是否齐备。隐藏工具不进 tools 数组、LLM 仅凭 {@code select:} 前缀返回的 schema 副本构造 params，
 * 仍可能漏传/错传必填参数。缺失时返回 {@code EXECUTION_FAILED} 并列出缺失参数、引导 {@code select:} 前缀
 * 补查结构，避免进入权限门禁与委托执行后因缺参失败（错误信息更清晰、不消耗权限询问）。
 * </p>
 *
 * <p>
 * <b>MCP 可用性细分</b>：目标工具回调缓存只含已连接 server 的工具（断开/需授权/连接失败 server 的工具不会进入
 * {@code allToolNames}/{@code getTools}），故目标工具查不到时需区分两种情况——「工具不存在」与「其所属 MCP server
 * 未连接」。若误报「工具不存在」会误导 LLM 无谓重试、让用户误以为配置错误；区分后 LLM 可停止重试、提示用户处理 MCP
 * server 连接问题。反查 server 名经 {@link McpToolInfo#findServer} 前缀匹配避免下划线歧义，唯一命中才判定。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(ExecuteTool, ctx)"] --> B{"已加载工具拦截?"}
 *     B -- 是 --> B1["返回 failure(EXECUTION_FAILED) 提示直接调用"]
 *     B -- 否 --> C["toolRegistry.getTools({toolName})"]
 *     C --> D{"目标回调存在?"}
 *     D -- 否 --> D1{"所属 MCP server 未连接?"}
 *     D1 -- 是 --> D2["返回 failure(EXECUTION_FAILED) 提示 server 不可用"]
 *     D1 -- 否 --> D3["返回错误 tool_result(not found)"]
 *     D -- 是 --> P{"必填参数齐备?"}
 *     P -- 否 --> P1["返回 failure(EXECUTION_FAILED) 列出缺失参数并引导 select:"]
 *     P -- 是 --> E["构造 minimal ToolContext + 序列化 paramsJson"]
 *     E --> H["onToolGate 权限门禁（P0-1）"]
 *     H --> I{"门禁结果?"}
 *     I -- Deny --> J["返回 failure(PERMISSION_DENIED)"]
 *     I -- Proceed --> F["callback.call(paramsJson, toolContext)"]
 *     F --> G["successReported(result)（P0-2 跳过外层上报）"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class ExecuteExtraToolToolExecutor implements ToolExecutor<ExecuteExtraToolDecision> {

	/** 工具回调提供者（按工具名查找目标回调，内置 + MCP 统一口径） */
	private final ToolCallbackProvider toolCallbackProvider;

	/** Jackson ObjectMapper（将 params Map 序列化为目标工具入参 JSON） */
	private final ObjectMapper objectMapper;

	/** MCP 客户端管理端口（反查目标工具所属 server 的运行时状态，区分「工具不存在」与「server 不可用」） */
	private final McpClientManager mcpClientManager;

	/**
	 * 构造执行器。
	 * <p>
	 * {@link ToolCallbackProvider} 用 {@code @Lazy}
	 * 注入代理打断构造期循环依赖：{@code YuemoToolRegistryImpl} 构造时需要
	 * {@code List<ToolExecutor>}（含本执行器），本执行器又依赖 {@code ToolCallbackProvider} （即
	 * {@code YuemoToolRegistryImpl}）。延迟到 {@link #execute} 实际调用时才解析。
	 * </p>
	 * @param toolCallbackProvider 工具回调提供者（延迟注入打断循环）
	 * @param objectMapper Jackson ObjectMapper
	 * @param mcpClientManager MCP 客户端管理端口（与工具回调链无循环依赖，直接注入）
	 */
	public ExecuteExtraToolToolExecutor(@Lazy ToolCallbackProvider toolCallbackProvider, ObjectMapper objectMapper,
			McpClientManager mcpClientManager) {
		this.toolCallbackProvider = toolCallbackProvider;
		this.objectMapper = objectMapper;
		this.mcpClientManager = mcpClientManager;
	}

	@Override
	public ToolType supportType() {
		return ToolType.EXECUTE_EXTRA_TOOL;
	}

	@Override
	public ToolExecutionResult execute(ExecuteExtraToolDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case ExecuteExtraToolDecision.ExecuteTool d -> executeTool(d, ctx);
		};
	}

	/**
	 * 执行中转调用：查找目标回调并委托执行。
	 * @param d 中转执行决策（携带目标工具名 + 参数 Map）
	 * @param ctx 执行上下文（提供 callbacks 与 request 用于构造 ToolContext）
	 * @return 委托执行结果（成功返回目标工具文本；目标工具不存在返回错误 tool_result）
	 */
	private ToolExecutionResult executeTool(ExecuteExtraToolDecision.ExecuteTool d, ToolExecutionContext ctx) {
		String toolName = d.toolName();
		Map<String, Object> params = d.params();
		log.info("[EXECUTE_EXTRA_TOOL] target={}", toolName);

		// 0. 已加载工具拦截：已固定注入 tools 数组的工具（核心工具 + alwaysLoad MCP + 元工具；或隐藏关闭时的
		// 全量工具）LLM 可直接 emit tool_use，禁止经本工具中转。判定经 ctx.callbacks().isLoadedTool 回调编排层，
		// 与 tools 数组注入口径完全一致（单一事实源，避免 infra 层重复实现核心判定导致口径漂移）。
		if (ctx.callbacks().isLoadedTool(toolName)) {
			String msg = "工具 '" + toolName + "' 已加载到工具列表，请直接调用，无需通过 " + ToolType.EXECUTE_EXTRA_TOOL.toolName() + " 中转。";
			log.warn("[EXECUTE_EXTRA_TOOL] 尝试中转调用已加载工具: {}", toolName);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, msg);
		}

		// 1. 查找目标回调（内置 + MCP 统一口径，getTools 按工具名过滤）
		List<ToolCallback> match = toolCallbackProvider.getTools(Set.of(toolName));
		if (match.isEmpty()) {
			// MCP 可用性细分：回调缓存只含已连接 server 的工具，目标查不到可能是「工具不存在」也可能是「所属
			// server 未连接（中途断开/需授权/连接失败）」。若一律误报「不存在」会误导 LLM 无谓重试、让用户误以为
			// 配置错误；区分后 LLM 可停止重试并提示用户处理 MCP server 连接问题。
			Optional<McpServerStatus> serverStatus = mcpServerStatusOf(toolName);
			if (serverStatus.isPresent() && serverStatus.get().status() != McpConnectionStatus.CONNECTED) {
				McpServerStatus st = serverStatus.get();
				String detail = st.error() != null && !st.error().isBlank() ? "（" + st.error() + "）" : "";
				String msg = "工具 '" + toolName + "' 当前不可用：其所属 MCP server '" + st.name() + "' 状态为【" + st.status().desc()
						+ "】" + detail + "，该 server 未连接，工具无法执行。请先确保该 MCP server 已连接后重试。";
				log.warn("[EXECUTE_EXTRA_TOOL] 目标工具所属 server 不可用 target={} server={} status={}", toolName, st.name(),
						st.status());
				return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, msg);
			}
			String msg = "工具 '" + toolName + "' 不存在。请先用 " + ToolType.SEARCH_EXTRA_TOOLS.toolName() + " 发现可用工具。";
			log.warn("[EXECUTE_EXTRA_TOOL] 目标工具不存在: {}", toolName);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, msg);
		}

		// 2. 必填参数校验：解析目标工具 inputSchema.required，检查 params 是否包含所有必填字段。
		// 隐藏工具不进 tools 数组、LLM 仅凭 select: 返回的 schema 副本构造 params，仍可能漏传/错传。
		// 校验在权限门禁之前执行，缺参时快速失败——不消耗权限询问、错误信息更清晰。
		ToolDefinition toolDef = match.get(0).getToolDefinition();
		String schema = toolDef != null ? toolDef.inputSchema() : null;
		Set<String> missing = findMissingRequiredParams(schema, params);
		if (!missing.isEmpty()) {
			String msg = "工具 '" + toolName + "' 缺少必填参数: " + missing + "。请调用 " + ToolType.SEARCH_EXTRA_TOOLS.toolName()
					+ " 工具，并使用 '" + HiddenToolsConstants.SELECT_PREFIX + toolName + "' 查询获取完整参数结构，再重新通过 "
					+ ToolType.EXECUTE_EXTRA_TOOL.toolName() + " 调用。";
			log.warn("[EXECUTE_EXTRA_TOOL] 必填参数缺失 target={} missing={}", toolName, missing);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, msg);
		}

		// 3. 构造 minimal ToolContext（TOOL_CALL_ID_KEY + CTX_STREAM_CALLBACKS），
		// 目标工具自身会经 callbacks 上报其 ToolSuccess/ToolFailed
		Map<String, Object> perCallContext = new HashMap<>();
		perCallContext.put(ToolContextKeys.TOOL_CALL_ID_KEY, ctx.request().toolUseId());
		perCallContext.put(AdvisorConstants.CTX_STREAM_CALLBACKS, ctx.callbacks());
		ToolContext toolContext = new ToolContext(perCallContext);

		// 3. 委托目标 callback 执行
		try {
			String paramsJson = objectMapper.writeValueAsString(params);

			// 3.1 P0-1 目标工具权限门禁：委托前补 onToolGate（对齐
			// ParallelToolCallingManager.executeOneTool）。
			// 隐藏工具不进 tools 数组、从不触发外层门禁，若不补则经 ExecuteExtraTool 可无条件执行任意
			// 危险工具（MCP 高权限/文件写入类），彻底绕过权限系统与用户确认。
			ToolGateResult gate = gateTargetTool(ctx, match.get(0), toolName, paramsJson);
			if (gate instanceof ToolGateResult.Deny deny) {
				log.warn("[EXECUTE_EXTRA_TOOL] 目标工具权限拒绝 target={} reason={}", toolName, deny.reason());
				return ToolExecutionResult.failure(ToolResultCode.PERMISSION_DENIED, "权限拒绝: " + deny.reason());
			}

			// 3.2 委托执行：目标工具自身会经 callbacks 上报其 ToolSuccess/ToolFailed（内层适配器收尾），
			// 外层用 successReported 标记「已上报」，适配器据此跳过本层上报，避免同一 toolCallId 双报
			// 导致失败工具被成功覆盖
			String result = match.get(0).call(paramsJson, toolContext);
			return ToolExecutionResult.successReported(result);
		}
		catch (Exception e) {
			log.error("[EXECUTE_EXTRA_TOOL] 委托执行异常 target={}", toolName, e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
					"执行工具 '" + toolName + "' 失败 - " + e.getMessage());
		}
	}

	/**
	 * 对目标工具执行权限门禁（P0-1 修复）。
	 * <p>
	 * 复用 {@link YuemoToolCallback} 的权限元信息提取（permissionInput/toolPath/toolCategory）与
	 * {@code callbacks.onToolGate}，与 {@code ParallelToolCallingManager} 同一门禁： 权限矩阵决策 +
	 * 白名单 + 路径安全预检查 + 权限询问。
	 * </p>
	 * @param ctx 执行上下文（提供 callbacks 与请求 toolCallId）
	 * @param target 目标工具回调
	 * @param toolName 目标工具名
	 * @param inputJson 目标工具入参 JSON
	 * @return {@link ToolGateResult.Proceed} 允许执行；{@link ToolGateResult.Deny} 拒绝执行
	 */
	private ToolGateResult gateTargetTool(ToolExecutionContext ctx, ToolCallback target, String toolName,
			String inputJson) {
		String permissionInput = null;
		String toolPath = null;
		Optional<ToolCategory> toolCategory = Optional.empty();
		if (target instanceof YuemoToolCallback yuemoTool) {
			permissionInput = yuemoTool.extractPermissionInput(inputJson);
			toolPath = yuemoTool.extractToolPath(inputJson);
			ToolCategory category = yuemoTool.toolCategory();
			toolCategory = category != null ? Optional.of(category) : Optional.empty();
		}
		return ctx.callbacks()
			.onToolGate(ctx.request().toolUseId(), toolName, inputJson, permissionInput, toolPath, toolCategory);
	}

	/**
	 * 反查目标工具所属 MCP server 的运行时状态。
	 * <p>
	 * 工具名形如 {@code mcp__{sanitize(server)}__{originalTool}}，因 sanitize 与原始工具名都可能含下划线，
	 * 朴素字符串拆分有歧义；改经 {@link McpToolInfo#findServer} 遍历已注册 server 做 sanitize 前缀匹配，
	 * 唯一命中才返回状态。非 MCP 工具、server 未注册或匹配歧义（0/2+ 候选）返回空，按「工具不存在」处理，不误判。
	 * </p>
	 * @param toolName 目标工具名
	 * @return 唯一命中的 server 运行时状态；无法判定时返回 {@link Optional#empty()}
	 */
	private Optional<McpServerStatus> mcpServerStatusOf(String toolName) {
		Optional<String> serverName = McpToolInfo.findServer(toolName, mcpClientManager.status().keySet());
		return serverName.flatMap(mcpClientManager::getStatus);
	}

	/**
	 * 解析目标工具 inputSchema，找出缺失的必填参数。
	 * <p>
	 * JSON Schema 的 {@code required} 数组即必填参数名列表。schema 为空、无 {@code required} 字段或解析失败时视为无
	 * 必填约束（跳过校验），避免 schema 不规范导致误拦截。已传但值为 null 的参数同样视为缺失（等价未传，多数工具 对必填参数不接受 null）。
	 * </p>
	 * @param inputSchema 目标工具 JSON Schema 字符串（可为 null/空白）
	 * @param params 实际传入参数
	 * @return 缺失的必填参数名集合（无必填约束或解析失败时返回空集）
	 */
	private Set<String> findMissingRequiredParams(String inputSchema, Map<String, Object> params) {
		if (inputSchema == null || inputSchema.isBlank()) {
			return Set.of();
		}
		try {
			JsonNode requiredNode = objectMapper.readTree(inputSchema).get("required");
			if (requiredNode == null || !requiredNode.isArray()) {
				return Set.of();
			}
			Set<String> missing = new HashSet<>();
			for (JsonNode node : requiredNode) {
				String paramName = node.asText();
				if (!params.containsKey(paramName) || params.get(paramName) == null) {
					missing.add(paramName);
				}
			}
			return missing;
		}
		catch (Exception e) {
			log.warn("[EXECUTE_EXTRA_TOOL] 解析 inputSchema 失败，跳过必填参数校验: {}", e.getMessage());
			return Set.of();
		}
	}

}