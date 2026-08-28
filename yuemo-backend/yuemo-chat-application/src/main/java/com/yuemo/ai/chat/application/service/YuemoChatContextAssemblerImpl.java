package com.yuemo.ai.chat.application.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import tools.jackson.databind.ObjectMapper;

import static com.yuemo.ai.chat.application.tool.HiddenToolClassifier.isSearchModeEffective;

import com.yuemo.ai.chat.application.event.EventBus;
import com.yuemo.ai.chat.application.tool.HiddenToolClassifier;
import com.yuemo.ai.chat.domain.enums.PromptChannel;
import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.AgentOrModelSwitchContext;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextDependencies;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.RequestRuntime;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.ChatContextAssembler;
import com.yuemo.ai.chat.domain.port.gateway.ToolReachabilityPort;
import com.yuemo.ai.chat.domain.port.gateway.ContextCompactor;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;
import com.yuemo.ai.chat.domain.port.gateway.TokenEstimatorPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryCompactionHook;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;

import org.springframework.stereotype.Component;

/**
 * 上下文组装器实现 —— 每个 turn 初始化 ChatContext + agent/model 切换时重载。
 * <p>
 * <b>turn 级容器</b>：ChatContext 为 turn 级聚合对象，由 {@link #initialize} 在每个 turn 开始时重建一次
 * （求值输入后经 {@code ChatContext.create} 内建全部组件，messages 为空），历史消息由
 * {@code ChatContextInitializer} 全量回放 jsonl 填充。
 * </p>
 *
 * <p>
 * 系统提示词段落的拼装职责已从 Assembler 抽离：每个段落由独立的 {@code @Component} 拼装类负责， 通过
 * {@code Map<SectionKey, Provider>} 注册，组装时按 {@link SectionKey#order()} 排序遍历全部 Provider 调用。
 * </p>
 * <p>
 * <b>Provider 自判产出</b>：Assembler 不做任何段级过滤，全量收集所有 {@link PromptSectionProvider} 并逐个调用
 * {@link PromptSectionProvider#provide(Context)},Provider 依据拼装上下文自行判断是否产出——上下文无相关内容时返回空
 * 列表即表示不产出该段（如子 Agent 场景的 AGENTS 防递归、无 Skills/MCP server/hidden 工具时为空的段落）。
 * </p>
 *
 * <p>
 * 组装流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant SR as SessionRuntime
 *     participant Asm as YuemoChatContextAssemblerImpl
 *     participant CC as ChatContext
 *     participant Init as ChatContextInitializer
 *
 *     Note over SR: 每个 turn 开始
 *     SR->>Asm: initialize(sessionId, workspace, model, agent, toolWhitelist, depth)
 *     Asm->>Asm: 求值 sections/rulesUserMessage/toolDefinitions/serializers
 *     Asm->>Asm: 构造 ChatContextDependencies
 *     Asm->>CC: ChatContext.create(deps)<br/>(内部创建 5 个组件)
 *     Asm-->>SR: ChatContext（messages 为空）
 *     SR->>Init: initialize(ctx, sessionId, workspace, projector)
 *     Note over Init: 注册同步订阅者 + 回放历史事件
 *
 *     Note over SR: agent/model 切换
 *     SR->>Asm: reloadForSwitch(sessionId, workspace, newModel, newAgent, newToolWhitelist)
 *     Asm->>Asm: 重新计算 sections + RequestRuntime
 *     Asm-->>SR: AgentOrModelSwitchContext(sections, toolWhitelist, runtime)
 *     SR->>SR: chatContext.onAgentOrModelSwitch(sections)
 *     SR->>SR: SR 更新自身 runtime/toolWhitelist
 * ```
 * @formatter:on
 */
@Component
public class YuemoChatContextAssemblerImpl implements ChatContextAssembler {

	/** 段落提供者注册表（按 SectionKey 索引，构造时从注入的 List 构建；覆盖 SYSTEM 与 USER 两通道） */
	private final Map<SectionKey, PromptSectionProvider> sectionProviderMap;

	/** 压缩内核 port（domain service，注入到 per-session ChatContext） */
	private final ContextCompactor contextCompactor;

	/** Token 估算器 port（注入到 per-session CompactionEngine，统一 token 估算口径） */
	private final TokenEstimatorPort tokenEstimator;

