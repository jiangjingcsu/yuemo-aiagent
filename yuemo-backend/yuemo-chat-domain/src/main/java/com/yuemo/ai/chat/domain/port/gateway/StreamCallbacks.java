package com.yuemo.ai.chat.domain.port.gateway;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.configuration.TodoItem;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.SnapshotId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.executor.SubagentResult;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepEndContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepFailContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepRetryContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepStartResult;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolFailContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolStartContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolSuccessContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolTruncateContext;

/**
 * 流式调用统一回调契约 —— infrastructure 层 advisor 与 application 层之间的桥梁。
 * <p>
 * 将 advisor 链的所有回调（step 边界、工具生命周期、文本/推理流式增量）收敛为单一接口，
 * application 层实现分发到 {@code MessageStreamHandler}（流式聚合 + TTS 编排）与 {@code Session} 聚合根命令方法。
 * </p>
 * <p>
 * <b>单一接口 + default 空实现</b>：实现者只需覆写关心的方法，未覆写的方法默认空操作。
 * 避免为每类回调定义独立接口带来的接口爆炸。
 * </p>
 * <p>
 * <b>零 Spring AI 依赖</b>：本接口及其 context record 不引用任何 {@code org.springframework.ai.*} 类型，
 * 由 infrastructure 层 advisor 负责将 Spring AI 事件转换为本接口的回调调用。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Advisor as infra advisor
 *     participant Callbacks as StreamCallbacks
 *     participant Impl as OrchestratorStreamCallbacks
 *     participant Handler as MessageStreamHandler
 *     participant Sess as Session 聚合根
 *
 *     Note over Advisor: 每轮 LLM 调用前
 *     Advisor->>Callbacks: onStepStart(ctx)
 *     Callbacks->>Impl: 调实现
 *     Impl->>Sess: startStep(agent, model)
 *     Impl->>Handler: 创建 per-step Handler
 *
 *     Note over Advisor: LLM 流式输出 chunk
 *     Advisor->>Callbacks: onTextDelta(delta)
 *     Callbacks->>Impl: 调实现
 *     Impl->>Handler: onTextDelta(delta)
 *     Handler->>Handler: 产出 TextDelta + TTS 触发判断
 *
 *     Note over Advisor: LLM 输出结束
 *     Advisor->>Callbacks: onTextComplete()
 *     Callbacks->>Impl: 调实现
 *     Impl->>Handler: completeText()
 *     Handler->>Sess: completeText(stepId, fullText)
 *
 *     Note over Advisor: 每轮 LLM 调用后
 *     Advisor->>Callbacks: onStepEnd(ctx)
 *     Callbacks->>Impl: 调实现
 *     Impl->>Sess: endStep(stepId, finish, cost, tokens, files)
 * ```
 * @formatter:on
 *
 * @author yuemo
 */
public interface StreamCallbacks {

	/**
	 * 开启新 step（每轮 LLM 调用前触发）。
	 * <p>
	 * 裸调：不携带 stepId/turnId/agent/model —— 这些由领域层 {@code currentStep}/{@code currentTurn}
	 * 维护，application 层实现内部调 {@code session.startStep} 分配 stepId 并创建 per-step Handler。
	 * </p>
	 * @return {@link StepStartResult}：含聚合根分配的 stepId 与 step 开启时触发的 turn 终结原因 （达到 step
	 * 上限时为
	 * {@link com.yuemo.ai.chat.domain.model.session.TurnEndReason#STEP_LIMIT_REACHED}，
	 * 正常开启为 null）；advisor 据此判断是否设置 tool_choice=none
	 */
	default StepStartResult onStepStart() {
		return null;
	}

