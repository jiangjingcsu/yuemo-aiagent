package com.yuemo.ai.chat.domain.model.chatcontext;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolInfo;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolDefinition;

/**
 * 工具定义容器 —— ChatContext 5 个内部组件之一。
 * <p>
 * 与 {@link SystemPromptStore}/{@link RulesUserMessageStore} 平行的工具容器：持有本 session（turn）暴露给
 * LLM 的 工具白名单与工具定义列表，turn 级固定（由 {@link ChatContext#create} 内建，每次 turn 重建注入）。 对齐 Claude
 * Code 的 {@code query.tools} / opencode 的 {@code LLMRequest.tools}，让 ChatContext
 * 成为真正完整的上下文容器（messages + tools）。
 * </p>
 * <p>
 * <b>职责</b>：
 * </p>
 * <ul>
 * <li>持有 {@link ToolWhitelist}（决定本 turn 暴露哪些工具给 LLM）与 {@link ToolDefinition} 列表（name +
 * description + inputSchema）</li>
 * <li>提供 {@link #combinedText()} 拼接工具定义的文本供 token 预算估算（工具定义为固定开销，压缩无法裁掉， 与 system/rules
 * 同属保留段）</li>
 * <li>提供 {@link #loadedToolNames()} 返回实际注入 tools 数组的完整名单（固定在前 + SEARCH 动态装载保序在后），
 * 是唯一对外读口径；fixed/dynamic 内部字段仅服务于该名单组装与 session 持久化区分</li>
 * </ul>
 * <p>
 * <b>线程安全</b>：白名单/定义/固定集为 {@code volatile} 不可变快照（与 {@link SystemPromptStore} 对齐），单写多读无需锁；
 * 动态工具名单的读-改-写合并由内部 {@link ReentrantLock} 保护（虚拟线程环境下禁止 synchronized，防 pin 平台线程）。
 * </p>
 */
public final class ToolStore {

	/** 工具白名单（不可变快照） */
	private volatile ToolWhitelist whitelist = ToolWhitelist.none();

	/** 工具定义列表（不可变快照） */
	private volatile List<ToolDefinition> definitions = List.of();

	/** 固定注入 tools 数组的工具名集合（不可变快照，由编排层在注入前记录） */
	private volatile Set<String> fixedToolNames = Set.of();

	/**
	 * 搜索模式已动态装载的工具名集合（不可变快照，由 {@code SearchToolsToolExecutor} 记录）。
	 * <p>
	 * 仅 {@code ToolMode.SEARCH} 生效时使用：SearchTools 发现工具后把目标工具名合并进本集合， 编排层在每轮 LLM 调用前经
	 * {@code loadedToolNames()} 读取并合并进 tools 数组， 使 LLM 可直接调用（无需中转）。
	 * </p>
	 * <p>
	 * <b>保序（LinkedHashSet）</b>：迭代顺序即装载顺序。tools 数组中动态工具按本集合顺序<b>追加到固定工具之后</b>， 只有顺序稳定，每轮
	 * LLM 调用的 tools 前缀才能命中 KV 缓存；重启后从 session 预装载时同样保持该顺序， 避免同一 session 重复搜索导致顺序漂移。此前用
	 * {@code Set.copyOf}（HashSet）会丢失顺序，导致 tools 数组顺序不稳定、 KV 缓存频繁失效。
	 * </p>
	 */
	private volatile Set<String> dynamicToolNames = Collections.unmodifiableSet(new LinkedHashSet<>());

	/**
	 * 动态工具名单合并锁（虚拟线程 + ReentrantLock，禁止 synchronized 防 pin 平台线程；保护 recordDynamicToolNames
	 * 读-改-写）
	 */
	private final ReentrantLock dynamicRecordLock = new ReentrantLock();

	/**
	 * 初始化（Assembler 每次 turn 调用，工具集在构建时一次性确定）。
	 * <p>
	 * 固定工具集与已搜索动态工具集都在<b>构建时</b>注入：固定集经 {@link #orderStable} 内部完成稳定排序（内置在前、MCP
	 * 在后、各自字典序），动态集按 session 预装载顺序原样保留。 构建后内部只读（经 {@link #loadedToolNames()}/
	 * {@link #isLoadedTool} 对外读取）——运行期仅通过 {@link #recordDynamicToolNames} 追加搜索模式新装载的动态工具，
	 * 不再重复排序或重注入。
	 * </p>
	 * @param whitelist 工具白名单，不能为 null
	 * @param definitions 工具定义列表，null 视为空列表
	 * @param fixedToolNames 固定注入 tools 数组的工具名集合（null 视为空集，内部稳定排序）
	 * @param dynamicToolNames 重启后从 session 预装载的已搜索动态工具名集合（null 视为空集，保序保留）
	 */
	public void initialize(ToolWhitelist whitelist, List<ToolDefinition> definitions, Set<String> fixedToolNames,
			Set<String> dynamicToolNames) {
		if (whitelist == null) {
			throw new IllegalArgumentException("工具白名单不能为空");
		}
		this.whitelist = whitelist;
		this.definitions = definitions != null ? List.copyOf(definitions) : List.of();
		this.fixedToolNames = orderStable(fixedToolNames);
		this.dynamicToolNames = dynamicToolNames != null && !dynamicToolNames.isEmpty()
				? Collections.unmodifiableSet(new LinkedHashSet<>(dynamicToolNames))
				: Collections.unmodifiableSet(new LinkedHashSet<>());
	}