	/** 工具注册中心 port（按白名单提取工具定义，注入到 ToolStore） */
	private final ToolRegistry toolRegistry;

	/**
	 * 工具运行时可达性 port（每 turn 装配前 {@link #analyze()} 实时探测；替代旧 bash-only 端口，统一 bash/memory
	 * 过滤事实源）
	 */
	private final ToolReachabilityPort reachabilityPort;

	/** 事件服务（用于构造 EventPublisher 闭包，发布 CompactionEnded） */
	private final EventBus eventBus;

	/** 记忆压缩钩子（压缩完成后保存摘要为 SESSION_SUMMARY，可为 null 禁用） */
	private final MemoryCompactionHook memoryCompactionHook;

	/** Jackson 序列化器（注入 MessageStore 用于工具入参序列化） */
	private final ObjectMapper objectMapper;

	/**
	 * 构造器。
	 * @param sectionProviders 提示词段落提供者列表（统一接口，含 SYSTEM 与 USER 两通道；按 sectionKey() 构建 Map）
	 * @param contextCompactor 压缩内核 port
	 * @param tokenEstimator Token 估算器 port（统一 token 估算口径）
	 * @param toolRegistry 工具注册中心 port
	 * @param reachabilityPort 工具运行时可达性 port（探测不可用时过滤 Bash/记忆工具）
	 * @param eventBus 事件总线
	 * @param memoryCompactionHook 记忆压缩钩子（可为 null 禁用）
	 * @param objectMapper Jackson 序列化器
	 */
	public YuemoChatContextAssemblerImpl(List<PromptSectionProvider> sectionProviders,
			ContextCompactor contextCompactor, TokenEstimatorPort tokenEstimator, ToolRegistry toolRegistry,
			ToolReachabilityPort reachabilityPort, EventBus eventBus,
			@SuppressWarnings("SpringJavaInjectionPointsAutowiringInspection") MemoryCompactionHook memoryCompactionHook,
			ObjectMapper objectMapper) {
		this.sectionProviderMap = sectionProviders.stream()
			.collect(Collectors.toUnmodifiableMap(PromptSectionProvider::sectionKey, Function.identity()));
		this.contextCompactor = contextCompactor;
		this.tokenEstimator = tokenEstimator;
		this.toolRegistry = toolRegistry;
		this.reachabilityPort = reachabilityPort;
		this.eventBus = eventBus;
		this.memoryCompactionHook = memoryCompactionHook;
		this.objectMapper = objectMapper;
	}