	/**
	 * 获取当前会话的 LLM 上下文消息列表（per-request 唯一事实源）。
	 * <p>
	 * 由 advisor 在 doBeforeStream 重建 Spring AI instructions 时通过端口回调获取，替代原从 context Map 按
	 * {@code CTX_CHAT_CONTEXT} 魔法 key 取 ChatContext 的技术耦合。消息拼装规则（system 段合并 + 消息 历史 +
	 * 动态附件）内聚在 ChatContext 聚合根内，本端口只返回拼装结果 {@code List<ChatContextMessage>}，不暴露
	 * ChatContext 聚合根本身——对齐 ChatContext 自身定义的 "外部不得直接持有其引用或调用其方法" 聚合根边界。
	 * </p>
	 * <p>
	 * infra 层拿到消息列表后经 {@code ChatContextMessageConverter} 转为 Spring AI Message。 对齐
	 * "Spring AI 只管 LLM 产生数据 + 回调通知领域" 的隔离原则（advisor 只依赖端口，不依赖 context 魔法传参）。
	 * </p>
	 * @return 当前会话的 LLM 上下文消息列表；未实现/自检场景返回空列表
	 */
	default List<ChatContextMessage> currentContextMessages() {
		return List.of();
	}

	/**
	 * 获取当前已可调用的工具名集合（固定在前 + 动态装载保序在后，单一事实源）。
	 * <p>
	 * 由编排层从 ChatContext 内聚的 ToolStore 读取（{@code loadedToolNames}），返回「最终应注入 tools 数组」的
	 * 完整保序名单：固定工具在前、搜索模式动态装载工具按装载顺序在后，去重由 ToolStore 保证（LinkedHashSet）。 供编排层在
	 * {@code chatStream} 初始注入与 advisor 在每轮 LLM 调用前整体物化为 {@code ToolCallback} 数组放入
	 * ChatOptions ——工具的「是否已加载」判定、去重与加载顺序规则完全内聚在领域对象 ToolStore，调用方不再自行拼接去重。
	 * </p>
	 * @return 已加载工具名集合（固定在前 + 动态保序在后）；未实现/自检场景返回空集合
	 */
	default Set<String> resolveLoadedToolNames() {
		return Set.of();
	}

	/**
	 * 判断指定工具名是否已可调用（固定注入 或 搜索模式动态装载）。
	 * <p>
	 * 单一事实源：编排层实现为 {@code chatContext.isLoadedTool(toolName)}，即 ToolStore 已加载集（固定 ∪ 动态）的
	 * 端口化暴露。供 SearchTools/SearchExtraTools/ExecuteExtraTool 判断目标工具是否已加载（已加载则提示直接调用、
	 * 勿中转/勿重复发现），避免 infra 层重复实现已加载判定导致口径漂移。
	 * </p>
	 * <p>
	 * <b>无副作用</b>：本方法为纯查询，编排层 override 时不得触发 ToolStore 初始化等副作用（工具执行期会被频繁调用）。
	 * </p>
	 * @param toolName 工具名（内置 PascalCase 或 MCP 前缀名）
	 * @return true 表示该工具已可调用、LLM 可直接 emit 其 tool_use；未实现/自检场景默认按
	 * {@code resolveLoadedToolNames().contains(toolName)} 计算
	 */
	default boolean isLoadedTool(String toolName) {
		return resolveLoadedToolNames().contains(toolName);
	}

	/**
	 * 获取当前会话的工具管理模式（默认 ALL）。
	 * <p>
	 * 供 advisor 在合并动态工具到 tools 数组前判断是否 SEARCH 模式——仅 SEARCH 模式需要修改 tools 数组， ALL/HIDDEN
	 * 模式保持 tools 前缀冻结（KV 缓存不失效）。
	 * </p>
	 * @return 工具管理模式
	 */
	default ToolMode toolMode() {
		return ToolMode.ALL;
	}