	/**
	 * 记录搜索模式动态装载的工具名集合（由 {@code SearchToolsToolExecutor} 在发现后调用）。
	 * <p>
	 * <b>合并而非替换</b>：在既有已装载工具基础上<b>追加</b>新工具（保序去重），而非覆盖整集合。 理由有二：一是重启后 {@link #initialize}
	 * 已预装载 session 持久化的名单，随后 SearchTools 发现的新工具必须累加而非覆盖；二是同一 turn 内可能多次调用
	 * SearchTools，若替换会相互覆盖丢失先前装载的工具。 空集/ null 视为无新工具，是 no-op（不清空既有名单）。
	 * </p>
	 * <p>
	 * <b>原子性</b>：读-改-写 + 返回值计算用 {@link ReentrantLock}
	 * 包成原子区——并行工具调用（ParallelToolCallingManager 支持同 turn 并行执行多个
	 * SearchTools）时，若并发基于同一旧快照合并，后写者会覆盖先写者导致工具丢失。 加锁后合并串行化， 每次调用都基于最新名单追加，杜绝丢失。
	 * </p>
	 * <p>
	 * <b>返回值即变更信号</b>：调用方（编排层）据返回值驱动持久化与事件推送——有真实合并返回合并后全量名单（保序）， 无变化返回
	 * null（不落盘、不推事件）。替代原先调用方依赖「先读快照再比较」的双重变更检测，变更判定内聚于此。
	 * </p>
	 * @param dynamicToolNames 本次新发现的动态装载工具名集合（保序；null 视为空集）
	 * @return 有真实合并时返回合并后全量动态名单（不可变，保序）；入参为空或全部已存在时返回 null
	 */
	public Set<String> recordDynamicToolNames(Set<String> dynamicToolNames) {
		if (dynamicToolNames == null || dynamicToolNames.isEmpty()) {
			return null;
		}
		dynamicRecordLock.lock();
		try {
			// 既有名单保序在前，新工具按传入顺序追加（LinkedHashSet 去重且保序）
			Set<String> merged = new LinkedHashSet<>(this.dynamicToolNames);
			if (!merged.addAll(dynamicToolNames)) {
				return null;
			}
			this.dynamicToolNames = Collections.unmodifiableSet(merged);
			return merged;
		}
		finally {
			dynamicRecordLock.unlock();
		}
	}

	/**
	 * 判断工具是否已可调用（固定注入 或 搜索模式动态装载）。
	 * <p>
	 * 供 SearchTools/SearchExtraTools 判断目标工具是否已加载（已加载则提示直接调用、勿中转/勿重复发现）。 与 fixed
	 * 判定（{@code fixedToolNames.contains}）的差异：本方法额外纳入 {@code dynamicToolNames}
	 * （搜索模式动态装载的工具等同于已加载）。
	 * </p>
	 * @param toolName 工具名（内置 PascalCase 或 MCP 前缀名）
	 * @return true 表示该工具已可调用、LLM 可直接 emit 其 tool_use
	 */
	public boolean isLoadedTool(String toolName) {
		return fixedToolNames.contains(toolName) || dynamicToolNames.contains(toolName);
	}

	/**
	 * 返回已可调用的工具名集合（固定注入 {@code fixedToolNames} ∪ 搜索模式动态装载 {@code dynamicToolNames}）。
	 * <p>
	 * 与 {@link #isLoadedTool} 口径完全一致：本方法是集合视图，供上下文信息展示「已加载工具」区块 ——
	 * 三模式下该集合与白名单差异显著（HIDDEN/SEARCH 远小于白名单，SEARCH 随 turn 动态增长）。
	 * </p>
	 * <p>
	 * <b>保序</b>：固定工具按 {@link #orderStable} 排序在前（内置在前、MCP 在后、各自字典序——跨重启稳定），
	 * 动态工具按装载顺序排在最后，与 tools 数组的注入顺序一致（固定工具先注入、 动态工具追加在末尾）， 前端展示顺序与服务器 tools
	 * 数组对齐，避免「动态装载的工具却排在最前」的错位。
	 * </p>
	 * @return 已加载工具名集合（固定在前 + 动态保序在后，不可变快照）
	 */
	public Set<String> loadedToolNames() {
		Set<String> result = new LinkedHashSet<>(orderStable(fixedToolNames));
		result.addAll(dynamicToolNames);
		return Collections.unmodifiableSet(result);
	}