	@Override
	public ChatContext initialize(SessionId sessionId, Workspace workspace, ModelSelector modelSelector,
			AgentDefinition agent, ToolWhitelist toolWhitelist, int subagentDepth, ToolMode toolMode,
			List<String> initialDynamicToolNames) {

		// 0. 统一口径：全量允许工具（白名单 ∩ 非 Agent 禁用），供系统提示词 deferred 计算与工具定义提取共用，
		// 与固定工具集计算完全一致
		Set<String> allAllowed = HiddenToolClassifier.computeAllAllowed(toolWhitelist.allowedToolNames(), agent,
				toolRegistry.allToolNames());
		// 剔除运行时不可用工具：每 turn 装配前实时探测一次 bash/记忆可达性（装好 bash 或改好记忆配置后无需重启，
		// 下一 turn 自动识别）；探测结果缓存于端口，供本 turn 环境段与工具过滤同源消费
		ToolReachabilityPort.ToolReachability reachability = reachabilityPort.analyze();
		allAllowed = filterUnavailableTools(allAllowed, reachability);

		// 1. 求值提示词分段（统一构建：profile 过滤 SYSTEM 通道 + USER 通道恒组装，按 SectionKey.order 排序分开）
		PromptAssembly prompt = buildSections(agent, workspace, subagentDepth, toolMode, allAllowed);
		List<PromptSection> systemSections = prompt.systemSections();
		List<PromptSection> userSections = prompt.userSections();

		// 2. 求值工具定义（按「白名单 ∩ 非 Agent 禁用」提取，非隐藏模式过滤元工具——与注入 tools 数组口径一致）
		Set<String> definitionNames = HiddenToolClassifier.computeDefinitionNames(toolMode, allAllowed);
		List<ToolDefinition> toolDefinitions = toolRegistry.listToolDefinitions(definitionNames);

		// 3. ToolStore 白名单统一为「有效白名单」：definitionNames 由 computeAllAllowed（全量 ∩
		// 白名单 ∩ 非 Agent 禁用）派生，本身即有效集（deferred 生效时为全量有效工具，否则再排除元工具）。
		// 不再因隐藏模式保留未过滤 agent 禁用工具的原始白名单，避免被禁用的工具在 ToolStore 中
		// 仍被当作「允许」（isAllowedTool 口径漂移）。
		ToolWhitelist storeWhitelist = new ToolWhitelist(definitionNames);

		// 4. 求值固定注入 tools 数组的工具名集合（构建时一次性确定，后续仅在 SEARCH 模式追加动态工具）。
		// 排序由 ToolStore.initialize 内部经 orderStable 完成（内置在前、MCP 在后、各自字典序），
		// 保证 tools 数组顺序跨重启稳定 → KV 缓存前缀稳定。查询方（loadedToolNames）只读不重算。
		Set<String> fixedToolNames = HiddenToolClassifier.computeFixedToolNames(toolMode, allAllowed, toolRegistry);

		// 5. 构造装配输入并交给聚合根 create 内部创建全部组件
		// ponytail: 序列化器与 EventPublisher 都在此处求值（方法引用/闭包），ChatContext.create 只做物理组装，
		// 不感知持久化与序列化细节；所有消息回流统一走 EventBus.publish → MessageStore.applyEvents，无双写路径。
		// 动态工具名单仅 SEARCH 模式生效时预装载（session 持久化的已发现工具，重启免重复搜索）；HIDDEN/ALL/退化
		// 一律传空集——从源头保证其 ToolStore.dynamic 恒空，存量脏数据与未来任何写入路径泄漏都无法混入 tools 数组。
		Set<String> preloadedDynamic = isSearchModeEffective(toolMode, allAllowed) && initialDynamicToolNames != null
				? new LinkedHashSet<>(initialDynamicToolNames) : Set.of();
		// 记忆压缩钩子按 per-turn 记忆激活标记门控：记忆未启用或 embedding 不可达（探索失败）时传 null，
		// CompactionEngine 压缩完成不再把摘要写入记忆库（记忆关闭时停止一切记忆写路径）。
		MemoryCompactionHook effectiveCompactionHook = reachability.memoryReachable() ? memoryCompactionHook : null;
		ChatContextDependencies deps = new ChatContextDependencies(sessionId, systemSections, userSections,
				storeWhitelist, toolDefinitions, fixedToolNames, preloadedDynamic, this::serializeToolInput,
				this::serializeStructured, contextCompactor, tokenEstimator, eventBus::publish,
				effectiveCompactionHook);
		return ChatContext.create(deps);
	}

	@Override
	public AgentOrModelSwitchContext reloadForSwitch(SessionId sessionId, Workspace workspace,
			ModelSelector newModelSelector, AgentDefinition newAgent, ToolWhitelist newToolWhitelist,
			ToolMode toolMode) {
		int subagentDepth = SystemPromptContext.MAIN_SESSION_DEPTH;

		// 0. 统一口径计算全量允许工具（与 initialize 一致）
		Set<String> allAllowed = HiddenToolClassifier.computeAllAllowed(newToolWhitelist.allowedToolNames(), newAgent,
				toolRegistry.allToolNames());
		// 复用当前 turn 已探测的可达性快照（turn 启动时 initialize 已 analyze，此处不重复探测，保证与工具过滤同源）
		allAllowed = filterUnavailableTools(allAllowed, reachabilityPort.current());

		// 1. 重新构建 SYSTEM 通道分段（profile 驱动 + deferred 预计算；agent 切换只影响 system 通道，
		// USER 通道规则/环境不随 agent 变，保持 turn 级不变）
		PromptAssembly prompt = buildSections(newAgent, workspace, subagentDepth, toolMode, allAllowed);
		List<PromptSection> sections = prompt.systemSections();

		// 2. 构造新 RequestRuntime
		RequestRuntime runtime = new RequestRuntime(workspace, newModelSelector,
				newAgent != null ? newAgent.name() : null, newAgent, subagentDepth);

		return new AgentOrModelSwitchContext(sections, newToolWhitelist, runtime);
	}