	/**
	 * 记录搜索模式动态装载的工具名集合（由 SearchTools 在发现后调用）。
	 * <p>
	 * 搜索模式（{@code ToolMode.SEARCH}）下，SearchTools 发现工具后把目标工具名经本回调记录， 编排层在下一轮 LLM 调用前经
	 * {@link #resolveLoadedToolNames} 读取并合并进 tools 数组。
	 * </p>
	 * <p>
	 * <b>返回值即变更信号</b>：有真实合并返回合并后全量动态名单（保序），无变化返回 null（不落盘、不推事件）——编排层据此驱动 session
	 * 持久化与上下文更新事件，替代「先读快照再比较」的双重变更检测。
	 * </p>
	 * @param toolNames 动态装载的工具名集合
	 * @return 有真实合并时返回合并后全量动态名单（保序）；入参为空或全部已存在时返回 null
	 */
	default Set<String> recordDynamicToolNames(Set<String> toolNames) {
		return null;
	}

	/**
	 * 判断指定工具名是否在当前会话工具白名单内（允许使用）。
	 * <p>
	 * 单一事实源：编排层实现为 {@code chatContext.isAllowedTool(toolName)}，即领域值对象
	 * {@link ToolWhitelist#allows} 的端口化暴露（ChatContext 不对外暴露 ToolWhitelist 值对象，仅暴露行为谓词）。主
	 * Agent 白名单为全量（恒 true），受限子 Agent 白名单为全量排除若干工具（如 InvokeAgent/TodoWrite/TodoRead）——供
	 * SearchExtraTools 按白名单过滤搜索结果、 避免受限子 Agent 发现并中转调用白名单外工具。
	 * </p>
	 * <p>
	 * 与 {@link #isLoadedTool} 的区别：{@code isLoadedTool} 判断「是否已注入 tools 数组（已加载，可直接调用）」，
	 * 本方法判断「是否被当前会话允许（是否在白名单内）」。白名单是加载集的超集：隐藏工具模式开启时，白名单内的 deferred 工具未注入 tools 数组、但允许经
	 * SearchExtraTools/ExecuteExtraTool 使用。
	 * </p>
	 * @param toolName 工具名（内置 PascalCase 或 MCP 前缀名）
	 * @return true 表示当前会话允许使用该工具；未实现/自检场景默认放行（true，与 onToolGate 默认 Proceed 对齐）
	 */
	default boolean isAllowedTool(String toolName) {
		return true;
	}

	/**
	 * 获取当前会话允许使用的工具名集合（白名单工具全集，单一事实源）。
	 * <p>
	 * 由编排层实现为 {@code chatContext.allowedToolNames()}，即领域值对象
	 * {@link com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist} 的工具名集合（ChatContext
	 * 不对外暴露 ToolWhitelist 值对象，仅暴露名字集合）——白名单本身就是「当前会话允许使用的 工具列表」。供 SearchExtraTools
	 * 直接取允许集做 select:/fast-path 校验与关键词搜索语料，替代 infra 层依赖工具注册中心 自行「全量 ∖ 白名单」过滤，避免口径漂移。
	 * </p>
	 * <p>
	 * 与 {@link #isAllowedTool} 的关系：{@code isAllowedTool(name)}
	 * 是谓词（白名单是否含该名），本方法返回白名单内全部工具名 集合——两者天然一致（集合内名字恰为 {@code allows} 返回 true 的名字）。与
	 * {@link #isLoadedTool} 的区别：允许集是「白名单 全集」，已加载集是「实际注入 tools 数组的子集」（隐藏/搜索模式下允许集 ⊋ 已加载集）。
	 * </p>
	 * @return 当前会话允许使用的工具名集合；未实现/自检场景返回空集合
	 */
	default Set<String> resolveAllowedToolNames() {
		return Set.of();
	}

	/**
	 * 判断指定工具名是否在全局工具注册表中存在（内置 + MCP 统一口径）。
	 * <p>
	 * 供工具执行异常兜底区分「合法隐藏工具未装载」与「真未注册」：未注册回调时，若本方法返回 true 说明该工具 确实存在（只是未注入 tools 数组），应按当前
	 * {@link ToolMode} 引导 LLM 走正确的装载/中转路径；返回 false 才是真正不存在的工具，报「未注册回调」。
	 * </p>
	 * <p>
	 * 与 {@link #isAllowedTool} 的区别：{@code isAllowedTool} 判断「是否被当前会话白名单允许」，白名单是 注册表的子集（可能把
	 * MCP 工具排除）；本方法判断「是否全局存在」，与白名单无关，是更宽的存在性判定。
	 * </p>
	 * @param toolName 工具名（内置 PascalCase 或 MCP 前缀名）
	 * @return true 表示该工具在全局注册表中存在；未实现/自检场景默认按 true 放行（工具存在，仅未装载）
	 */
	default boolean isKnownTool(String toolName) {
		return true;
	}

