package com.yuemo.ai.chat.domain.model.chatcontext;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.model.session.event.CompactionEnded;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.usage.TokenUsage;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.gateway.CompactionCallbacks;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LLM 上下文聚合根（per-session 常驻）。
 * <p>
 * <b>核心定位</b>：ChatContext 作为 LLM 上下文的聚合根，内部分解为 5 个独立组件：
 * </p>
 * <ul>
 * <li>{@link SystemPromptStore} -- SYSTEM 通道提示词容器（不参与事件流，仅由 Assembler 维护）</li>
 * <li>{@link UserPromptStore} -- USER 通道提示词容器（rules/Yuemo.md + 环境，不参与事件流，仅由 Assembler 维护）</li>
 * <li>{@link ToolStore} -- 工具定义容器（name + description + inputSchema，不参与事件流，仅由 Assembler 维护）</li>
 * <li>{@link MessageStore} -- LLM 视图消息容器（SSOT，通过事件流同步更新）</li>
 * <li>{@link CompactionEngine} -- 压缩引擎（统一压缩状态 + maybeCompact 同步阻塞）</li>
 * </ul>
 *
 * <p>
 * <b>RuntimeHolder 已移出 / ToolWhitelist 已纳入</b>：RuntimeHolder 是会话级运行时元数据，由
 * {@code SessionRuntime} 直接持有，infra 层通过 gateway 方法参数接收 {@link RequestRuntime}，不经 ChatContext
 * 间接访问；工具白名单 {@link ToolWhitelist} 是"本 turn 暴露哪些工具给 LLM"的上下文工具集策略，委托
 * {@link ToolStore} 持有，与工具定义一起纳入上下文容器。
 * </p>
 * <p>
 * <b>上下文完整性</b>：ChatContext 持有完整上下文（messages 侧 + tools 侧）。工具定义经 {@link ToolStore}
 * 纳入上下文容器，对齐 Claude Code 的 {@code query.tools} / opencode 的 {@code LLMRequest.tools}； 与
 * system/rules 同属保留段计入上下文预算（工具定义为固定开销，压缩无法裁掉）。
 * </p>
 *
 * <p>
 * <b>生命周期</b>：per-session。session 创建时由 Assembler 注入 6 个组件初始化，agent/model 切换时通过
 * {@link #onAgentOrModelSwitch} 更新 systemSections（仅 promptStore），session 关闭时由
 * SessionRuntime 清理。
 * </p>
 *
 * <p>
 * <b>事件流驱动</b>：MessageStore 通过 {@code EventBus.SyncSubscriber} 同步订阅事件流，
 * {@link #applyEvents} 也可直接调用（如历史事件回放）。ChatContext 不直接持有事件流句柄--订阅注册由
 * SessionRuntime 负责。
 * </p>
 *
 * <p>
 * <b>统一事件出口</b>：所有消息回流（含工具调用结果）都通过 EventBus.publish 同步通知
 * {@code MessageStore.applyEvents}，无任何绕过事件流的双写路径。 ChatContext 不再提供
 * {@code appendMessages} 等直接追加方法，ParallelToolCallingManager 不再调 ChatContext 写入消息-- 工具调用结果由
 * {@code StreamCallbacks} 回调 application 层，由 Session 聚合根产出 ToolStarted/ToolSuccess/ToolFailed 事件，
 * 经 EventBus 同步通知 MessageStore 自动回流。
 * </p>
 *
 * <p>
 * <b>MessageStore 封装</b>：MessageStore 是 ChatContext 的内部值对象，外部不得直接持有其引用或调用其方法。
 * 所有对 MessageStore 的操作（applyEvents / initializeWithCompaction / messages / replaceByCompaction）必须通过
 * ChatContext 提供的对应方法委托完成。ChatContext 不暴露 messageStore() 访问器，避免破坏聚合根边界。 同一聚合根内的子组件
 * （如 {@link CompactionEngine}）持有 MessageStore 引用属于内部协作，不在此约束范围内。
 * </p>
 * <p>
 * <b>DDD 定位</b>：domain 聚合根，组合 3 个 domain 实体/值对象。不依赖 Spring AI 框架类型，由 infra 层
 * {@code ChatContextMessageConverter}（消息侧）+ {@code ChatContextToolAdapter}（工具侧）适配为 Spring AI 可消费的形态。
 * </p>
 *
 * <p>
 * <b>线程安全</b>：组件内部各自保证线程安全（{@link MessageStore} 用 {@code ReentrantLock}，
 * 其余组件用 volatile 或单线程写假设）。ChatContext 的 4 个核心组件字段为 final， 另有 3 个 volatile
 * 运行时状态字段（permissionMode / needsExitNotification / planModeInstructions）支持并发读写。
 * </p>
 *
 * <p>
 * <b>LLM 适配注记：&lt;system-reminder&gt; 标记的跨模型差异</b>
 * </p>
 * <p>
 * &lt;system-reminder&gt; 是 Claude Code（Anthropic 官方 CLI）的 <b>harness 约定</b>，并非 API 协议原生特性：
 * 会话中途把 XML 包裹的短消息注入 user 消息首块或 tool 结果之后，用来传递动态状态通知（日期变化、
 * TodoWrite 未使用、记忆老化、CLAUDE.md 更新、可用 agent/skill 列表等）。显式标签
 * 让模型区分"系统的状态通知"与"用户的真实发话"，且它是<b>信息而非指令</b>，无需模型回应。本项目在
 * plan 模式附件 / 退出通知（{@link #attachments()}）沿用此约定。
 * </p>
 * <p>
 * 不同模型家族对本标记的识别可靠性与优先级差异显著，直接决定注入策略：
 * </p>
 * <table>
 *	 <tr><th>模型家族</th><th>system 传递方式</th><th>对 &lt;system-reminder&gt; 的处理</th></tr>
 *	 <tr><td>Claude (Anthropic)</td><td>system= API 字段</td><td>原生最佳：训练数据含大量 XML，能识别并服从该标签</td></tr>
 *	 <tr><td>GPT (OpenAI)</td><td>role=system 消息</td><td>无此约定，偏好 Markdown / 原生 function calling，注入 user 消息可能被当作普通用户内容</td></tr>
 *	 <tr><td>Gemini</td><td>system_instruction= 字段</td><td>按普通文本处理，多模态优先，可靠性一般</td></tr>
 *	 <tr><td>DeepSeek</td><td>role=system 消息</td><td>无约定，需显式结构引导，系统提示执行能力中等</td></tr>
 *	 <tr><td>Qwen</td><td>ChatML &lt;|im_start|&gt;</td><td>系统提示执行弱、易被主任务覆盖，强依赖 ChatML 特殊 token</td></tr>
 *	 <tr><td>Llama / Mistral</td><td>[INST] &lt;&lt;SYS&gt;&gt; 等</td><td>依赖 chat template 特殊 token，XML 与 Markdown 支持有限</td></tr>
 * </table>
 * <p>
 * <b>安全边界</b>：该标签是纯文本约定、无签名认证，外部内容（WebFetch / 文件 / 子 agent 输出）可伪造
 * &lt;system-reminder&gt; 冒充系统指令（prompt injection），Claude Code 官方亦存在 nudge 与真实注入难分辨的
 * 误报问题。可信任模型对标签的识别，但该标签本身不具认证性，注入内容必须来源于 harness 自身。
 * </p>
 * <p>
 * <b>后续优化方向</b>：当前注入策略按 Claude 最优设计。若要支持 GPT / DeepSeek / Qwen 等模型，需按家族
 * 差异化适配：Claude 保留 &lt;system-reminder&gt; 注入；其他模型可改用 role=system 消息或显式结构引导（如
 * Markdown 分隔符），避免注入 user 消息被弱化。后续按模型差异化优化时以本表为决策依据。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["session 创建"] --> B["Assembler 构造 3 个组件<br/>并注入 ChatContext"]
 *     B --> C["ChatContext.initialize<br/>（可选，组件已就绪）"]
 *     C --> D{运行中}
 *     D -->|用户输入| E["EventBus.publish(Prompted)<br/>-> MessageStore.applyEvents"]
 *     D -->|agent/model 切换| F["onAgentOrModelSwitch<br/>-> promptStore.reload"]
 *     D -->|doBeforeStream| G["maybeCompact(turnId, model, callbacks)<br/>-> CompactionEngine"]
 *     D -->|工具执行| H["StreamCallbacks.onToolStart/Success/Fail<br/>-> Session 聚合根产出事件<br/>-> MessageStore.applyEvents"]
 *     D -->|历史回放| I["applyEvents(historyEvents)<br/>-> MessageStore"]
 *     E --> D
 *     F --> D
 *     G --> D
 *     H --> D
 *     I --> D
 *     D -->|session 关闭| J["SessionRuntime 清理"]
 * ```
 * @formatter:on
 */
public final class ChatContext {

	/** 日志记录器（domain 层零 Lombok 依赖，使用 SLF4J 门面） */
	private static final Logger log = LoggerFactory.getLogger(ChatContext.class);

	/** SYSTEM 通道提示词容器 */
	private final SystemPromptStore promptStore;

	/** USER 通道提示词容器（rules/Yuemo.md + 环境），turn 级固定，由 Assembler 每次 turn 注入 */
	private final UserPromptStore userStore;

	/** 工具定义容器（name + description + inputSchema），turn 级固定，由 Assembler 每次 turn 注入 */
	private final ToolStore toolStore;

	/** LLM 视图消息容器 */
	private final MessageStore messageStore;

	/** 压缩引擎 */
	// TODO: 这个不属于 chatcontext 应该移出 chatcontex，暂时能用就放着。
	private final CompactionEngine compactionEngine;

	/** 当前权限模式（用于生成动态附件，如 plan 模式指令） */
	private volatile PermissionMode permissionMode = PermissionMode.DEFAULT;

	/** 是否需要发送 plan 模式退出通知（一次性标志） */
	private volatile boolean needsExitNotification = false;

	/** plan 模式指令模板内容（从 prompts/plan-mode.md 加载） */
	private volatile String planModeInstructions;

	/** 组装上下文时 system 消息的固定 ID（仅用于转换为 Spring AI SystemMessage，不参与持久化） */
	private static final String SYSTEM_MESSAGE_ID = "system";

	/** 组装上下文时项目规则 user 消息的固定 ID（仅用于转换为 Spring AI UserMessage，不参与持久化） */
	private static final String RULES_USER_MESSAGE_ID = "rules";

	/**
	 * 静态工厂 —— 聚合根装配入口，内部创建全部 5 个组件（DDD 内聚）。
	 * <p>
	 * 所有组件（{@link SystemPromptStore}/{@link UserPromptStore}/{@link ToolStore}/
	 * {@link MessageStore}/{@link CompactionEngine}）的创建逻辑内聚在本方法内， 外部（Assembler）只负责求值
	 * {@link ChatContextDependencies} 各字段后传入，不再直接持有或实例化任何内部组件。
	 * {@link CompactionState#initial()} 在此内部构造，不随入参传入。
	 * </p>
	 * @param deps 装配输入（各组件构造所需的最终输入，不能为 null）
	 * @return 装配完成的 ChatContext（messages 为空，待历史事件回放填充）
	 */
	public static ChatContext create(ChatContextDependencies deps) {
		if (deps == null) {
			throw new IllegalArgumentException("装配输入不能为空");
		}
		SystemPromptStore systemPromptStore = new SystemPromptStore();
		systemPromptStore.initialize(deps.systemSections());

		UserPromptStore userPromptStore = new UserPromptStore();
		userPromptStore.initialize(deps.userSections());

		MessageStore messageStore = new MessageStore(deps.inputSerializer(), deps.structuredSerializer());

		ToolStore toolStore = new ToolStore();
		toolStore.initialize(deps.toolWhitelist(), deps.toolDefinitions(), deps.fixedToolNames(),
				deps.dynamicToolNames());

		CompactionEngine compactionEngine = new CompactionEngine(deps.contextCompactor(), deps.tokenEstimator(),
				CompactionState.initial(), messageStore, deps.eventPublisher(), deps.sessionId(),
				deps.memoryCompactionHook());

		return new ChatContext(systemPromptStore, userPromptStore, toolStore, messageStore, compactionEngine);
	}

	/**
	 * 私有构造器（仅由 {@link #create} 调用，5 个组件已就绪）。
	 * @param promptStore SYSTEM 通道提示词容器，不能为 null
	 * @param userStore USER 通道提示词容器，不能为 null
	 * @param toolStore 工具定义容器，不能为 null
	 * @param messageStore LLM 视图消息容器，不能为 null
	 * @param compactionEngine 压缩引擎，不能为 null
	 */
	private ChatContext(SystemPromptStore promptStore, UserPromptStore userStore, ToolStore toolStore,
			MessageStore messageStore, CompactionEngine compactionEngine) {
		if (promptStore == null) {
			throw new IllegalArgumentException("系统提示词容器不能为空");
		}
		if (userStore == null) {
			throw new IllegalArgumentException("用户通道提示词容器不能为空");
		}
		if (toolStore == null) {
			throw new IllegalArgumentException("工具定义容器不能为空");
		}
		if (messageStore == null) {
			throw new IllegalArgumentException("消息容器不能为空");
		}
		if (compactionEngine == null) {
			throw new IllegalArgumentException("压缩引擎不能为空");
		}
		this.promptStore = promptStore;
		this.userStore = userStore;
		this.toolStore = toolStore;
		this.messageStore = messageStore;
		this.compactionEngine = compactionEngine;
	}

	// ============ 便捷访问 ============

	/** SYSTEM 通道提示词分段列表（不可变视图，委托给 promptStore） */
	public List<PromptSection> systemSections() {
		return promptStore.sections();
	}

	/** 对话消息历史（不可变视图，委托给 messageStore，供 doBeforeStream 重建 instructions） */
	public List<ChatContextMessage> messages() {
		return messageStore.messages();
	}

	/**
	 * 组装完整 LLM 上下文消息列表（system 段 + 消息历史 + 动态附件）。
	 * <p>
	 * 消息拼装规则内聚在聚合根内，作为领域规则不外露：外部（infra 层）只取本方法返回的 {@code List} 交给
	 * {@code ChatContextMessageConverter} 做纯角色转换，不感知 system 段合并、附件注入等拼装细节， 也不得把
	 * {@link ChatContext} 整体暴露给 Spring AI。
	 * </p>
	 * <p>
	 * 顺序：单条合并后的 system 段在前，消息历史居中，动态附件（plan 模式指令等）追加到末尾。
	 * </p>
	 * <p>
	 * ponytail: system 段合并为单条是 OpenAI 协议下的最优解。{@code List<SystemPromptSection>}
	 * 分段数据结构仍在数据结构层保留，将来若要支持 Anthropic 协议的多 block + 独立 cache_control
	 * breakpoint，再升级为协议感知策略即可——这是"数据结构对、协议层可演进"的健康状态。
	 * </p>
	 * @return 完整 LLM 上下文消息列表（不可变视图，调用方不得修改）
	 */
	public List<ChatContextMessage> contextMessages() {
		List<ChatContextMessage> result = new ArrayList<>();
		// SYSTEM 通道所有 PromptSection 的文本用 \n\n 机械 join 为单条 system 消息（对齐 OpenAI 协议最佳实践）
		String systemText = promptStore.sections()
			.stream()
			.map(PromptSection::text)
			.collect(Collectors.joining("\n\n"));
		if (!systemText.isEmpty()) {
			result.add(ChatContextMessage.system(SYSTEM_MESSAGE_ID, systemText));
		}
		// USER 通道分段（rules/Yuemo.md + 环境 + 记忆索引等）合并为一条独立 user 消息，紧跟 system 之后、历史之前（对齐
		// Claude
		// Code 抽离 CLAUDE.md）。环境段 order 最大，自然拼接在最末尾。
		String userText = userStore.combinedText();
		if (!userText.isEmpty()) {
			result.add(ChatContextMessage.user(RULES_USER_MESSAGE_ID, userText));
		}
		result.addAll(messageStore.messages());
		result.addAll(attachments());
		return result;
	}

	/** USER 通道提示词分段列表（不可变视图，委托给 userStore，供上下文信息逐文件展示） */
	public List<PromptSection> userSections() {
		return userStore.sections();
	}

	/**
	 * 判断工具是否被当前会话白名单允许（委托给 toolStore，供 onToolGate 门禁、发现过滤等行为化判定）。
	 * <p>
	 * 仅暴露行为谓词而非内部 {@link ToolWhitelist} 值对象，避免调用方夺得值对象后自行 `.allows()/.allowedToolNames()`
	 * 造成口径漂移。
	 * </p>
	 * @param toolName 工具名（内置 PascalCase 或 MCP 前缀名）
	 * @return true 表示该工具在会话白名单内
	 */
	public boolean isAllowedTool(String toolName) {
		return toolStore.isAllowedTool(toolName);
	}

	/** 返回会话允许使用的工具名集合（白名单工具全集，不可变，委托给 toolStore） */
	public Set<String> allowedToolNames() {
		return toolStore.allowedToolNames();
	}

	/**
	 * 记录搜索模式动态装载的工具名集合（委托给 toolStore.recordDynamicToolNames）。
	 * <p>
	 * 由 {@code SearchToolsToolExecutor} 经 {@code StreamCallbacks} 回调在发现后调用， 供编排层在下一轮 LLM
	 * 调用前 合并进 tools 数组。 返回值即变更信号：有真实合并返回合并后全量名单，无变化返回 null（不落盘、不推事件）。
	 * </p>
	 * @param dynamicToolNames 动态装载工具名集合，null 视为空集
	 * @return 有真实合并时返回合并后全量动态名单（保序）；入参为空或全部已存在时返回 null
	 */
	public Set<String> recordDynamicToolNames(Set<String> dynamicToolNames) {
		return toolStore.recordDynamicToolNames(dynamicToolNames);
	}

	/**
	 * 判断工具是否已可调用（固定注入 或 搜索模式动态装载，委托给 toolStore.isLoadedTool）。
	 * <p>
	 * 供 SearchTools/SearchExtraTools 判断目标工具是否已加载（已加载则提示直接调用、勿中转/勿重复发现）。
	 * </p>
	 * @param toolName 工具名（内置 PascalCase 或 MCP 前缀名）
	 * @return true 表示该工具已可调用、LLM 可直接 emit 其 tool_use
	 */
	public boolean isLoadedTool(String toolName) {
		return toolStore.isLoadedTool(toolName);
	}

	/**
	 * 返回已可调用的工具名集合（固定注入 ∪ 动态装载，委托给 toolStore.loadedToolNames）。
	 * <p>
	 * 供上下文信息展示「已加载工具」区块：与 {@link #isLoadedTool} 口径一致，三模式下区别于白名单。
	 * </p>
	 * @return 已加载工具名集合（不可变快照）
	 */
	public Set<String> loadedToolNames() {
		return toolStore.loadedToolNames();
	}

	/**
	 * 标记指定 callId 的 tool 消息为已清理（委托给 messageStore.markToolOutputsCleared）。
	 * <p>
	 * 供 Microcompact（Layer 1 规则裁剪）调用，清理旧 tool 输出。 清理后消息的 clearedAt 字段非
	 * null，{@code ChatContextMessageConverter} 转换时输出占位符文本。
	 * </p>
	 * @param callIds 待清理的 callId 集合
	 * @param clearedAt 清理时间戳（epoch millis）
	 */
	public void markToolOutputsCleared(Set<String> callIds, long clearedAt) {
		messageStore.markToolOutputsCleared(callIds, clearedAt);
	}

	/**
	 * 应用事件到 LLM 视图消息容器（委托给 messageStore.applyEvents）。
	 * <p>
	 * 外部（如 {@code YuemoChatContextInitializerImpl}）只能通过本方法操作 MessageStore， 不得直接持有
	 * MessageStore 引用调用其方法。本方法签名与 {@code EventBus.SyncSubscriber.onEvents} 一致， 可作为方法引用
	 * {@code ctx::applyEvents} 注册为同步订阅者。
	 * </p>
	 * @param envelopes 本次发布的事件列表（durable 事件已分配 version）
	 */
	public void applyEvents(List<EventEnvelope> envelopes) {
		messageStore.applyEvents(envelopes);
	}

	/**
	 * 从最后一条 CompactionEnded 重建 LLM 视图压缩基线（委托给 messageStore.initializeWithCompaction）。
	 * <p>
	 * 在历史事件回放时调用：找到最后一条 CompactionEnded，将其作为压缩消息基线注入 messages。 之后由 {@link #applyEvents}
	 * 回放该 CompactionEnded 之后的事件。
	 * </p>
	 * @param lastCompaction 最后一条 CompactionEnded 事件，不能为 null
	 */
	public void initializeWithCompaction(CompactionEnded lastCompaction) {
		messageStore.initializeWithCompaction(lastCompaction);
	}

	// ============ agent/model 切换（仅更新 systemSections） ============

	/**
	 * agent/model 切换时更新 systemSections。
	 * <p>
	 * 仅更新 promptStore（系统提示词）。ToolWhitelist 和 RequestRuntime 不再由 ChatContext 管理-- 它们由
	 * SessionRuntime 直接持有并更新。
	 * </p>
	 * @param newSections 新系统提示词分段
	 */
	public void onAgentOrModelSwitch(List<PromptSection> newSections) {
		promptStore.reload(newSections);
	}

	/**
	 * 内容变更后整体替换双通道 prompt 分段（SYSTEM + USER）。
	 * <p>
	 * 由 {@code ContentReloadCoordinator} 在动态感知检测到 skill/agent/rules/yuemo.md 变化时调用： 一次求值
	 * SYSTEM+USER 两通道 sections 后整体替换两个 PromptStore，保证 {@link #contextMessages()}
	 * 取到的是最新内容。与 {@link #onAgentOrModelSwitch}（仅替换 SYSTEM 通道）语义互补，本方法同时接管 USER 通道。
	 * </p>
	 * <p>
	 * <b>domain 层只存不拼</b>：本方法仅做两个 store 的替换式存储，不感知任何 SectionProvider/拼接细节，
	 * 拼接由调用方（Assembler 的 buildSections）完成，保持聚合根纯净。依赖 USR/SystemStore 均为 volatile 快照
	 * 整体替换，单写多读无需锁。
	 * </p>
	 * @param systemSections 新系统提示词分段
	 * @param userSections 新用户通道分段（rules/Yuemo.md + 环境）
	 */
	public void rebuildPromptSections(List<PromptSection> systemSections, List<PromptSection> userSections) {
		promptStore.reload(systemSections);
		userStore.initialize(userSections);
	}

	// ============ Plan 模式附件（动态注入，不持久化） ============

	/**
	 * 设置当前权限模式（进入/退出 plan 模式时调用）。
	 * @param mode 当前权限模式
	 */
	public void setPermissionMode(PermissionMode mode) {
		this.permissionMode = mode != null ? mode : PermissionMode.DEFAULT;
	}

	/**
	 * 设置 plan 模式指令模板内容。
	 * @param instructions plan 模式指令文本
	 */
	public void setPlanModeInstructions(String instructions) {
		this.planModeInstructions = instructions;
	}

	/**
	 * 触发一次性 plan 模式退出通知（退出 plan 模式时调用）。
	 */
	public void triggerExitNotification() {
		this.needsExitNotification = true;
	}

	/**
	 * 生成动态附件消息列表（不持久化，每次 API 调用前由 ChatContextMessageConverter 读取）。
	 * <p>
	 * 根据当前权限模式生成附件： - PLAN 模式：返回 plan 模式指令（每次都注入 full 版，确保 LLM 始终知道当前在 plan 模式） -
	 * 退出通知（一次性）：返回退出通知消息 - 其他：返回空列表。隐藏工具提示已迁入系统提示词 {@code SectionKey.HIDDEN_TOOLS} 段，不再作为
	 * user 附件注入。
	 * </p>
	 * @return 动态附件消息列表，可能为空
	 */
	public List<ChatContextMessage> attachments() {
		List<ChatContextMessage> result = new ArrayList<>();
		if (needsExitNotification) {
			needsExitNotification = false;
			result.add(ChatContextMessage.user("attachment_plan_exit",
					"<system-reminder>\n已退出 Plan 模式。你现在可以正常编辑文件和执行命令。\n</system-reminder>"));
		}
		if (permissionMode == PermissionMode.PLAN && planModeInstructions != null) {
			result.add(ChatContextMessage.user("attachment_plan_mode",
					"<system-reminder>\n" + planModeInstructions + "\n</system-reminder>"));
		}
		return result;
	}

	// ============ 压缩（doBeforeStream 调用，委托给 CompactionEngine） ============

	/**
	 * 判断并执行压缩（委托给 CompactionEngine，自动压缩入口）。
	 * @param turnId 当前 turn 的 ID（用于构造 CompactionEnded.turnId）
	 * @param model 当前模型选择器（用于压缩调用 LLM）
	 * @param callbacks 压缩回调（推送 CompactionStarted/Delta/Ended），null 表示不推送
	 * @param cwd 工作区主工作目录（Layer 0 预算裁剪落盘用，透传给 CompactionEngine）
	 * @param stepId 触发压缩的 step（供 CompactionEnded 填 stepId，前端据此把压缩条嵌入该 step 内容之前）
	 * @return true 表示触发了压缩（messages 已重组）；false 表示未触发
	 */
	public boolean maybeCompact(TurnId turnId, ModelSelector model, CompactionCallbacks callbacks, Path cwd,
			StepId stepId) {
		// system 段 token 与 snapshot 同口径（统一委托 CompactionEngine.estimateText），
		// 传入压缩引擎纳入阈值判断，保证后端压缩判断与前端展示一致。
		// 项目规则 user 消息（rules + Yuemo.md）同样纳入预算：它独立于对话历史、压缩无法裁掉，视为保留段。
		long systemTokens = estimateReservedTokens();
		return compactionEngine.maybeCompact(turnId, callbacks, model, cwd, stepId, systemTokens);
	}

	/**
	 * 强制执行压缩（委托给 CompactionEngine，手动压缩入口）。
	 * <p>
	 * 用于 REST 触发的手动压缩（用户点击按钮）。绕过阈值判断，reason=MANUAL。内部完整执行： 调压缩内核 -> replaceByCompaction
	 * 同步重组 -> 重置游标 -> 发 CompactionEnded durable 事件。
	 * </p>
	 * @param compactionId 本次压缩产生的消息 ID（"cmsg_" 前缀）
	 * @param turnId 本次压缩归属的 turn ID（独立生成，"turn_" 前缀，调用方应预先发 TurnStarted 事件）
	 * @param model 当前模型选择器（用于压缩调用 LLM）
	 * @param callbacks 压缩回调（推送 CompactionStarted/Delta），null 表示不推送
	 * @param cwd 工作区主工作目录（Layer 0 预算裁剪落盘用，透传给 CompactionEngine）
	 * @return true 表示压缩成功，false 表示无需压缩（messages 为空或 summary 为空）
	 */
	public boolean compactManually(CompactionId compactionId, TurnId turnId, ModelSelector model,
			CompactionCallbacks callbacks, Path cwd) {
		return compactionEngine.compactManually(compactionId, turnId, callbacks, model, cwd);
	}

	/**
	 * 记录一次真实 LLM input tokens 锚点（委托给 CompactionEngine，供压缩粗筛判断）。
	 * <p>
	 * 由 {@code OrchestratorStreamCallbacks.onStepEnd}（doAfterStream）在拿到 LLM 返回的真实 usage
	 * 后调用， 使下一次 {@link #maybeCompact}（doBeforeStream）以该真实锚点为准作压缩判断，替代纯字符估算。
	 * </p>
	 * @param tokens 本次 LLM 调用的真实用量，null 或 input 非正数时忽略
	 */
	public void recordLlmInput(TokenUsage tokens) {
		compactionEngine.recordLlmInput(tokens);
	}

	// ============ 上下文快照（供 SSE 推送） ============

	/**
	 * 产出不可变快照（供前端 SSE 推送 ContextUpdated 事件）。
	 * <p>
	 * <b>展示口径含 system 段</b>：estimatedTokens 和 messageCount 包含 system 段，对齐实际发给 LLM 的整体上下文
	 * （{@link #contextMessages()} 拼入的单条 SystemMessage + 消息历史）。 而
	 * {@link CompactionEngine#accumulatedTokens()} 仍保持"不含 system 段"口径用于压缩阈值判断（设计文档：
	 * 压缩口径不含 system，system 段不参与压缩），此处仅在快照层面叠加 system 段，不影响压缩触发逻辑。
	 * </p>
	 * <p>
	 * token 估算口径由 {@link CompactionEngine#estimateText(String)} 统一委托
	 * {@code TokenEstimatorPort}，避免 messages 与 system 段用不同系数导致口径错位。
	 * </p>
	 * @param model 当前模型选择器（可能为 null，用于按模型动态计算压缩阈值）
	 * @return 当前 ChatContext 的统计快照
	 */
	public ChatContextSnapshot snapshot(ModelSelector model) {
		// 保留段 token（system 段 + 项目规则 user 消息）：与 CompactionEngine.estimateText 同口径
		long systemTokens = estimateReservedTokens();
		// 全量计算 messages token（不依赖 accumulatedTokens，确保 REST 查询场景也准确）
		long messageTokens = compactionEngine.estimateTotalTokens();
		int messageCount = messageStore.messages().size() + (promptStore.sections().isEmpty() ? 0 : 1)
				+ (userStore.isEmpty() ? 0 : 1);
		ContextWindowInfo window = compactionEngine.contextWindow(model);
		return new ChatContextSnapshot(messageTokens + systemTokens, window.autoCompactThreshold(),
				window.maxContextTokens(), window.reservedOutputTokens(), messageCount,
				compactionEngine.lastCompactionMessageId(), compactionEngine.lastCompactionAt());
	}

	/**
	 * 估算保留段 token（system 段 + 项目规则 user 消息 + 工具定义）。
	 * <p>
	 * 项目规则 user 消息（rules + Yuemo.md）与工具定义独立于 {@link MessageStore} 对话历史，同属保留段——
	 * 压缩无法裁掉它们，必须与 system 段一起纳入上下文预算与压缩阈值判断，保证实际发给 LLM 的上下文口径一致。
	 * </p>
	 * @return 保留段 token 累计值
	 */
	private long estimateReservedTokens() {
		long systemTokens = 0;
		for (PromptSection s : promptStore.sections()) {
			systemTokens += compactionEngine.estimateText(s.text());
		}
		String userText = userStore.combinedText();
		if (!userText.isEmpty()) {
			systemTokens += compactionEngine.estimateText(userText);
		}
		String toolsText = toolStore.combinedText();
		if (!toolsText.isEmpty()) {
			systemTokens += compactionEngine.estimateText(toolsText);
		}
		return systemTokens;
	}

}