	/**
	 * 内容动态感知变更后重建 SYSTEM + USER 双通道提示词分段。
	 * <p>
	 * 由 {@code ContentChangeGauge} 检测到 skill/agent/rules/yuemo.md 磁盘变化后、经协调者调用： 复用
	 * {@link #buildSections} 一次求值两通道，内部按当前白名单与 Agent 计算 allAllowed，保证与 turn 级装配
	 * 口径完全一致。返回的二元组供调用方调用 {@code chatContext.rebuildPromptSections} 整体替换两个 PromptStore。
	 * </p>
	 * @param workspace 工作区聚合根
	 * @param agent 当前 Agent 定义（可 null）
	 * @param subagentDepth 子 Agent 递归深度
	 * @param toolMode 工具管理模式
	 * @param allowedToolNames 当前会话白名单工具名集合（经 {@code chatContext.allowedToolNames()} 取得）
	 * @return SYSTEM/USER 两通道分段（各自已按 SectionKey.order 排序）
	 */
	public PromptSectionsResult rebuildForContentChange(Workspace workspace, AgentDefinition agent, int subagentDepth,
			ToolMode toolMode, Set<String> allowedToolNames) {
		Set<String> allAllowed = HiddenToolClassifier.computeAllAllowed(allowedToolNames, agent,
				toolRegistry.allToolNames());
		allAllowed = filterUnavailableTools(allAllowed, reachabilityPort.current());
		PromptAssembly prompt = buildSections(agent, workspace, subagentDepth, toolMode, allAllowed);
		return new PromptSectionsResult(prompt.systemSections(), prompt.userSections());
	}

	/**
	 * 内容变更重拼结果载体（SYSTEM/USER 两通道分段，供 {@code rebuildForContentChange} 返回）。
	 */
	public record PromptSectionsResult(List<PromptSection> systemSections, List<PromptSection> userSections) {
	}

	/**
	 * 剔除当前运行时不可用的工具（探测驱动的运行时能力事实，与工具模式/白名单无关）。
	 * <p>
	 * <ul>
	 * <li><b>Bash</b>：Windows 上探测不可用（WSL 入口 App Execution Alias stub 未装 WSL）时， 从全量允许集剔除，
	 * 使 Bash 不进 LLM 可见的 tools 数组（固定集/定义集/白名单/deferred 全部随本集派生）， 根治「LLM 先调 Bash 失败数次才换
	 * PowerShell」的无效调用。</li>
	 * <li><b>记忆工具</b>：记忆未启用或 embedding 不可达时剔除 RecallMemory， 防止 LLM 调用了配置之外的能力。</li>
	 * </ul>
	 * 环境段提示（"- Bash: 不可用（请使用
	 * PowerShell）"）与工具过滤同源（{@link ToolReachabilityPort#current()}）， 文案与工具集保持一致。
	 * </p>
	 * @param allAllowed 全量允许工具名集合（{@code computeAllAllowed} 结果）
	 * @param reachability 当前 turn 已探测的工具可达性快照
	 * @return 剔除不可用工具后的集合（无不可用工具时原样返回，避免复制）
	 */
	static Set<String> filterUnavailableTools(Set<String> allAllowed,
			ToolReachabilityPort.ToolReachability reachability) {
		boolean bashUnreachable = !reachability.bashReachable() && allAllowed.contains(ToolType.BASH.toolName());
		boolean memoryUnreachable = !reachability.memoryReachable()
				&& memoryToolNames().stream().anyMatch(allAllowed::contains);
		if (!bashUnreachable && !memoryUnreachable) {
			return allAllowed;
		}
		Set<String> filtered = new HashSet<>(allAllowed);
		if (bashUnreachable) {
			filtered.remove(ToolType.BASH.toolName());
		}
		if (memoryUnreachable) {
			memoryToolNames().forEach(filtered::remove);
		}
		return filtered;
	}

	/** 记忆模块的工具名集合（记忆未启用或 embedding 不可达时整体剔除） */
	private static Set<String> memoryToolNames() {
		return Set.of(ToolType.RECALL_MEMORY.toolName());
	}