	/** 正常结束 step（LLM 无工具调用 / 最终轮 / 工具执行完成轮）。 */
	default void onStepEnd(StepEndContext ctx) {
	}

	/** step 失败（不可重试错误，或可重试错误超过重试次数）。 */
	default void onStepFail(StepFailContext ctx) {
	}

	/**
	 * step 重试（可重试错误触发重新订阅前调用）。
	 * <p>
	 * 由 {@code LlmRetryStreamAdvisor} 在可重试错误触发重新订阅前调用， application 层据此调
	 * {@code Session.startStepRetry} 产出 {@code StepRetrying} 事件 （让前端清空已显示 chunk +
	 * 显示重试中状态）。
	 * </p>
	 * <p>
	 * 与 {@link #onStreamReset} 的区别：{@code onStreamReset} 只清空流式缓冲（技术层），
	 * {@code onStepRetry} 产出领域事件（领域层），两者通常先后触发： 先 {@code onStreamReset} 清缓冲，再
	 * {@code onStepRetry} 产出事件。
	 * </p>
	 */
	default void onStepRetry(StepRetryContext ctx) {
	}

	/** 工具调用开始。 */
	default void onToolStart(ToolStartContext ctx) {
	}

	/** 工具调用成功。 */
	default void onToolSuccess(ToolSuccessContext ctx) {
	}

	/** 工具调用失败。 */
	default void onToolFail(ToolFailContext ctx) {
	}

	/** 工具调用被 LLM 输出截断（arguments 不完整，从未执行）。 */
	default void onToolTruncate(ToolTruncateContext ctx) {
	}

	/**
	 * 输出截断（turn 级终结原因标记）：finish=length/pause_turn 且含 tool call 时触发。
	 * <p>
	 * 由 {@code YuemoToolCallingAdvisor.doAfterStream} 在检测到输出截断并过滤全部 tool call 后调用，
	 * application 层实现据此调 {@code Session.markOutputTruncated} 把当前 turn 的 {@code endReason}
	 * 置为 {@link com.yuemo.ai.chat.domain.model.session.TurnEndReason#OUTPUT_TRUNCATED}， 供
	 * turn 终结时以该 reason 产出 {@code TurnEnded}。
	 * </p>
	 * <p>
	 * 与 {@link #onToolTruncate} 的职责区分：{@code onToolTruncate} 标记单个残缺/被截断的 tool call （tool
	 * 级事实），{@code onOutputTruncated} 标记整个 turn 因输出截断而终结（turn 级终结原因）。
	 * </p>
	 */
	default void onOutputTruncated() {
	}

	/** 文本流式增量（每个 LLM chunk 的正文 delta）。 */
	default void onTextDelta(String delta) {
	}

	/**
	 * 推理流式增量（每个 LLM chunk 的推理 delta）。
	 * @param reasoningKey 本推理 chunk 对应的 metadata key（首个带内容 chunk 决定本段 key），可为 null
	 * @param delta 推理增量
	 */
	default void onReasoningDelta(String reasoningKey, String delta) {
	}

	/** 文本输出完成（LLM 正文输出结束，由 advisor 在 step 输出结束时调用）。 */
	default void onTextComplete() {
	}

	/** 推理输出完成（LLM 推理输出结束）。 */
	default void onReasoningComplete() {
	}