	/**
	 * 固定工具名稳定排序：内置工具（非 {@code mcp__} 前缀）在前、MCP 工具在后，各自按字典序。
	 * <p>
	 * {@code fixedToolNames} 源自 {@code computeFixedToolNames} 的 HashSet 与
	 * {@code Set.copyOf}， 迭代顺序依赖 hash 桶布局，重启后随 {@code allToolNames()}（亦为
	 * HashSet）的桶布局漂移而不同， 导致 tools 数组顺序不稳定、KV 缓存前缀频繁失效。此处统一改为确定性排序：内置/MCP 分组 + 字典序，
	 * 与工具名本身一一对应，跨重启完全不变。
	 * </p>
	 * @param toolNames 固定工具名集合（可为空）
	 * @return 稳定排序后的保序集合（不可变，固定内置在前 + MCP 字典序在后）
	 */
	public static Set<String> orderStable(Set<String> toolNames) {
		if (toolNames == null || toolNames.isEmpty()) {
			return Collections.emptySet();
		}
		// 内置工具（PascalCase）与 MCP 工具（mcp__ 前缀）分组，组内字典序
		// 升序排序时 false(0) 在前：内置工具 startsWith(mcp__)=false 排前，MCP 工具 true 排后
		Set<String> ordered = toolNames.stream()
			.sorted(Comparator.comparing((String name) -> name.startsWith(McpToolInfo.TOOL_NAME_PREFIX))
				.thenComparing(String::compareTo))
			.collect(Collectors.toCollection(LinkedHashSet::new));
		return Collections.unmodifiableSet(ordered);
	}

	/**
	 * 判断工具是否被当前会话白名单允许（委托内部 {@link ToolWhitelist#allows}，不对外暴露值对象）。
	 * <p>
	 * 仅暴露行为化谓词，避免调用方夺得 {@link ToolWhitelist} 后自行 `.allows()/.allowedToolNames()` 造成口径漂移。
	 * </p>
	 * @param toolName 工具名（内置 PascalCase 或 MCP 前缀名）
	 * @return true 表示该工具在会话白名单内
	 */
	public boolean isAllowedTool(String toolName) {
		return whitelist.allows(toolName);
	}

	/**
	 * 返回当前会话允许使用的工具名集合（白名单工具全集，不可变快照）。
	 * <p>
	 * 仅暴露 {@code Set<String>} 名字而非内部 {@link ToolWhitelist} 值对象，供发现/搜索语料、上下文展示等
	 * 只读消费方直接使用，避免其接触并驱动内部值对象。
	 * </p>
	 * @return 白名单工具名集合（不可变）
	 */
	public Set<String> allowedToolNames() {
		return whitelist.allowedToolNames();
	}

	/**
	 * 是否无任何工具定义。
	 * @return true 表示无工具定义
	 */
	public boolean isEmpty() {
		return definitions.isEmpty();
	}

	/**
	 * 拼接工具定义的文本（供 token 预算估算）。
	 * <p>
	 * 每个工具经 {@link ToolDefinition#toEstimableText()} 展开，用 {@code \n\n} 分隔。
	 * </p>
	 * <p>
	 * <b>口径与实际注入对齐</b>：已加载工具集（{@code fixedToolNames} ∪ {@code dynamicToolNames}，经
	 * {@link #loadedToolNames()} 取）已存在时，只统计<b>实际注入 tools 数组</b>的工具——隐藏/搜索模式下未装载的 隐藏工具不进
	 * tools 数组、不计入保留段预算，避免预算虚高导致压缩阈值提前触发（省 token 的价值被抵消）。 SEARCH 模式动态装载 的工具已注入 tools
	 * 数组，故一并计入，保证压缩阈值随装载增长正确触发。 已加载集为空时（REST 查询 snapshot 等未启动 turn 的场景）回退全量定义，避免工具 token
	 * 低估。
	 * </p>
	 * @return 工具定义文本（无工具时为空串）
	 */
	public String combinedText() {
		if (definitions.isEmpty()) {
			return "";
		}
		Set<String> loaded = loadedToolNames();
		Stream<ToolDefinition> defs = loaded.isEmpty() ? definitions.stream()
				: definitions.stream().filter(d -> loaded.contains(d.name()));
		return defs.map(ToolDefinition::toEstimableText).collect(Collectors.joining("\n\n"));
	}

}