	/**
	 * 统一构建提示词分段（SYSTEM + USER 两通道，构建方式完全一致）。
	 * <p>
	 * 全量收集所有 {@link PromptSectionProvider}，按 {@link SectionKey#order()} 升序遍历调用统一的端口
	 * {@link PromptSectionProvider#provide(SystemPromptContext)}（返回 {@link List}），并按
	 * {@link PromptChannel} 分区收集：SYSTEM 通道并入 system 消息，USER 通道（rules/Yuemo.md、环境）作为 独立
	 * user 消息。Provider 依据上下文自行判断是否产出——返回空列表即表示不产出该段（如子 Agent 场景的 AGENTS 防递归、无 Skills/MCP
	 * server/隐藏工具时为空的段落），Assembler 不做任何段级过滤。
	 * </p>
	 * @param agent 当前 Agent（可 null；仅在装配进拼装上下文供 Provider 读取，Assembler 不做任何 agent 差异化判断）
	 * @param workspace 工作区聚合根
	 * @param subagentDepth 子 Agent 递归深度
	 * @param toolMode 工具管理模式
	 * @param allAllowed 全量允许的工具名集合（白名单 ∩ 非 Agent 禁用，由调用方统一计算）
	 * @return SYSTEM/USER 两通道分段（各自已按 SectionKey.order 排序）
	 */
	private PromptAssembly buildSections(AgentDefinition agent, Workspace workspace, int subagentDepth,
			ToolMode toolMode, Set<String> allAllowed) {
		// 1. 预计算隐藏工具名集合（供 HiddenToolsSectionProvider 渲染纯工具名列表；隐藏/搜索模式未生效时为空集）
		Set<String> deferred = HiddenToolClassifier.computeDeferred(toolMode, allAllowed, toolRegistry);

		// 2. 构造拼装上下文
		SystemPromptContext ctx = new SystemPromptContext(workspace, agent, subagentDepth, toolMode, deferred);

		// 3. 全量收集所有 Provider，按 SectionKey.order() 升序遍历调用；Provider 依据上下文自行判断是否产出，
		// 空列表即不产出该段。Assembler 不做任何段级过滤（不再有 SystemPromptProfile 声明式管理）。
		List<PromptSection> systemSections = new ArrayList<>();
		List<PromptSection> userSections = new ArrayList<>();
		sectionProviderMap.keySet().stream().sorted(Comparator.comparingInt(SectionKey::order)).forEach(key -> {
			PromptSectionProvider provider = sectionProviderMap.get(key);
			if (provider == null) {
				return;
			}
			List<PromptSection> produced = provider.provide(ctx);
			if (produced == null || produced.isEmpty()) {
				return;
			}
			if (key.channel() == PromptChannel.SYSTEM) {
				systemSections.addAll(produced);
			}
			else {
				userSections.addAll(produced);
			}
		});
		return new PromptAssembly(systemSections, userSections);
	}

	/**
	 * 序列化工具入参为 JSON 字符串（注入 MessageStore 用）。
	 * <p>
	 * ponytail: 与旧 ChatContextBuilder.extractInputArguments 行为对齐： 空入参返回空串，序列化失败退化为
	 * {@code "{}"}（避免 LLM API 因 arguments 非法 JSON 返回 400）。
	 * </p>
	 */
	private String serializeToolInput(Map<String, Object> input) {
		if (input == null || input.isEmpty()) {
			return "";
		}
		try {
			return objectMapper.writeValueAsString(input);
		}
		catch (Exception ex) {
			return "{}";
		}
	}

	/**
	 * 序列化工具结构化数据为 JSON 字符串（注入 MessageStore 用）。
	 * <p>
	 * 用于 ToolSuccess.result.content 为空、structured 非空时，把 structured 序列化为 JSON 文本喂给 LLM （对齐
	 * opencode tool-output-store.ts:142-147）。 序列化失败时退化为
	 * {@code String.valueOf(structured)}，保证不阻塞 LLM 上下文重建——与
	 * </p>
	 */
	private String serializeStructured(Object structured) {
		if (structured == null) {
			return "";
		}
		try {
			return objectMapper.writeValueAsString(structured);
		}
		catch (Exception ex) {
			return String.valueOf(structured);
		}
	}

	/**
	 * SYSTEM / USER 两通道分段的结果载体（{@link #buildSections} 返回值）。
	 *
	 * @param systemSections SYSTEM 通道分段（已按 SectionKey.order 排序，受 profile 过滤）
	 * @param userSections USER 通道分段（已按 SectionKey.order 排序，恒组装；环境段 order 最大排最末）
	 */
	private record PromptAssembly(List<PromptSection> systemSections, List<PromptSection> userSections) {
	}

}