	/**
	 * 流式重置（LLM 调用可重试错误时触发）。
	 * <p>
	 * 由 {@code SessionEventStreamAdvisor.doOnError} 在可重试错误时调用，通知 application 层清空
	 * {@code MessageStreamHandler} 的不完整 text/reasoning 缓冲（不推 TextEnded/ReasoningEnded），
	 * 使重试后 LLM 推新 chunk 时重新创建新 textId/reasoningId，避免内容重复。
	 * </p>
	 * <p>
	 * 与 {@link #onStepFail} 的区别：{@code onStreamReset} 不终结 step，只清空流式缓冲； step 仍由
	 * {@code LlmRetryStreamAdvisor} 重试或最终 {@code onStepFail} 终结。
	 * </p>
	 */
	default void onStreamReset() {
	}

	// ============ 领域委托回调（infra 层不接触领域 ID，由 application 层从 session 查询） ============

	/**
	 * 工具执行门禁 -- 在工具实际执行前做权限决策+白名单检查+路径安全预检查+权限询问。
	 * <p>
	 * 替代原 infrastructure 层 {@code ParallelToolCallingManager.executeOneTool} 中的内联权限编排：
	 * PermissionService.decide + TurnToolWhitelistHolder 白名单检查 + 路径安全预检查 +
	 * PermissionAskPort 询问。所有决策编排收敛到 application 层，infra 层不感知 PermissionMode、
	 * Workspace、AgentDefinition、TurnToolWhitelistHolder 等会话状态。
	 * </p>
	 * <p>
	 * <b>infra 层仅负责数据提取</b>：permissionInput（权限规则匹配输入，如文件路径/命令）和 toolPath （文件系统路径）由
	 * {@code DomainToolCallbackAdapter.extractPermissionInput/extractToolPath}
	 * 提取后传入。toolCategory 由 {@code DomainToolCallbackAdapter.toolCategory()} 提供。
	 * 这些是纯数据提取（需要 Jackson 反序列化），属 infra 职责；决策编排属 application 职责。
	 * </p>
	 * @param toolCallId LLM tool_call.id
	 * @param toolName 工具名
	 * @param inputJson 工具输入 JSON 原文
	 * @param permissionInput 权限规则匹配输入（如文件路径/命令），null 表示不参与 pattern 匹配
	 * @param toolPath 文件系统路径（供路径越权预检查），null 表示该工具不参与路径预检查
	 * @param toolCategory 工具危险类别，empty 表示未注册工具（MCP 工具等）
	 * @return {@link ToolGateResult.Proceed} 允许执行；{@link ToolGateResult.Deny} 拒绝执行； 默认返回
	 * Proceed（未实现时放行，如自检场景）
	 */
	default ToolGateResult onToolGate(String toolCallId, String toolName, String inputJson, String permissionInput,
			String toolPath, Optional<ToolCategory> toolCategory) {
		return ToolGateResult.proceed();
	}

	/**
	 * 查询当前会话的权限模式。
	 * <p>
	 * 供 {@code DomainToolCallbackAdapter} 构造 {@code ToolCallRequest} 时获取 permissionMode，
	 * 替代原从 ToolContext Map 按 PERMISSION_MODE_KEY 取值的方式。对齐 "Spring AI 只管 LLM 产生数据 +
	 * 回调通知领域"的隔离原则。
	 * </p>
	 * @return 当前会话权限模式；默认 {@link PermissionMode#DEFAULT}（未实现时）
	 */
	default PermissionMode currentPermissionMode() {
		return PermissionMode.DEFAULT;
	}

	/**
	 * 查询当前会话的工作区聚合根。
	 * <p>
	 * 供 {@code DomainToolCallbackAdapter}/{@code McpToolCallbackWrapper} 构造
	 * {@code ToolCallRequest} 或取工作区 cwd 时获取 workspace，替代原从 Spring AI ToolContext Map 按
	 * {@code WORKSPACE_KEY} 强转取值的副面透传。对齐 "Spring AI 只管 LLM 产生数据 + 回调通知领域" 的隔离原则。
	 * </p>
	 * @return 当前会话工作区聚合根；未实现/自检场景返回 null（调用方直接使用，由编排层保证非 null）
	 */
	default Workspace currentWorkspace() {
		return null;
	}

