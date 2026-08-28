package com.yuemo.ai.chat.infrastructure.ai.tool.adapter;

import java.nio.file.Path;
import java.util.List;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.definition.ToolDefinition;

import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolSpec;
import com.yuemo.ai.chat.domain.model.session.event.ToolResult;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.message.ToolContent;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.constants.ToolContextKeys;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ExtraLogPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolSuccessContext;
import com.yuemo.ai.chat.infrastructure.ai.chat.gateway.AdvisorConstants;
import com.yuemo.ai.chat.infrastructure.ai.tool.YuemoToolCallback;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionException;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutputStore;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 领域工具适配器（防腐层，桥接 domain Tool 聚合根与 Spring AI ToolCallback）。
 * <p>
 * 持有「两件套」：
 * </p>
 * <ul>
 * <li>{@link Tool}：聚合根，提供身份（id）、类型（type）、规格（spec）、决策行为（{@link Tool#decide(ToolCallRequest)}）</li>
 * <li>{@link ToolExecutor}：执行器，负责 IO 执行（文件读写、命令执行等）</li>
 * </ul>
 *
 * <p>
 * <b>无需独立 Policy 引用</b>：Policy 已由 {@link Tool} 聚合根构造时通过 {@code ToolType.policyFactory()} 注入并封装，
 * 适配器通过 {@link Tool#inputType()}、{@link Tool#extractPermissionInput(ToolInput)}、{@link Tool#decide(ToolCallRequest)}
 * 三个委托方法访问，不直接接触 {@code ToolPolicy}。消除独立的 {@code ToolPolicyRegistry} 与 {@code DomainToolConfiguration}。
 * </p>
 *
 * <p>
 * 适配器编排调用时序：
 * </p>
 * <ol>
 * <li>从 {@link ToolContext} 提取状态（workspace、sessionId 等），构造强类型 {@link ToolCallRequest}</li>
 * <li>JSON 反序列化 inputJson 为强类型输入（类型由 {@link Tool#inputType()} 提供，聚合根委托内聚的 Policy）</li>
 * <li>调 {@link Tool#decide(ToolCallRequest)} 做纯领域决策，返回 {@link Decision}</li>
 * <li>{@link Reject} 直接返回原因；否则调 {@link ToolExecutor#execute} 执行 IO</li>
 * <li>截断输出、上报事件</li>
 * </ol>
 *
 * <p>
 * <b>非泛型设计</b>：Policy 已内聚到 Tool 聚合根，适配器不再持有泛型 Policy，故去除 {@code <T, D>} 泛型签名。
 * 泛型类型安全由 {@link com.yuemo.ai.chat.domain.enums.ToolType#policyFactory()} 的 Policy/ToolCallRequest
 * 配对保证，适配器内 raw type 强转标注 {@code @SuppressWarnings}。
 * </p>
 *
 * <p>
 * <b>工具定义来源</b>：{@link #getToolDefinition()} 直接从 {@link Tool#spec()} 读取（聚合根持有状态），
 * 不再自行加载 classpath 文件——文件加载由 {@code ToolFileReader} + {@code ToolAssembler} + 仓储在启动期完成。
 * </p>
 *
 * <p>
 * <b>ToolContext key 来源</b>：从 {@link ToolContextKeys} 取 key（如
 * {@link ToolContextKeys#TOOL_CALL_ID_KEY}）， 与 {@code ParallelToolCallingManager} 注入端保持一致。
 * </p>
 *
 * <p>
 * 适配器调用时序：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant SA as Spring AI
 *     participant Adp as DomainToolCallbackAdapter
 *     participant Tool as Tool(聚合根)
 *     participant Exec as ToolExecutor
 *     SA->>Adp: call(inputJson, ToolContext)
 *     Adp->>Adp: 提取状态构造 ToolCallRequest
 *     Adp->>Tool: decide(request)
 *     alt Reject
 *         Tool-->>Adp: Reject(reason)
 *         Adp-->>SA: reason
 *     else 允许执行
 *         Tool-->>Adp: Decision(执行参数)
 *         Adp->>Exec: execute(decision, ctx)
 *         Exec-->>Adp: ToolExecutionResult
 *         alt isSuccess
 *             Adp->>Adp: ToolOutputStore.bound 截断
 *             Adp->>Adp: 上报 onToolSuccess
 *             Adp-->>SA: 截断后的成功文本
 *         else FAILURE
 *             Adp->>Adp: 构造 ErrorInfo(code+message)
 *             Adp->>Adp: 上报 onToolFailed(短路不截断)
 *             Adp-->>SA: 错误诊断文本
 *         end
 *     end
 * ```
 * @formatter:on
 */
@Slf4j
public class DomainToolCallbackAdapter implements YuemoToolCallback {

	/** 领域工具聚合根（提供身份/类型/规格/决策行为） */
	private final Tool tool;

	/** 执行器（IO 执行） */
	private final ToolExecutor<?> executor;

	/** Jackson ObjectMapper（用于输入参数反序列化） */
	private final ObjectMapper objectMapper;

	/** 工具配置端口（用于输出截断上限等配置） */
	private final ToolConfigPort toolConfigPort;

	/**
	 * 工具输出外置存储 —— 控制大文本不撑爆 jsonl 事件流。
	 * <p>
	 * Spring 单例，由容器注入。 {@code cwd} 作为 {@link ToolOutputStore#bound} 方法参数传入，保证无状态。
	 * </p>
	 */
	private final ToolOutputStore toolOutputStore;

	/** 额外日志端口：与主日志隔离的异步审计日志（记录工具入参 JSON 解析失败现场） */
	private final ExtraLogPort extraLogPort;

	/**
	 * 构造适配器。
	 * <p>
	 * Policy 不再作为构造参数——由 {@link Tool} 聚合根内聚持有，适配器经 {@link Tool#policy()} 访问。
	 * </p>
	 * @param tool 领域工具聚合根（提供状态 + 决策行为）
	 * @param executor 执行器（IO 执行）
	 * @param objectMapper Jackson ObjectMapper
	 * @param toolConfigPort 工具配置端口
	 * @param toolOutputStore 工具输出外置存储（Spring 单例）
	 * @param extraLogPort 额外日志端口（与主日志隔离的异步审计日志）
	 */
	public DomainToolCallbackAdapter(Tool tool, ToolExecutor<?> executor, ObjectMapper objectMapper,
			ToolConfigPort toolConfigPort, ToolOutputStore toolOutputStore, ExtraLogPort extraLogPort) {
		this.tool = tool;
		this.executor = executor;
		this.objectMapper = objectMapper;
		this.toolConfigPort = toolConfigPort;
		this.toolOutputStore = toolOutputStore;
		this.extraLogPort = extraLogPort;
	}

	/**
	 * 工具名（委托给 {@link Tool#toolName()}，即聚合根身份标识）。
	 * @return 工具名
	 */
	public String toolName() {
		return tool.toolName();
	}

	/**
	 * 工具的危险类别（委托给 {@link com.yuemo.ai.chat.domain.enums.ToolType#category()}，经聚合根类型获取）。
	 * <p>
	 * 供 {@code YuemoToolRegistryImpl.categoryOf()} 与
	 * {@code ParallelToolCallingManager.resolveToolCategory()} 跨包读取，用于权限评估。
	 * </p>
	 * @return 工具的危险类别
	 */
	@Override
	public ToolCategory toolCategory() {
		return tool.type().category();
	}

	/**
	 * 从输入 JSON 提取权限规则匹配输入（如 file_path、command）。
	 * <p>
	 * 供 {@code ParallelToolCallingManager.resolvePermissionInput()} 在权限决策前调用， 提取字符串供
	 * {@code PermissionRule.matchesPattern} 匹配（如 {@code *.env}、{@code /secret/*}）。
	 * </p>
	 * <p>
	 * 经 {@link Tool#inputType()} 获取输入类型做 Jackson 反序列化，再调
	 * {@link Tool#extractPermissionInput(ToolInput)} 提取。失败返回 null（不影响权限流程，按工具名 permission
	 * 兜底匹配）。
	 * </p>
	 * @param inputJson 工具输入 JSON 字符串
	 * @return 匹配输入字符串（如文件路径/命令），null 表示不参与 pattern 匹配
	 */
	@Override
	public String extractPermissionInput(String inputJson) {
		try {
			ToolInput input = objectMapper.readValue(inputJson, tool.inputType());
			return tool.extractPermissionInput(input);
		}
		catch (Exception e) {
			// 额外日志：异步记录 LLM 原始工具入参与报错现场（与主日志隔离，供排障），不阻塞本线程
			extraLogPort.record(DomainToolCallbackAdapter.class, "extractPermissionInput",
					"解析工具入参 JSON 失败: error=" + e.getMessage() + ", inputJson=" + inputJson);
			return null;
		}
	}

	@Override
	public ToolDefinition getToolDefinition() {
		// name 从 tool.toolName()（聚合根身份标识，单一来源），description/schema 从聚合根 spec 读取
		ToolSpec spec = tool.spec();
		return ToolDefinition.builder()
			.name(tool.toolName())
			.description(spec.descriptionText())
			.inputSchema(spec.inputSchemaJson())
			.build();
	}

	@Override
	public String call(String toolInput) {
		throw new UnsupportedOperationException("工具执行需要 ToolContext 注入 cwd 等状态，请使用 call(String, ToolContext)");
	}

	/**
	 * 从输入 JSON 提取工具要访问的文件系统路径（供 ParallelToolCallingManager 做路径越权预检查）。
	 * <p>
	 * 与 {@link #extractPermissionInput(String)} 的差异：本方法返回的是真实文件系统路径（file_path / search
	 * root path）， 而非权限规则匹配用的 pattern（如 Grep/Glob 的 pattern）。
	 * </p>
	 * <p>
	 * 内部走与 {@link #extractPermissionInput(String)} 同样的 Jackson 反序列化路径，失败返回 null（不影响路径预检查，
	 * 由 Manager 兜底跳过预检查走原 strict 路径）。
	 * </p>
	 * @param inputJson 工具输入 JSON 字符串
	 * @return 工具要访问的文件系统路径字符串，null 表示该工具不参与路径预检查（如 Bash）
	 */
	@Override
	public String extractToolPath(String inputJson) {
		try {
			ToolInput input = objectMapper.readValue(inputJson, tool.inputType());
			return tool.extractToolPath(input);
		}
		catch (Exception e) {
			// 额外日志：异步记录 LLM 原始工具入参与报错现场（与主日志隔离，供排障），不阻塞本线程
			extraLogPort.record(DomainToolCallbackAdapter.class, "extractToolPath",
					"解析工具入参 JSON 失败: error=" + e.getMessage() + ", inputJson=" + inputJson);
			return null;
		}
	}

	/**
	 * 带 ToolContext 的调用（核心编排方法）。
	 * <p>
	 * 编排流程：提取状态 → JSON 反序列化 → 构造 ToolCallRequest → 领域决策（委托 {@link Tool#decide}）→ IO 执行 →
	 * 截断 → 上报事件。 异常时上报错误并返回错误字符串（不抛异常，让 LLM 自行恢复）。
	 * </p>
	 */
	@Override
	@SuppressWarnings({ "unchecked", "rawtypes" })
	public String call(String toolInput, ToolContext ctx) {
		// 1. 取 toolCallId（LLM tool_call.id，必须原样回传配对；由 ParallelToolCallingManager
		// 无条件注入，契约保证非 null）
		String toolCallId = (String) ctx.getContext().get(ToolContextKeys.TOOL_CALL_ID_KEY);
		// 经 callback 端口（CTX_STREAM_CALLBACKS）上报工具成功/失败事件
		StreamCallbacks callbacks = AdvisorConstants.streamCallbacks(ctx.getContext());
		// 工具名提前取（与 McpToolCallbackWrapper 一致，catch 块复用，避免重复调用 tool.toolName()）
		String toolName = tool.toolName();

		// ToolStarted 已由 ParallelToolCallingManager.executeOneTool 在 callback.call
		// 之前统一发出，
		// 本方法只负责 ToolSuccess/ToolFailed 的上报
		try {
			// 2. JSON 反序列化（适配器负责，domain 不依赖 Jackson；类型由 tool.inputType() 提供）
			ToolInput input = objectMapper.readValue(toolInput, tool.inputType());

			// 3. 取 workspace/cwd + 权限上下文 + 构造强类型 ToolCallRequest
			// 领域 ID（sessionId/turnId/rootTurnId）不再透传——由 application 层 callbacks 内聚
			// Session 自查；路径安全 bypass 已移除——安全检查由外层 ParallelToolCallingManager
			// 统一负责，内层 ToolPolicy 仅做路径解析；workspace/subagentDepth 经 callbacks 端口查询，
			// 不再从 ToolContext Map 强转透传
			// Workspace 不该暴露给spring ai，后期再修改吧。
			Workspace workspace = callbacks.currentWorkspace();
			Path cwd = workspace.cwd();
			PermissionMode permissionMode = callbacks.currentPermissionMode();
			int subagentDepth = callbacks.currentSubagentDepth();

			ToolCallRequest request = new ToolCallRequest(input, toolInput, toolCallId, workspace, permissionMode,
					subagentDepth);

			// 4. 领域决策（纯逻辑，无 IO；委托给聚合根 decide，无需感知 Policy）
			Decision decision = tool.decide(request);
			if (decision instanceof Reject(String rejectReason)) {
				// Reject 路径：reason 作为成功结果返回给 LLM（保持原有语义）
				List<ToolContent> rejectContent = List.of(new ToolTextContent(rejectReason));
				ToolResult rejectResult = new ToolResult(null, rejectContent, List.of());
				callbacks
					.onToolSuccess(new ToolSuccessContext(ToolCallId.of(toolCallId), toolName, rejectResult, null));
				return rejectReason;
			}

			// 5. IO 执行（raw type 强转：由 ToolType.policyFactory 的 Policy/Executor 配对保证安全）
			// 领域 ID 不再透传--由 application 层 callbacks.onInvokeSubagent 实现内聚查询
			// 取消令牌从 ToolContext 读取（SpringAiAgentStreamGateway 注入；未注入时降级为永不取消）
			ToolExecutionContext execCtx = new ToolExecutionContext(request, toolConfigPort, callbacks,
					AdvisorConstants.streamCancellation(ctx.getContext()));
			// 取消清理钩子统一挂接：令牌点亮时让执行器自行收拾副作用（bash 杀子进程等），
			// 放在 execute 之前挂接，可覆盖 execute 运行中被取消 + 执行完后才收到取消两种情况；
			// onCancel 无泛型参数约束，无需 raw cast
			execCtx.cancellation().whenComplete((v, err) -> executor.onCancel(execCtx));
			ToolExecutionResult execResult = ((ToolExecutor) executor).execute(decision, execCtx);

			// 6. 按 isSuccess() 分流（对齐 opencode discriminated union 语义）
			if (execResult.isSuccess()) {
				// P0-2 委托执行（ExecuteExtraTool）：目标工具已上报 ToolSuccess/ToolFailed，
				// 本层跳过上报与 bound，避免同一 toolCallId 双报导致失败工具被成功覆盖
				if (execResult.alreadyReported()) {
					return YuemoToolCallback.joinLlmText(execResult.content());
				}
				// 成功路径：输出 bound 超阈值外置到独立文件，content 替换为预览 + marker
				// （对齐 opencode tool-output-store.ts）
				ToolOutput structured = execResult.structured();
				List<ToolContent> rawContent = execResult.content();
				ToolOutputStore.BoundResult bound = toolOutputStore.bound(structured, rawContent, cwd,
						callbacks.currentSessionId(), toolCallId);

				// 上报 ToolSuccess：structured 给前端，bound content + outputPaths 给 LLM/前端
				return YuemoToolCallback.completeSuccess(callbacks, toolCallId, toolName, structured, bound);
			}

			// 失败路径：短路不进入 ToolOutputStore.bound（与 opencode 失败短路一致），
			// 直接从 content 提取错误文本构造 ErrorInfo 上报 onToolFailed。message 保留原文（不走
			// ErrorInfo.from 的模板拼接，避免「工具执行失败: 」前缀污染）—— LLM 拿到纯净诊断信息能更精准
			// 决策，code 字段已独立标识错误类型
			ToolResultCode errorCode = execResult.resultCode();
			String message = YuemoToolCallback.joinLlmText(execResult.content());
			log.error("[TOOL] {} 执行失败: 错误码={}", toolName, errorCode.code());
			return YuemoToolCallback.reportFailure(callbacks, toolCallId, toolName, message, errorCode);
		}
		catch (ToolExecutionException te) {
			// ToolExecutor 主动抛出的业务级失败/系统级异常：携带 ToolResultCode，走 ToolFailed 失败路径
			log.error("[TOOL] {} 执行异常", toolName, te);
			return YuemoToolCallback.reportFailure(callbacks, toolCallId, toolName, te.getMessage(), te.errorCode());
		}
		catch (Exception e) {
			// 未识别异常兜底：用 EXECUTION_FAILED 错误码，message 取 e.getMessage() 原文
			if (e instanceof JacksonException) {
				// 额外日志：异步记录 LLM 原始工具入参 JSON 解析失败现场（与主日志隔离，供排障），不阻塞本线程
				extraLogPort.record(DomainToolCallbackAdapter.class, "call",
						"解析工具入参 JSON 失败: error=" + e.getMessage() + ", toolInput=" + toolInput);
			}
			log.error("[TOOL] {} 执行异常", toolName, e);
			return YuemoToolCallback.reportFailure(callbacks, toolCallId, toolName, e.getMessage(),
					ToolResultCode.EXECUTION_FAILED);
		}
	}

}
