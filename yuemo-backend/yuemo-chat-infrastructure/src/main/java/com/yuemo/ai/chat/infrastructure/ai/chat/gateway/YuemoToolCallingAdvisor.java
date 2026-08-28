package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.session.TurnEndReason;
import com.yuemo.ai.chat.domain.model.session.usage.FinishReason;
import com.yuemo.ai.chat.domain.port.gateway.ChatSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepEndContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepStartResult;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolTruncateContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * 承载 step 级事件边界管理 + ChatContext 压缩触发与 instructions 重建的 {@link ToolCallingAdvisor} 子类。
 * <p>
 * <b>阶段 5 职责收敛</b>：本类退化为"Spring AI 适配 + 端口触发器"，业务决策权全部回到 application 层：
 * </p>
 * <ol>
 * <li>step 边界触发：经 {@link StreamCallbacks#onStepStart} / {@link StreamCallbacks#onStepEnd} 回调 application
 * 层，由 {@code OrchestratorStreamCallbacks} 调 {@code Session.startStep}/{@code endStep} 产出事件；
 * 达到 step 上限时依据返回的 {@link StepStartResult#endReason()} 设置 tool_choice=none 让 LLM 输出最终文本</li>
 * <li>压缩自主触发：{@code OrchestratorStreamCallbacks.onStepStart} 内部调
 * {@code ChatContext.maybeCompact} 执行压缩决策（advisor 不感知压缩逻辑）</li>
 * <li>LLM 输出截断检测：finish=length/pause_turn 且含 tool call 时一律截断不执行（含完整与残缺），
 * 逐个经 {@link StreamCallbacks#onToolTruncate} 产出 ToolTruncated，并调
 * {@link StreamCallbacks#onOutputTruncated} 标记 turn 终结原因 OUTPUT_TRUNCATED</li>
 * <li>instructions 重建：从 {@code ChatContext.contextMessages()} 取的领域消息列表经
 * {@code ChatContextMessageConverter} 转换为 Spring AI Message 列表</li>
 * </ol>
 * <p>
 * 本类不再持有 {@code EventPublisher}，不再直接 {@code new} 事件 + {@code publisher.publish}。
 * 压缩回调实现（CompactionStarted/Delta/Ended 事件推送）已迁移到
 * {@code OrchestratorStreamCallbacks.buildCompactionCallbacks}。ContextUpdated 推送也已迁移到
 * {@code OrchestratorStreamCallbacks.publishContextUpdated}。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["doBeforeStream"] --> S["callbacks.onStepStart → Session.startStep 产出 StepStarted"]
 *     S --> B["从 context 取 ChatContext"]
 *     B --> C["OrchestratorStreamCallbacks.onStepStart 内 ChatContext.maybeCompact（advisor 不感知）"]
 *     C --> D["ChatContextMessageConverter.toSpringAiMessages"]
 *     D --> E["构造新 ChatClientRequest"]
 *     E --> F["SessionEventStreamAdvisor: chunk 流式事件"]
 *     F --> G["doAfterStream"]
 *     G --> H{"hasToolCalls?"}
 *     H -->|"否"| I["callbacks.onStepEnd → Session.endStep 产出 StepEnded"]
 *     H -->|"是"| J["ParallelToolCallingManager.executeToolCalls 调 callbacks.onStepEnd"]
 * ```
 * @formatter:on
 *
 * @author yuemo
 */
@Slf4j
@Component
public class YuemoToolCallingAdvisor extends ToolCallingAdvisor {

	/** tool_choice=none：达到 step 上限时让 LLM 停止工具调用、输出最终文本（OpenAI 兼容协议取值） */
	private static final String TOOL_CHOICE_NONE = "none";

	private final ChatContextToolAdapter toolAdapter;

	private final ChatContextMessageConverter converter;

	private final ChatSettingsProvider chatSettingsProvider;

	public YuemoToolCallingAdvisor(ToolCallingManager toolCallingManager, ChatContextToolAdapter toolAdapter,
			ChatContextMessageConverter converter, ChatSettingsProvider chatSettingsProvider) {
		super(toolCallingManager, DEFAULT_TOOL_EXECUTION_ELIGIBILITY_CHECKER,
				AdvisorConstants.COMPACTING_TOOL_CALLING_ADVISOR_ORDER, true);
		this.toolAdapter = toolAdapter;
		this.converter = converter;
		this.chatSettingsProvider = chatSettingsProvider;
	}

	@Override
	protected ChatClientRequest doInitializeLoopStream(ChatClientRequest chatClientRequest,
			StreamAdvisorChain streamAdvisorChain) {
		return chatClientRequest;
	}

	@Override
	protected ChatClientRequest doBeforeStream(ChatClientRequest chatClientRequest,
			StreamAdvisorChain streamAdvisorChain) {
		// 开启 step：onStepStart 返回 StepStartResult（stepId + turn 终结原因），
		// 达到 step 上限时 endReason=STEP_LIMIT_REACHED，据此设置 tool_choice=none
		// TODO:现在 openStep的时候动态加载skills,agents等，也就是说执行过程中如果这些东西变化了，那么就会使k-v 缓存失效
		// 如果不动态加载那么执行过程中新增的skills，agents本turn无效，这个主要看关注点，如果关注立刻生效则在这里判断
		// 如果关注turn级固定则在 @Link doInitializeLoopStream()
		// 判断，如果session级固定则需要在session创建的时候在mate
		// 里面新增session级固定的内容。
		StepStartResult stepStart = openStep(chatClientRequest);
		boolean reachStepLimit = stepStart != null && stepStart.endReason() == TurnEndReason.STEP_LIMIT_REACHED;
		// 消息拼装作为领域规则内聚在 ChatContext.contextMessages()，advisor 只取 List<ChatContextMessage>
		// 交给转换器做纯角色转换，不把 ChatContext 整体暴露给 Spring AI
		StreamCallbacks callbacks = AdvisorConstants.streamCallbacks(chatClientRequest.context());
		List<ChatContextMessage> contextMessages = callbacks.currentContextMessages();
		// 推理内容回传 gate：由当前模型的 pushReasoningToLlm 配置开关决定（默认关闭）。
		// 转换器仅对 assistant 带 toolCalls 且携带推理内容的消息写入 metadata，纯文本回复轮不受影响。
		boolean pushReasoning = resolvePushReasoning(callbacks);
		// 转换器为 Spring bean，经构造注入；sessionId 用于 base64 媒体按 mediaId 读取会话媒体目录
		List<Message> instructions = converter.toSpringAiMessages(contextMessages, callbacks.currentSessionId(),
				pushReasoning);
		// tools 数组在 chatStream 开始时经 .tools() 固定注入一次，由 Spring AI 合并进 prompt options，
		// 此处仅复用 originalOptions（含 toolCallbacks/toolContext）。ALL/HIDDEN 模式下 tools 前缀冻结
		// （tools -> system -> messages 不失效，KV 缓存命中）。
		// SEARCH 模式：把 ChatContext 已记录的动态工具（SearchTools 发现后经 recordDynamicToolNames 记录）
		// 物化为 ToolCallback 追加到 tools 数组，让 LLM 本 step 直接调用。动态工具一旦记录即跨 step/turn
		// 保持，doBeforeStream 每次从 ChatContext 读取合并，与固定工具去重后注入。
		ChatOptions originalOptions = chatClientRequest.prompt().getOptions();
		ChatOptions effectiveOptions = withDynamicToolsMerged(originalOptions, callbacks);
		effectiveOptions = reachStepLimit ? withToolChoiceNone(effectiveOptions) : effectiveOptions;
		if (reachStepLimit) {
			log.info("[SESSION] 达到 step 上限，本 step 设置 tool_choice=none 让 LLM 输出最终文本");
		}
		return ChatClientRequest.builder()
			.prompt(new Prompt(instructions, effectiveOptions))
			.context(chatClientRequest.context())
			.build();
	}

	/**
	 * 计算「推理内容回传」gate：当前模型是否应把上一轮推理内容回传给 LLM。
	 * <p>
	 * 判定仅由 {@code pushReasoningToLlm} 配置开关决定（默认关闭）；未匹配到当前模型定义时按 false（保守，
	 * 不回传推理内容，等价于既有行为）。DeepSeek/Kimi 等思考模型开启推理时必须回传，需在配置里显式开启本开关。
	 * </p>
	 * @param callbacks 当前会话回调（经 {@code currentModelSelector()} 获取本次所使用的模型）
	 * @return 是否启用推理内容回传
	 */
	private boolean resolvePushReasoning(StreamCallbacks callbacks) {
		return chatSettingsProvider.load()
			.findModelDefinition(callbacks.currentModelSelector())
			.map(def -> def.pushReasoningToLlm())
			.orElse(false);
	}

	/**
	 * 合并 ChatContext 记录的动态工具到 options 的 toolCallbacks。
	 * <p>
	 * <b>仅 SEARCH 模式才会修改 tools 数组</b>：先经 {@link StreamCallbacks#toolMode()} 显式判断模式，非
	 * SEARCH （ALL/HIDDEN）直接原样返回 options，保持 tools 前缀冻结（KV 缓存不失效）。
	 * </p>
	 * <p>
	 * <b>合并规则回归领域对象 ToolStore</b>：本方法不再自行「去重 + 追加末尾」，而是从
	 * {@link StreamCallbacks#resolveLoadedToolNames()} 一次性取 ToolStore 的完整已加载名单（固定在前 +
	 * 动态装载按搜索顺序在后，去重由 LinkedHashSet 保证），整体物化为 {@code ToolCallback} 数组替换
	 * toolCallbacks。顺序稳定 → 每轮 LLM 调用的 tools 前缀命中 KV 缓存；重启后从 session 预装载名单、 SearchTools
	 * 发现即记录，顺序由 ToolStore 统一维护，不再分散在 advisor。
	 * </p>
	 * @param options 原始 ChatOptions（含 .tools() 固定注入的 toolCallbacks）
	 * @param callbacks StreamCallbacks 端口（经 toolMode 判定模式、resolveLoadedToolNames 查询完整名单）
	 * @return 合并动态工具后的 options（非 SEARCH 模式或无已加载工具时原样返回）
	 */
	private ChatOptions withDynamicToolsMerged(ChatOptions options, StreamCallbacks callbacks) {
		// 仅 SEARCH 模式需要修改 tools 数组；ALL/HIDDEN 直接返回，冻结 tools 前缀
		if (callbacks.toolMode() != ToolMode.SEARCH
				|| !(options instanceof ToolCallingChatOptions toolCallingOptions)) {
			return options;
		}
		// 合并规则（去重 + 保序 + 是否已加载判定）内聚在 ToolStore：取完整已加载名单整体物化替换
		Set<String> loadedNames = callbacks.resolveLoadedToolNames();
		if (loadedNames.isEmpty()) {
			return options;
		}
		List<ToolCallback> merged = List.of(toolAdapter.toTools(loadedNames));
		log.info("[SESSION] SEARCH 模式注入 {} 个已加载工具到 tools 数组", merged.size());
		return toolCallingOptions.mutate().toolCallbacks(merged).build();
	}

	@Override
	protected ChatClientResponse doAfterStream(ChatClientResponse chatClientResponse,
			StreamAdvisorChain streamAdvisorChain) {
		// 取消防护（缺口 G4 修复）：令牌已点亮（dispose 已发生）时剥离 tool calls，让父类判定无工具
		// 调用退出 Agent Loop——取消后不再发起下一轮 LLM 调用（对齐 filterTruncatedToolCallsIfNeeded
		// 的「干净退出」模式）。覆盖窗口：LLM 聚合完成后、工具提交前的取消。
		chatClientResponse = stripToolCallsIfCancelled(chatClientResponse);

		// doAfterStream 在聚合完成后、判断 isToolCall 之前触发，能拿到完整的 aggregatedResponse。
		// 仅当无 tool call 时调 callbacks.onStepEnd 让 application 层调 Session.endStep 产出
		// StepEnded
		// （step 以 LLM 直接答完结束）。有 tool call 的轮不在此调——由
		// ParallelToolCallingManager.executeToolCalls 在工具执行完成后回调，避免重复。
		ChatResponse chatResponse = chatClientResponse.chatResponse();

		// 截断检测：finish=length/pause_turn 时，模型可能发出残缺 tool call（arguments 空串或非合法 JSON）。
		// 残缺 tool call 若进入 ChatContext 会导致下一轮 LLM 请求 400（arguments 非合法 JSON）。
		// 用户已确认：截断且含 tool call 时一律截断不执行（含完整与残缺），逐个经 callbacks.onToolTruncate 产出
		// ToolTruncated 事件（落盘但不进 ChatContext），并调 callbacks.onOutputTruncated 标记 turn 终结原因
		// OUTPUT_TRUNCATED，构造无 tool call 的干净 ChatResponse 退出工具调用循环。
		ChatClientResponse filteredResponse = filterTruncatedToolCallsIfNeeded(chatClientResponse, chatResponse);

		ChatResponse effectiveResponse = filteredResponse.chatResponse();
		boolean hasToolCalls = effectiveResponse != null && effectiveResponse.hasToolCalls();
		if (hasToolCalls) {
			return filteredResponse;
		}
		// 无工具调用：step 结束，调 callbacks.onStepEnd 让 application 层调 Session.endStep 产出
		// StepEnded
		StreamCallbacks callbacks = AdvisorConstants.streamCallbacks(filteredResponse.context());
		StepMetadataExtractor meta = StepMetadataExtractor.from(filteredResponse);
		callbacks.onStepEnd(new StepEndContext(meta.finish(), meta.cost(), meta.tokens(), List.of()));
		return filteredResponse;
	}

	/**
	 * 取消时剥离 tool calls。
	 * <p>
	 * 复用 {@link #filterTruncatedToolCallsIfNeeded} 的「干净 ChatResponse」构造模式：保留
	 * content/metadata/media（reasoning_content 等扩展字段寄存在 metadata，必须显式复制），仅去掉
	 * toolCalls。剥离后父类 {@code isToolCall} 判定为 false，走
	 * {@code doFinalizeLoopStream(Flux.empty())} 退出循环（信号被已取消的订阅丢弃，无副作用）。
	 * </p>
	 */
	private ChatClientResponse stripToolCallsIfCancelled(ChatClientResponse chatClientResponse) {
		ChatResponse chatResponse = chatClientResponse.chatResponse();
		if (chatResponse == null || chatResponse.getResult() == null || chatResponse.getResult().getOutput() == null
				|| !chatResponse.getResult().getOutput().hasToolCalls()) {
			return chatClientResponse;
		}
		CompletableFuture<Void> cancellation = AdvisorConstants.streamCancellation(chatClientResponse.context());
		if (!cancellation.isDone()) {
			return chatClientResponse;
		}
		log.info("[SESSION] 会话已取消，剥离本轮 {} 个 tool call（不执行、不发起下一轮 LLM 调用）",
				chatResponse.getResult().getOutput().getToolCalls().size());
		AssistantMessage assistantMessage = chatResponse.getResult().getOutput();
		AssistantMessage filteredMessage = AssistantMessage.builder()
			.content(assistantMessage.getText())
			.properties(assistantMessage.getMetadata())
			.media(assistantMessage.getMedia())
			.build();
		ChatResponse filteredChatResponse = ChatResponse.builder()
			.from(chatResponse)
			.generations(List.of(new Generation(filteredMessage, chatResponse.getResult().getMetadata())))
			.build();
		return chatClientResponse.mutate().chatResponse(filteredChatResponse).build();
	}

	/**
	 * 截断检测与 tool call 全量过滤（turn 级终结）。
	 * <p>
	 * 当 LLM 因 {@code finish_reason=length}（max_tokens 截断）或 {@code pause_turn}（Anthropic
	 * 暂停）输出被截断时：<b>无条件</b>调 {@link StreamCallbacks#onOutputTruncated} 标记 turn 终结原因
	 * OUTPUT_TRUNCATED（含纯文本截断无 tool call 的场景），使前端统一依据
	 * {@code TurnEnded.endReason=output_truncated} 显示"继续"按钮，不再依赖 finish 字段。
	 * </p>
	 * <p>
	 * 截断且含 tool call 时，本轮工具一律不执行（含完整与残缺的 tool call），原因：
	 * </p>
	 * <ol>
	 * <li>残缺 tool call（arguments 空串/非合法 JSON）若进入 ChatContext 会导致下一轮 LLM 请求 400</li>
	 * <li>完整 tool call 在截断场景下继续执行会造成"执行了但上下文不完整"的语义混乱，用户已确认一律截断</li>
	 * <li>对全部 tool call 逐个经 callbacks.onToolTruncate 产出 ToolTruncated 事件（落盘但不进
	 * ChatContext）</li>
	 * </ol>
	 * <p>
	 * 过滤后返回无 tool call 的干净 ChatResponse，父类判定无 tool call 退出工具调用循环并走 {@code doAfterStream}
	 * 的 onStepEnd 收尾（截断场景 step 不进入工具执行链路）。
	 * </p>
	 * @param chatClientResponse 原始响应
	 * @param chatResponse 原始 ChatResponse（已从 chatClientResponse 取出，避免重复取）
	 * @return 过滤后的响应（若无截断则原样返回；截断无 tool call 时仅标记截断原因，响应原样返回）
	 */
	private ChatClientResponse filterTruncatedToolCallsIfNeeded(ChatClientResponse chatClientResponse,
			ChatResponse chatResponse) {
		if (chatResponse == null || chatResponse.getResult() == null) {
			return chatClientResponse;
		}
		String rawFinishReason = chatResponse.getResult().getMetadata().getFinishReason();
		FinishReason finish = FinishReason.fromApiReason(rawFinishReason);
		// 仅截断信号需要处理（LENGTH=max_tokens 截断，PAUSE_TURN=Anthropic 暂停）
		if (finish != FinishReason.LENGTH && finish != FinishReason.PAUSE_TURN) {
			return chatClientResponse;
		}
		StreamCallbacks callbacks = AdvisorConstants.streamCallbacks(chatClientResponse.context());
		// 无条件标记 turn 终结原因 OUTPUT_TRUNCATED（含纯文本截断无 tool call 场景）
		callbacks.onOutputTruncated();
		log.warn("[SESSION] LLM 输出截断 finish={}，标记 turn 终结原因 OUTPUT_TRUNCATED", rawFinishReason);
		AssistantMessage assistantMessage = chatResponse.getResult().getOutput();
		if (assistantMessage == null || !assistantMessage.hasToolCalls()) {
			// 纯文本截断（无 tool call）：仅标记截断原因，不构造过滤响应，step 由 doAfterStream 正常收尾
			return chatClientResponse;
		}
		// 截断 + 含 tool call：全部 tool call 一律不执行（含完整与残缺），逐个产出 ToolTruncated
		for (AssistantMessage.ToolCall tc : assistantMessage.getToolCalls()) {
			// stepId 经 callbacks.currentStepId() 查询（工具执行时 step 未结束）
			callbacks.onToolTruncate(new ToolTruncateContext(ToolCallId.of(tc.id()), tc.name(), tc.arguments(),
					rawFinishReason, finish.desc()));
		}
		log.warn("[SESSION] LLM 输出截断 finish={}，截断 {} 个 tool call（一律不执行）", rawFinishReason,
				assistantMessage.getToolCalls().size());
		// 构造无 tool call 的干净 AssistantMessage（保留原 content/metadata/media）
		// 必须显式复制 metadata——reasoning_content 等扩展字段寄存在 AbstractMessage.metadata 中，
		// Builder 没有 from(AssistantMessage)，只调 content+toolCalls 会丢失全部扩展字段
		AssistantMessage filteredMessage = AssistantMessage.builder()
			.content(assistantMessage.getText())
			.properties(assistantMessage.getMetadata())
			.media(assistantMessage.getMedia())
			.build();
		// 构造过滤后的 Generation（保留原 metadata 含 finish_reason）
		ChatGenerationMetadata metadata = chatResponse.getResult().getMetadata();
		Generation filteredGeneration = new Generation(filteredMessage, metadata);
		// 构造过滤后的 ChatResponse（保留原 response metadata 含 usage）
		ChatResponse filteredChatResponse = ChatResponse.builder()
			.from(chatResponse)
			.generations(List.of(filteredGeneration))
			.build();
		return chatClientResponse.mutate().chatResponse(filteredChatResponse).build();
	}

	/**
	 * 复制 options 并设置 tool_choice=none。
	 * <p>
	 * OpenAI 兼容模型（{@code YuemoOpenAiChatModel}）的 toolChoice 是 {@link OpenAiChatOptions}
	 * 专属字段， 经 mutate() 全量复制后仅覆盖 toolChoice，保留 model/apiKey/extraBody 等原配置。 tool_choice 属
	 * API 请求参数，不参与 tools/system/messages 前缀内容，不影响 LLM 端 KV 缓存命中。
	 * </p>
	 */
	private static ChatOptions withToolChoiceNone(ChatOptions options) {
		if (options instanceof OpenAiChatOptions openAiOptions) {
			return openAiOptions.mutate().toolChoice(TOOL_CHOICE_NONE).build();
		}
		log.warn("[SESSION] 非 OpenAiChatOptions（{}），无法设置 tool_choice=none", options.getClass().getSimpleName());
		return options;
	}

	// ============ 私有辅助 ============

	/**
	 * 调 callbacks.onStepStart 让 application 层调 Session.startStep 产出 StepStarted 事件，并返回
	 * step 开启结果。
	 * <p>
	 * 裸调：不携带 stepId/turnId/agent/model —— 这些由 {@code Session.currentTurn}/
	 * {@code Turn.currentStep} 维护，application 层实现内部调
	 * {@code session.startStep}（agent/model 从 {@code currentTurn.agentSnapshot} 取）分配
	 * stepId 并创建 per-step Handler。advisor 不感知领域概念。
	 * </p>
	 * @return {@link StepStartResult}（stepId + 达到 step 上限时的 turn 终结原因）；advisor 据此设置
	 * tool_choice=none
	 */
	private StepStartResult openStep(ChatClientRequest request) {
		StreamCallbacks callbacks = AdvisorConstants.streamCallbacks(request.context());
		return callbacks.onStepStart();
	}

}