	/**
	 * 查询当前会话 ID。
	 * <p>
	 * 供 {@code DomainToolCallbackAdapter}/{@code McpToolCallbackWrapper} 把工具输出落盘到
	 * per-session 目录（{@code tool-output/<sessionId>/}）时获取 sessionId，替代原从 Spring AI
	 * ToolContext Map 按 {@code SESSION_ID_KEY} 强转取值的副面透传。 对齐 "Spring AI 只管 LLM 产生数据 +
	 * 回调通知领域"的隔离原则。
	 * </p>
	 * @return 当前会话 ID；未实现/自检场景返回 null（调用方直接使用，由编排层保证非 null）
	 */
	default SessionId currentSessionId() {
		return null;
	}

	/**
	 * 查询当前会话的子 Agent 递归深度。
	 * <p>
	 * 供 {@code DomainToolCallbackAdapter} 构造 {@code ToolCallRequest} 时获取 subagentDepth，
	 * 替代原从 Spring AI ToolContext Map 按 {@code SUBAGENT_DEPTH_KEY} 强转取值的副面透传。 主会话深度为 0，子
	 * Agent 嵌套时由 {@code InvokeAgentToolPolicy} 在领域层叠加。
	 * </p>
	 * @return 当前会话子 Agent 递归深度；未实现/自检场景返回 0
	 */
	default int currentSubagentDepth() {
		return 0;
	}

	/**
	 * 解析当前会话使用的模型选择器。
	 * <p>
	 * 供 {@code SpringAiAgentStreamGateway} 获取 LLM 模型时使用，替代原经
	 * {@code RequestRuntime.resolveModel(ModelRegistry)} 由 gateway 持有的 runtime 形参解析。
	 * 模型解析是领域规则 （{@code RequestRuntime.resolveModel}），由编排层在 application 层持有
	 * {@code ModelRegistry} 并解析 后经本端口返回，gateway 只做物化（取 ChatClient）。
	 * </p>
	 * @return 当前会话解析后的模型选择器；未实现/自检场景返回 null（调用方直接使用，由编排层保证非 null）
	 */
	default ModelSelector currentModelSelector() {
		return null;
	}

	/**
	 * 上报 skill 声明的免询问工具（allowedTools），由 application 层写入 turn 级白名单。
	 * <p>
	 * 命令式回调：infra 层只上报事实（skill 名 + 声明放行的工具名），不接触领域实体
	 * {@code TurnToolWhitelistHolder}。白名单的写入与生命周期由 application 层
	 * {@code OrchestratorStreamCallbacks} 负责，避免 infra 直接 mutate domain 实体违背 DDD。
	 * </p>
	 * @param skillName skill 名称（日志用）
	 * @param allowedTools skill 声明免询问的工具名集合（由 SkillDefinition.allowedTools() 保证非 null）
	 */
	default void onSkillAllowedTools(String skillName, Collection<String> allowedTools) {
	}

	/**
	 * 发起权限询问并阻塞等待用户决策。
	 * <p>
	 * 由 {@code ParallelToolCallingManager} 在权限决策为 Ask 时调用，替代原直接调
	 * {@code PermissionAskPort.ask()} + 从 ToolContext 透传 sessionId/turnId/stepId 的路径。
	 * application 层实现 内部从 session 查询所有 id（含 subagent 场景的 parentSessionId 路由），产出
	 * {@code PermissionAsked} 事件并阻塞等待用户决策。
	 * </p>
	 * <p>
	 * infra 层不感知 sessionId/turnId/stepId/parentSessionId 等领域 ID——这些由 application 层从
	 * session 聚合根自查。对齐 "Spring AI 只管 LLM 产生数据 + 回调通知领域"的隔离原则。
	 * </p>
	 * @param toolCallId LLM tool_call.id（配对用）
	 * @param toolName 工具名（前端展示用）
	 * @param inputJson 工具输入 JSON（前端展示用）
	 * @return 用户决策（ALLOW 继续执行，DENY 走拒绝路径）；默认 DENY（未实现时保守拒绝）
	 */
	default PermissionEffect onPermissionAsk(String toolCallId, String toolName, String inputJson) {
		return PermissionEffect.DENY;
	}

