package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.yuemo.ai.chat.domain.constants.ToolContextKeys;
import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.model.session.usage.FinishReason;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.gateway.ExtraLogPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.ToolGateResult;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepEndContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolFailContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolStartContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter;
import com.yuemo.ai.chat.infrastructure.ai.tool.YuemoToolCallback;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.model.tool.internal.ToolCallReactiveContextHolder;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.DefaultToolExecutionExceptionProcessor;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.ai.tool.execution.ToolExecutionExceptionProcessor;
import org.springframework.ai.tool.observation.DefaultToolCallingObservationConvention;
import org.springframework.ai.tool.observation.ToolCallingObservationContext;
import org.springframework.ai.tool.observation.ToolCallingObservationConvention;
import org.springframework.ai.tool.observation.ToolCallingObservationDocumentation;
import org.springframework.ai.util.JacksonUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;

import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

/**
 * 并行工具调用管理器。
 * <p>
 * 实现 Spring AI 2.0 的 {@link ToolCallingManager} 接口，将同一轮 LLM 返回的多个 tool_call 提交到虚拟线程池
 * <b>并行执行</b>，对齐 opencode / 5.0 的全并行语义。替代 Spring AI 默认的 {@link DefaultToolCallingManager}
 * （其内部 for 循环串行执行 {@code toolCallback.call}，多个独立工具只能排队）。
 * </p>
 *
 * <p>
 * <b>阶段 5 工具回调改造</b>：本类不再依赖 {@code StepLifecycleListener}，改为经
 * {@link StreamCallbacks}（从 {@link ToolContext} 中读 {@link AdvisorConstants#CTX_STREAM_CALLBACKS}）
 * 回调 application 层：
 * </p>
 * <ul>
 * <li>工具调用开始 → {@link StreamCallbacks#onToolStart}（含权限拒绝/未注册/异常兜底等所有路径统一发出，修复 onToolStart 断层）</li>
 * <li>工具调用失败（权限拒绝/未注册/外层异常）→ {@link StreamCallbacks#onToolFail}（由本类直接调）</li>
 * <li>工具调用成功 / 工具内部执行失败 → 由 {@link DomainToolCallbackAdapter} 经 {@code ToolEventListener}
 * 适配器委托到 {@code callbacks.onToolSuccess/onToolFail}（适配器在 {@code ChatContextToolAdapter} 内构造）</li>
 * <li>有工具调用轮的 step 结束 → {@link StreamCallbacks#onStepEnd}（在所有工具执行完成后、构造返回 ChatResponse 之前调一次）</li>
 * </ul>
 * <p>
 * 无工具调用轮的 {@code onStepEnd} 由 {@link YuemoToolCallingAdvisor#doAfterStream} 调，本类不重复。
 * </p>
 *
 * <p>
 * <b>并行安全性</b>：6.0 的工具均为无状态单例，请求级状态（cwd、StreamCallbacks）通过 {@link ToolContext} 传递；
 * {@code DomainToolCallbackAdapter.call} 每次生成独立 toolUseId 并复制 context， 故多工具并发执行天然安全。本类再为每个
 * tool_call 创建独立的 ToolContext 副本，彻底消除共享 Map 的写隐患。
 * </p>
 *
 * <p>
 * <b>异常隔离</b>：单个工具异常不影响其他工具。最外层兜底 try-catch 确保任何异常都不逃逸，避免
 * {@code CompletableFuture} 异常完成导致逐个 {@code join} 抛 {@code CompletionException} 中断整个 Agent Loop
 * （并行场景下一个工具异常不应影响其他工具）。
 * </p>
 *
 * <p>
 * <b>observation 传播</b>：对齐 {@link DefaultToolCallingManager} 的 micrometer observation 逻辑，在虚拟线程内为每个
 * tool_call 创建子 observation。父 observation 在主线程通过 {@link ToolCallReactiveContextHolder}（reactor context
 * 桥接）捕获，作为参数显式传播到虚拟线程，弥补 ThreadLocal 不自动跨虚拟线程传播的限制。{@link ObservationRegistry}
 * 通过 {@link ObjectProvider} 注入，6.0 当前无 actuator 时 fallback 到 {@link ObservationRegistry#NOOP}（observation 不
 * 生效但代码结构完整），未来引入 actuator 后自动生效。
 * </p>
 *
 * <p>
 * ponytail: 工具回调统一从 {@code ToolCallingChatOptions.getToolCallbacks()} 解析（含内置工具与 MCP 工具，
 * 在 chatStream 开始时一次性固定注入），callbackMap 未命中即视为未注册工具，不再做动态查找 fallback。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant LLM as 大模型
 *     participant TCM as ParallelToolCallingManager
 *     participant Pool as 虚拟线程池
 *     participant Tool as ToolCallback
 *     participant CB as StreamCallbacks
 *     LLM-->>TCM: ChatResponse(tool_calls)
 *     TCM->>TCM: 构建 callbackMap + 共享 ToolContext
 *     loop 每个 tool_call（原顺序）
 *         TCM->>CB: onToolStart(stepId, callId, toolName, input, null)（主线程同步预发）
 *     end
 *     par 每个 tool_call（全并行）
 *         TCM->>Pool: supplyAsync(executeOneTool)
 *         Pool->>Pool: 未注册早返回(callback==null)
 *         Pool->>CB: onToolGate(toolCallId, toolName, input, permInput, toolPath, category)
 *         alt Deny
 *             Pool->>CB: onToolFail(stepId, callId, toolName, error, null)
 *             Pool-->>TCM: ToolResponse(权限拒绝)
 *         else Allow / 用户允许
 *             Pool->>Pool: 路径预检查(resolveWithinMainDir strict)
 *             alt 路径在工作区内
 *                 Pool->>Tool: callback.call(args, bypass=false)
 *             else 路径越权
 *                 Pool->>Pool: 复用 guardDecision 决策
 *                 alt Allow / 用户允许
 *                     Pool->>Tool: callback.call(args, bypass=true)
 *                 else Deny / 用户拒绝
 *                     Pool->>CB: onToolFail(stepId, callId, toolName, error, null)
 *                     Pool-->>TCM: ToolResponse(路径越权拒绝)
 *                 end
 *             end
 *             Tool-->>Pool: 结果 / 异常
 *             Note over Pool,CB: 成功/内部失败由 DomainToolCallbackAdapter<br/>经 ToolEventListener 适配器委托到 callbacks
 *             Pool-->>TCM: ToolResponse
 *         end
 *     end
 *     TCM->>TCM: 按原顺序 join 收集结果
 *     TCM->>CB: onStepEnd(stepId, finish=TOOL_CALLS, cost, tokens, files=[])
 *     TCM-->>LLM: ToolExecutionResult(conversationHistory)
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class ParallelToolCallingManager implements ToolCallingManager {

	/**
	 * 工具并行执行虚拟线程池（对齐 5.0 / opencode 全并行语义）。
	 * <p>
	 * 同一轮 tool_call 提交到此池并行执行，主线程逐个 {@code join} 等待全部完成。 虚拟线程阻塞时让出载体，永不耗尽。 ponytail:
	 * 静态持有，JVM 退出时自然回收，不做显式 close（与 6.0 其它虚拟线程调度器风格一致）。
	 * </p>
	 */
	private static final ExecutorService TOOL_EXECUTION_EXECUTOR = Executors
		.newThreadPerTaskExecutor(Thread.ofVirtual().name("tool-exec-", 0).factory());

	/** 默认 observation 约定（对齐 DefaultToolCallingManager） */
	private static final ToolCallingObservationConvention DEFAULT_OBSERVATION_CONVENTION = new DefaultToolCallingObservationConvention();

	/** observation 注册表，无 bean 时为 NOOP（对齐 Spring AI 自动配置的 ObjectProvider 风格） */
	private final ObservationRegistry observationRegistry;

	/**
	 * observation 约定，默认使用 Spring AI 默认约定，可通过 {@link #setObservationConvention} 注入自定义约定（对齐
	 * {@link DefaultToolCallingManager#setObservationConvention} 与 Spring AI 自动配置的
	 * {@code ObjectProvider<ToolCallingObservationConvention>} + ifAvailable(setter) 模式）。
	 */
	@Setter
	private ToolCallingObservationConvention observationConvention = DEFAULT_OBSERVATION_CONVENTION;

	/** 工具执行异常处理器，区分 ToolExecutionException 与通用异常（对齐 DefaultToolCallingManager） */
	private final ToolExecutionExceptionProcessor toolExecutionExceptionProcessor;

	/** 额外日志端口：与主日志隔离的异步审计日志（记录工具入参 JSON 解析失败现场） */
	private final ExtraLogPort extraLogPort;

	public ParallelToolCallingManager(ObjectProvider<ObservationRegistry> observationRegistryProvider,
			ObjectProvider<ToolCallingObservationConvention> observationConventionProvider, ExtraLogPort extraLogPort) {
		this.observationRegistry = observationRegistryProvider.getIfUnique(() -> ObservationRegistry.NOOP);
		this.toolExecutionExceptionProcessor = DefaultToolExecutionExceptionProcessor.builder().build();
		this.extraLogPort = extraLogPort;
		// 对齐 Spring AI 自动配置：自定义约定存在时覆盖默认约定
		observationConventionProvider.ifAvailable(this::setObservationConvention);
	}

	@Override
	public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
		List<ToolCallback> callbacks = chatOptions.getToolCallbacks();
		return CollectionUtils.isEmpty(callbacks) ? List.of()
				: callbacks.stream().map(ToolCallback::getToolDefinition).toList();
	}

	/**
	 * 执行工具调用（核心编排方法）。
	 * <p>
	 * 编排流程：
	 * <ol>
	 * <li>定位含 tool_calls 的 AssistantMessage</li>
	 * <li>从 Prompt options 构建 callbackMap（工具名 -> ToolCallback）</li>
	 * <li>构建共享 ToolContext（从 prompt options 的 toolContext 复制）</li>
	 * <li>全并行执行每个 tool_call（提交虚拟线程池，按原顺序 join 收集结果）</li>
	 * <li>计算 returnDirect（仅对找到回调的工具取 AND，找不到的工具返回错误响应但不影响 returnDirect 计算）</li>
	 * <li>构造 conversationHistory（返回空列表，事件回流已自动追加本轮 assistant + tool 响应到
	 * ChatContext，doBeforeStream 会从 ChatContext 重建 instructions）</li>
	 * </ol>
	 * </p>
	 */
	@Override
	public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
		// 1. 定位含 tool_calls 的 AssistantMessage
		AssistantMessage assistantMessage = chatResponse.getResults()
			.stream()
			.filter(g -> !CollectionUtils.isEmpty(g.getOutput().getToolCalls()))
			.findFirst()
			.map(Generation::getOutput)
			.orElseThrow(() -> new IllegalStateException("No tool call requested by the chat model"));

		// 2. 构建 callbackMap（工具名 -> ToolCallback）
		Map<String, ToolCallback> callbackMap = new HashMap<>();
		Map<String, Object> toolContextMap = Map.of();
		if (prompt.getOptions() instanceof ToolCallingChatOptions toolOptions) {
			if (!CollectionUtils.isEmpty(toolOptions.getToolCallbacks())) {
				for (ToolCallback cb : toolOptions.getToolCallbacks()) {
					callbackMap.put(cb.getToolDefinition().name(), cb);
				}
			}
			if (!CollectionUtils.isEmpty(toolOptions.getToolContext())) {
				toolContextMap = new HashMap<>(toolOptions.getToolContext());
			}
		}

		// ChatContext 不再在此处读取：工具执行过程中事件回流已自动把 assistant tool call 和 tool
		// response 投影到 MessageStore，YuemoToolCallingAdvisor.doBeforeStream 会直接从
		// chatContext.contextMessages() 重建 instructions，本方法无需读 ChatContext。
		// callbacks 注入由 SpringAiAgentStreamGateway 保证（fast-fail：未注入时下游
		// publishStepEnded 内 AdvisorConstants.streamCallbacks 取 null 会 NPE 暴露接线 bug）。

		// 3. 主线程捕获父 observation（从 reactor context 桥接，对齐 DefaultToolCallingManager）
		// 虚拟线程不自动继承 ThreadLocal，故主线程捕获后显式传给 executeOneTool
		final Observation parentObservation = ToolCallReactiveContextHolder.getContext()
			.getOrDefault(ObservationThreadLocalAccessor.KEY, null);

		// 4. 全并行执行每个 tool_call（对齐 opencode：同批次 tool_call 提交到虚拟线程池并行执行）
		// LLM 单轮发起的多个 tool_call 逻辑独立（协议层面并行语义），若需顺序依赖 LLM 会分多轮调用。
		// 单个工具异常不影响其他工具，executeOneTool 内部独立 try-catch 兜底。
		// 不设全局兜底超时：各工具（bash/skill/web/subagent）在各自执行器内配置必要的局部超时，
		// subagent 等长任务工具允许长时间执行，整体不设统一保险丝（对齐 opencode / claude code）。
		List<AssistantMessage.ToolCall> toolCalls = assistantMessage.getToolCalls();
		// toolContextMap 在上方可能被重新赋值，需捕获为 final 供 lambda 使用（callbackMap 是 effectively
		// final，无需额外捕获）
		final Map<String, Object> finalToolContextMap = toolContextMap;

		// 取消入口短路（缺口 G1 修复）：dispose 已发生时整批工具不执行、不投影（无 ToolStarted 即无
		// assistant toolCalls 进 MessageStore，天然无悬空配对问题）。抛 CancellationException 终止
		// Agent Loop 递归——订阅已取消，异常经 Flux 传播后被 Reactor 丢弃，不会发起下一轮 LLM 调用。
		CompletableFuture<Void> cancellation = AdvisorConstants.streamCancellation(finalToolContextMap);
		if (cancellation.isDone()) {
			log.info("[TOOL-MANAGER] 会话已取消，整批跳过 {} 个工具调用", toolCalls.size());
			throw new CancellationException("会话已取消，工具调用终止");
		}

		// 竞态修复：主线程先同步发完所有 onToolStart，再提交到虚拟线程池并行执行工具体。
		// 若改在虚拟线程内逐个发 onToolStart，并行执行时前一工具的结果事件（onToolSuccess→tool 消息）
		// 可能先于后一工具的 onToolStart 到达。MessageStore.appendAssistantToolCalls 依赖「同 step 的
		// ToolStarted 连续到达」按末尾消息合并 toolCalls，事件交错会把同一 step 拆成多条 assistant
		// 消息（消息分裂），故 onToolStart 必须在主线程一次性、按原顺序同步发出。
		for (AssistantMessage.ToolCall tc : toolCalls) {
			emitToolStart(finalToolContextMap, tc);
		}
		List<CompletableFuture<ToolCallOutcome>> futures = toolCalls.stream()
			.map(tc -> CompletableFuture.supplyAsync(
					() -> executeOneTool(callbackMap, finalToolContextMap, tc, parentObservation),
					TOOL_EXECUTION_EXECUTOR))
			.toList();

		// 按原始 toolCall 顺序收集结果（逐个 join 等待，等价于 allOf 屏障，但天然保持顺序）
		List<ToolCallOutcome> outcomes = futures.stream().map(CompletableFuture::join).toList();

		// join 后取消检查：取消发生在工具执行期间（工具已协作式收尾——shell 被杀快速返回，非协作工具
		// 自然完成）。turn 已由 wireCompletion 终结，跳过 publishStepEnded（迟到 onStepEnd 由编排层
		// 防护跳过），抛 CancellationException 阻止 handleToolCallRecursion 发起下一轮 LLM 调用。
		if (cancellation.isDone()) {
			log.info("[TOOL-MANAGER] 会话已取消，工具收尾后终止 Agent Loop（不发起下一轮 LLM 调用）");
			throw new CancellationException("会话已取消，工具调用终止");
		}

		// 5. 汇总 returnDirect（仅对找到回调的工具取 AND；并行异常隔离语义下，
		// 找不到回调的工具返回错误响应但不影响 returnDirect 计算）。
		Boolean returnDirect = null;
		for (ToolCallOutcome o : outcomes) {
			if (o.callbackFound()) {
				returnDirect = (returnDirect == null) ? o.returnDirect() : returnDirect && o.returnDirect();
			}
		}

		// 6. conversationHistory 直接返回空列表。
		// ponytail: Spring AI 父类 ToolCallingAdvisor 对 conversationHistory 有两个消费点：
		// (1) returnDirect=true 路径：ToolExecutionResult.buildGenerations 从最后一条
		// ToolResponseMessage 提取 responseData 返回客户端；
		// (2) returnDirect=false 路径：作为 nextInstructions 传给下一轮 internalStream，
		// 但 YuemoToolCallingAdvisor.doBeforeStream 无视入参 instructions、直接从
		// chatContext.contextMessages() 重建，故 conversationHistory 实际被丢弃。
		// 项目所有工具走默认 returnDirect=false（无任何工具配置 returnDirect=true），
		// 故 conversationHistory 永远走 (2) 被丢弃，此处返回空列表避免无谓的 ChatContext.messages()
		// 转换计算。天花板：若未来引入 returnDirect=true 的工具，需恢复从 chatContext.messages()
		// 转换（最后一条必为 ToolResponseMessage）以支撑 buildGenerations 提取 responseData。
		// List<Message> conversationHistory = List.of();

		// 有工具调用轮的 step 在此结束：调 callbacks.onStepEnd 让 application 层调 Session.endStep 产出
		// StepEnded（含 usage/finishReason）。
		// 无工具调用轮的 StepEnded 由 YuemoToolCallingAdvisor.doAfterStream 经 callbacks.onStepEnd
		// 回调产出，此处不重复。
		publishStepEnded(finalToolContextMap, chatResponse);

		return ToolExecutionResult.builder()
			// .conversationHistory(conversationHistory)
			.returnDirect(returnDirect != null && returnDirect)
			.build();
	}

	/**
	 * 经 {@link StreamCallbacks#onStepEnd} 回调 application 层，由其调 Session 聚合根产出 StepEnded 事件
	 * （从 {@link ToolContext} 取 {@link AdvisorConstants#CTX_STREAM_CALLBACKS}，从
	 * chatResponse 取 usage/finishReason；stepId 由领域层 {@code currentStep} 维护，不入参）。
	 * <p>
	 * 事件产生权归聚合根（DDD 原则）：本类不再直接 {@code new StepEnded} + {@code publisher.publish}， 而是经
	 * {@link StreamCallbacks} 端口回调 application 层，由 Session 聚合根统一产出事件。
	 * </p>
	 * <p>
	 * finish 兜底为 {@link FinishReason#TOOL_CALLS}：本方法只在有工具调用轮触发，LLM 触发 tool_calls 时
	 * finishReason 通常为 tool_calls；若 provider 返回 null/未知值，{@link StepMetadataExtractor}
	 * 可能返回 null，需兜底以满足 {@link StepEndContext} 非空约束。
	 * </p>
	 */
	private void publishStepEnded(Map<String, Object> toolContextMap, ChatResponse chatResponse) {
		StepMetadataExtractor meta = StepMetadataExtractor.from(chatResponse);
		StreamCallbacks callbacks = AdvisorConstants.streamCallbacks(toolContextMap);
		FinishReason finish = meta.finish() != null ? meta.finish() : FinishReason.TOOL_CALLS;
		callbacks.onStepEnd(new StepEndContext(finish, meta.cost(), meta.tokens(), List.of()));
	}

	/**
	 * 主线程同步发出单个 tool_call 的 ToolStarted 事件（从 {@link ToolContext} 取
	 * {@link AdvisorConstants#CTX_STREAM_CALLBACKS}）。
	 * <p>
	 * 在 {@link #executeToolCalls} 中于提交并行执行前，按原 tool_call 顺序对每个 tool 调用一次，保证同 step 的 多个
	 * ToolStarted 连续到达（竞态修复核心，见 {@link #executeToolCalls} 中关于消息分裂的说明）。
	 * </p>
	 * @param toolContextMap 共享工具上下文 Map
	 * @param toolCall 待注册的 tool_call
	 */
	private void emitToolStart(Map<String, Object> toolContextMap, AssistantMessage.ToolCall toolCall) {
		StreamCallbacks callbacks = AdvisorConstants.streamCallbacks(toolContextMap);
		String toolCallId = toolCall.id();
		String toolName = toolCall.name();
		String finalInputArguments = StringUtils.hasText(toolCall.arguments()) ? toolCall.arguments() : "{}";
		callbacks.onToolStart(
				new ToolStartContext(ToolCallId.of(toolCallId), toolName, parseArgsToMap(finalInputArguments), null));
	}

	/**
	 * 执行单个工具调用（线程安全，可并行调用）。
	 * <p>
	 * 最外层兜底 try-catch 确保任何异常都不逃逸，避免 {@code CompletableFuture} 异常完成导致 主线程逐个 {@code join} 抛
	 * {@code CompletionException} 中断整个 Agent Loop。
	 * </p>
	 * <p>
	 * observation 在虚拟线程内创建子 observation 包裹 {@code callback.call}，父 observation 通过显式参数传播，
	 * 对齐 {@link DefaultToolCallingManager} 的 observation
	 * 语义。{@link ToolExecutionException} 交 {@link ToolExecutionExceptionProcessor} 处理（对齐
	 * Default），其他异常由 observation 记录后交外层兜底。
	 * </p>
	 * <p>
	 * <b>工具事件回调</b>：onToolStart 由 {@link #emitToolStart} 在主线程预发（本方法不再重复）， 各失败分支的
	 * onToolFail 由本方法直接调 {@link StreamCallbacks} （从 ToolContext 取
	 * {@link AdvisorConstants#CTX_STREAM_CALLBACKS}）；正常执行路径的 onToolSuccess/onToolFail 由
	 * {@link DomainToolCallbackAdapter} 经 {@code ToolEventListener} 适配器 （在
	 * {@code ChatContextToolAdapter} 内构造）委托到 callbacks。
	 * </p>
	 * @param callbackMap 工具名 -> ToolCallback 映射
	 * @param toolContextMap 共享工具上下文 Map（本方法会复制副本，不修改原 Map）
	 * @param toolCall 待执行的工具调用
	 * @param parentObservation 主线程捕获的父 observation，用于虚拟线程内子 observation 挂载父级链路
	 * @return 工具调用结果（含响应文本与 returnDirect 标记）
	 */
	private ToolCallOutcome executeOneTool(Map<String, ToolCallback> callbackMap, Map<String, Object> toolContextMap,
			AssistantMessage.ToolCall toolCall, Observation parentObservation) {
		String toolCallId = toolCall.id();
		String toolName = toolCall.name();
		// 流式模式下参数可能为空，兜底为空 JSON（对齐 DefaultToolCallingManager）
		final String finalInputArguments = StringUtils.hasText(toolCall.arguments()) ? toolCall.arguments() : "{}";

		// 从 ToolContext 取 StreamCallbacks（由 SpringAiAgentStreamGateway 注入）。
		// 本方法直接调 callbacks.onToolFail，避免原 ToolEventListener 适配器在 onToolFail 上的 NOOP
		// 断层（适配器只委托 onToolSuccess/onToolFail；onToolStart 已由 emitToolStart 在主线程预发）。
		StreamCallbacks callbacks = AdvisorConstants.streamCallbacks(toolContextMap);

		try {
			ToolCallback resolvedCallback = callbackMap.get(toolName);

			// === 未注册工具早返回 ===
			// 在权限决策之前检查：未注册工具不应进入权限决策，更不应触发用户询问。
			// PermissionGuard 对 empty category 在 DEFAULT/ACCEPT_EDITS 模式返回 Ask，会调
			// callPermissionAsk 弹窗询问用户，但工具根本未注册--早返回避免无意义询问。
			if (resolvedCallback == null) {
				// 区分「合法隐藏工具未装载」与「真未注册」：工具在全局注册表存在（isKnownTool=true）但未注入
				// tools 数组时，按当前 ToolMode 引导 LLM 走正确的装载/中转路径；真未注册才报「未注册回调」。
				// 这避免隐藏工具模式下 LLM 直接 emit 未装载工具（如 SEARCH 模式直接调 WebFetch）时报裸错误，
				// 而是温和引导其先用 SearchTools/ExecuteExtraTool 正确调用。
				String errMsg;
				if (!callbacks.isKnownTool(toolName)) {
					// 全局注册表都不存在 → 真未注册
					errMsg = "工具 " + toolName + " 未注册回调";
				}
				else if (!callbacks.isAllowedTool(toolName)) {
					// 工具全局存在但不在当前会话白名单内（跨模式元工具 / 受限子 Agent 排除项）：
					// 白名单收窄后这些工具永远无法装载/中转，引导「先搜索」只会产生无效往返，明确提示不可用终止重试预期。
					errMsg = "工具 " + toolName + " 不在当前会话允许的工具列表内，不可用";
				}
				else {
					// 合法隐藏工具但未装载 → 按当前模式引导正确的装载/中转路径（有效路径）
					errMsg = callbacks.toolMode().directCallReminder(toolName);
				}
				log.warn("[TOOL-MANAGER] toolCallId={} tool={} {}", toolCallId, toolName, errMsg);
				// ToolStarted 已在 try 首行统一发出，此处仅补 onToolFail(失败) 事件
				ErrorInfo error = new ErrorInfo(errMsg, ToolResultCode.EXECUTION_FAILED.code(), null,
						ToolResultCode.EXECUTION_FAILED.retryable());
				callbacks.onToolFail(new ToolFailContext(ToolCallId.of(toolCallId), toolName, error, null));
				return new ToolCallOutcome(new ToolResponseMessage.ToolResponse(toolCallId, toolName, errMsg), false,
						false);
			}

			// === 工具执行门禁 ===
			// 权限决策+白名单检查+路径安全预检查+权限询问全部由 application 层 onToolGate 编排，
			// infra 层仅负责数据提取（permissionInput / toolPath / toolCategory）。
			// 对齐 "Spring AI 只管 LLM 产生数据 + 回调通知领域" 的隔离原则。
			String permissionInput = resolvePermissionInput(resolvedCallback, finalInputArguments);
			String toolPath = resolveToolPath(resolvedCallback, finalInputArguments);
			Optional<ToolCategory> toolCategory = resolveToolCategory(resolvedCallback);
			ToolGateResult gate = callbacks.onToolGate(toolCallId, toolName, finalInputArguments, permissionInput,
					toolPath, toolCategory);
			if (gate instanceof ToolGateResult.Deny deny) {
				String errMsg = "权限拒绝: " + deny.reason() + " [errorCode=" + deny.errorCode() + "]";
				ErrorInfo error = new ErrorInfo(deny.reason(), ToolResultCode.PERMISSION_DENIED.code(), null,
						ToolResultCode.PERMISSION_DENIED.retryable());
				callbacks.onToolFail(new ToolFailContext(ToolCallId.of(toolCallId), toolName, error, null));
				return new ToolCallOutcome(new ToolResponseMessage.ToolResponse(toolCallId, toolName, errMsg), false,
						false);
			}

			// 为每个工具调用创建独立的 toolContext 副本，避免并行执行时共享 Map 的线程安全问题
			Map<String, Object> perCallContext = new HashMap<>(toolContextMap);
			perCallContext.put(ToolContextKeys.TOOL_CALL_ID_KEY, toolCallId);
			ToolContext toolContext = new ToolContext(perCallContext);

			// observation 包裹 callback.call（对齐 DefaultToolCallingManager）
			// 父 observation 通过显式参数传播到虚拟线程，弥补 ThreadLocal 不自动跨虚拟线程传播的限制
			ToolCallingObservationContext observationContext = ToolCallingObservationContext.builder()
				.toolDefinition(resolvedCallback.getToolDefinition())
				.toolMetadata(resolvedCallback.getToolMetadata())
				.toolCallId(toolCallId)
				.toolType(toolCall.type())
				.toolCallArguments(finalInputArguments)
				.build();

			String result = ToolCallingObservationDocumentation.TOOL_CALL
				.observation(this.observationConvention, DEFAULT_OBSERVATION_CONVENTION, () -> observationContext,
						this.observationRegistry)
				.parentObservation(parentObservation)
				.observe(() -> {
					String toolResult;
					try {
						toolResult = resolvedCallback.call(finalInputArguments, toolContext);
					}
					catch (ToolExecutionException ex) {
						toolResult = this.toolExecutionExceptionProcessor.process(ex);
					}
					observationContext.setToolCallResult(toolResult);
					return toolResult;
				});

			return new ToolCallOutcome(
					new ToolResponseMessage.ToolResponse(toolCallId, toolName, result != null ? result : ""),
					resolvedCallback.getToolMetadata().returnDirect(), true);
		}
		catch (Exception e) {
			log.error("[TOOL-MANAGER] toolCallId={} tool={} 执行过程意外异常（兜底捕获）", toolCallId, toolName, e);
			String errMsg = "工具执行意外失败: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
			// ToolStarted 已在 try 首行统一发出，此处仅补 onToolFail 兜底
			// 正常 callback.call 内部异常已由 DomainToolCallbackAdapter 上报 onToolFail，这里仅覆盖框架层异常
			String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
			ErrorInfo error = new ErrorInfo(msg, ToolResultCode.EXECUTION_FAILED.code(), null,
					ToolResultCode.EXECUTION_FAILED.retryable());
			callbacks.onToolFail(new ToolFailContext(ToolCallId.of(toolCallId), toolName, error, null));
			return new ToolCallOutcome(new ToolResponseMessage.ToolResponse(toolCallId, toolName, errMsg), false,
					false);
		}
	}

	/**
	 * 从 ToolContext 提取权限规则匹配输入（如 file_path、command）。
	 * <p>
	 * callback 是 {@link YuemoToolCallback} 时调用其
	 * {@link YuemoToolCallback#extractPermissionInput} 提取 匹配字符串；其他 callback 返回 null（仅按工具名
	 * permission 匹配）。
	 * </p>
	 * <p>
	 * 内置工具（{@link DomainToolCallbackAdapter}）从强类型 {@code ToolInput} 提取； MCP 工具
	 * （{@link com.yuemo.ai.chat.infrastructure.ai.mcp.McpToolCallbackWrapper}）inputSchema
	 * 动态， 返回 null。
	 * </p>
	 */
	private static String resolvePermissionInput(ToolCallback callback, String inputJson) {
		if (callback instanceof YuemoToolCallback yuemoTool) {
			return yuemoTool.extractPermissionInput(inputJson);
		}
		return null;
	}

	/**
	 * 从 callback 提取文件系统路径（供路径安全预检查）。 callback 是 {@link YuemoToolCallback} 时返回工具路径； 其他
	 * callback 返回 null。
	 */
	private static String resolveToolPath(ToolCallback callback, String inputJson) {
		if (callback instanceof YuemoToolCallback yuemoTool) {
			return yuemoTool.extractToolPath(inputJson);
		}
		return null;
	}

	/**
	 * 从 callback 提取 ToolCategory。callback 是 {@link YuemoToolCallback} 时返回其
	 * {@link YuemoToolCallback#toolCategory()}， 否则返回 empty（按未识别处理--PLAN 模式 Deny，其他模式
	 * Ask）。
	 * <p>
	 * 内置工具 ({@link DomainToolCallbackAdapter}) 总返回非 null（{@code ToolType.category} 有值）；
	 * MCP 工具 ({@link com.yuemo.ai.chat.infrastructure.ai.mcp.McpToolCallbackWrapper}) 基于
	 * MCP {@code ToolAnnotations} hints 推断，annotations 未声明时返回 null。
	 * </p>
	 */
	private static Optional<ToolCategory> resolveToolCategory(ToolCallback callback) {
		if (callback instanceof YuemoToolCallback yuemoTool) {
			ToolCategory category = yuemoTool.toolCategory();
			return category != null ? Optional.of(category) : Optional.empty();
		}
		return Optional.empty();
	}

	/**
	 * 将工具入参 JSON 字符串解析为 Map，供 {@link ToolStartContext} 携带。
	 * <p>
	 * null/blank/解析失败时返回空 Map（不阻塞 ToolStarted 事件推送）。 对齐
	 * {@code DomainToolCallbackAdapter.call} 的容错策略：解析失败仅记录 warn，让工具执行流程继续。
	 * </p>
	 * @param argsJson 工具入参 JSON 字符串（LLM tool_call.arguments 原值）
	 * @return 解析后的入参 Map（空 Map 表示无入参或解析失败）
	 */
	private Map<String, Object> parseArgsToMap(String argsJson) {
		if (argsJson == null || argsJson.isBlank()) {
			return Map.of();
		}
		try {
			@SuppressWarnings("unchecked")
			Map<String, Object> result = JacksonUtils.getDefaultJsonMapper().readValue(argsJson, Map.class);
			return result != null ? result : Map.of();
		}
		catch (Exception e) {
			// 额外日志：异步记录 LLM 原始工具入参与报错现场（与主日志隔离，供排障），不阻塞本线程
			extraLogPort.record(ParallelToolCallingManager.class, "parseArgsToMap",
					"解析工具入参 JSON 失败: error=" + e.getMessage() + ", argsJson=" + argsJson);
			log.warn("[TOOL-MANAGER] 解析工具入参 JSON 失败，返回空 Map: {}", e.getMessage());
			return Map.of();
		}
	}

	/** 单个工具调用结果值对象 */
	private record ToolCallOutcome(ToolResponseMessage.ToolResponse response, boolean returnDirect,
			boolean callbackFound) {
	}

}