	/**
	 * 调度子 Agent 执行并阻塞等待结果。
	 * <p>
	 * 由 {@code InvokeAgentToolExecutor} 在决策通过后调用，替代原直接调 {@code AgentExecutor.execute()} +
	 * 从 ToolContext 透传 parentSessionId/parentTurnId/rootTurnId/parentStepId 的路径。
	 * application 层实现内部从 session 查询所有领域 ID，构造
	 * {@link com.yuemo.ai.chat.domain.model.session.ParentInfo}，调
	 * {@code AgentExecutor.execute()} 创建子 session 并阻塞等待。
	 * </p>
	 * <p>
	 * infra 层不感知任何领域 ID 及会话状态--parentSessionId/parentTurnId/rootTurnId/parentStepId、
	 * permissionMode、mainModel 均由 application 层从 session 聚合根自查。对齐 "Spring AI 只管 LLM 产生数据
	 * + 回调通知领域"的隔离原则。
	 * </p>
	 * @param agent 子 Agent 定义（已由 InvokeAgentToolExecutor 查找）
	 * @param prompt 传给子 Agent 的指令
	 * @param toolWhitelist 子 Agent 工具白名单（已由 InvokeAgentToolExecutor 构造）
	 * @param depth 子 Agent 递归深度（主会话调用时为 1）
	 * @param parentCancellation 父会话取消令牌（供子代理流传播取消信号；可为 null 等价无传播）
	 * @return 子 Agent 执行结果（含最终文本 + childSessionId）；默认抛
	 * UnsupportedOperationException（未实现时快速失败）
	 */
	default SubagentResult onInvokeSubagent(AgentDefinition agent, String prompt, ToolWhitelist toolWhitelist,
			int depth, CompletableFuture<Void> parentCancellation) {
		throw new UnsupportedOperationException("onInvokeSubagent 未实现");
	}

	/**
	 * 进入 plan 模式：询问用户 + 切换 PermissionMode 到 PLAN。
	 * <p>
	 * 由 {@code PlanEnterToolExecutor} 在决策通过后调用，替代原直接调 {@code PermissionAskPort.ask()} + 从
	 * ToolContext 透传 sessionId/turnId/stepId 的路径。 application 层实现内部从 session 查询所有领域 ID，
	 * 构造询问 PermissionAsked 事件，用户 ALLOW 后调 session.enterPlanMode() +
	 * chatContext.setPermissionMode(PLAN) + sessionRepository.saveMeta() 持久化。
	 * </p>
	 * <p>
	 * 异常处理：TimeoutException/InterruptedException/其他异常由 application 层内部 catch 后返回
	 * {@link PermissionEffect#DENY}（不抛出，让 Executor 走"用户拒绝"路径）。
	 * </p>
	 * @param toolCallId LLM tool_call.id（用于 PermissionAsked.callId 配对）
	 * @return {@code ALLOW}=用户同意且已切换 PermissionMode 到 PLAN；{@code DENY}=用户拒绝或异常；默认
	 * DENY（未实现时保守拒绝）
	 */
	default PermissionEffect onEnterPlan(String toolCallId) {
		return PermissionEffect.DENY;
	}

	/**
	 * 退出 plan 模式：询问用户 + 恢复 PermissionMode 到 prePlanMode。
	 * <p>
	 * 由 {@code ExitPlanModeToolExecutor} 在决策通过后调用，替代原直接调 {@code PermissionAskPort.ask()}
	 * + 从 ToolContext 透传 sessionId/turnId/stepId 的路径。 application 层实现内部从 session 查询所有领域
	 * ID， 构造询问 PermissionAsked 事件，用户 ALLOW 后调 session.exitPlanMode() +
	 * chatContext.setPermissionMode(session.permissionMode()) +
	 * chatContext.triggerExitNotification() + sessionRepository.saveMeta() 持久化。
	 * </p>
	 * <p>
	 * 异常处理：TimeoutException/InterruptedException/其他异常由 application 层内部 catch 后返回
	 * {@link PermissionEffect#DENY}（不抛出，让 Executor 走"用户拒绝"路径）。
	 * </p>
	 * @param toolCallId LLM tool_call.id（用于 PermissionAsked.callId 配对）
	 * @return {@code ALLOW}=用户同意且已恢复 PermissionMode 到 prePlanMode；{@code DENY}=用户拒绝或异常；默认
	 * DENY（未实现时保守拒绝）
	 */
	default PermissionEffect onExitPlan(String toolCallId) {
		return PermissionEffect.DENY;
	}

	/**
	 * 向用户提问并阻塞等待回复。
	 * <p>
	 * 由 {@code AskUserQuestionToolExecutor} 在决策通过后调用，替代原直接调
	 * {@code UserQuestionAskPort.ask()} + 从 ToolContext 透传 sessionId/turnId/stepId 的路径。
	 * application 层实现内部从 session 查询所有领域 ID，构造 UserQuestionAsked 事件并阻塞等待用户回复。
	 * </p>
	 * <p>
	 * 异常处理：TimeoutException/InterruptedException/其他异常由 application 层内部 catch 后返回空 Map
	 * （不抛出，让 Executor 按空答案处理）。
	 * </p>
	 * @param questionsJson 问题列表 JSON（AskUserQuestion 工具的 questions 参数原样传递）
	 * @return 用户答案 Map（key=问题文本，value=选择的 label）；默认空 Map（未实现时）
	 */
	default Map<String, String> onUserQuestionAsk(String questionsJson) {
		return Map.of();
	}

	/**
	 * 读取当前 session 的任务清单。
	 * <p>
	 * 由 {@code TodoReadToolExecutor} 在决策通过后调用，替代原直接调 {@code TodoRepository.load()} + 从
	 * ToolContext 透传 sessionId 的路径。 application 层实现内部从 session 查询 sessionId 后调
	 * todoRepository.load。
	 * </p>
	 * @return todo 列表；默认空列表（未实现时）
	 */
	default List<TodoItem> onReadTodos() {
		return List.of();
	}

	/**
	 * 写入当前 session 的任务清单。
	 * <p>
	 * 由 {@code TodoWriteToolExecutor} 在决策通过后调用，替代原直接调 {@code TodoRepository.save()} + 从
	 * ToolContext 透传 sessionId 的路径。 application 层实现内部从 session 查询 sessionId 后调
	 * todoRepository.save。 异常由 application 层内部 catch 后包装为 RuntimeException 抛出，让 Executor
	 * 走 failure 路径。
	 * </p>
	 * @param todos 待持久化的 todo 列表
	 */
	default void onWriteTodos(List<TodoItem> todos) {
	}

	/**
	 * 创建文件快照（备份原内容），关联当前 turnId/rootTurnId/sessionId。
	 * <p>
	 * 由 {@code FileWriteToolExecutor}/{@code FileEditToolExecutor} 在写入文件前调用， 替代原直接调
	 * {@code FileSnapshotPort.createSnapshot()} + 从 ToolContext 透传
	 * sessionId/turnId/rootTurnId 的路径。 application 层实现内部从 session 查询所有领域 ID（含 subagent
	 * 场景的 rootTurnId 派生）后调 snapshotPort.createSnapshot。
	 * </p>
	 * @param originalFilePath 原始文件路径（绝对路径）
	 * @return 快照 ID；默认 null（未实现时）—— Executor 应将 null 视为快照失败拒绝写入
	 */
	default SnapshotId onCreateFileSnapshot(String originalFilePath) {
		return null;
	}

}
