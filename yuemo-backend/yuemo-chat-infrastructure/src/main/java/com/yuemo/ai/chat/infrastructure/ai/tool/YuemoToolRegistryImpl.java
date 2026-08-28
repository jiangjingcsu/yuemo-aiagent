package com.yuemo.ai.chat.infrastructure.ai.tool;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolDefinition;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolDescription;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ExtraLogPort;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRepository;
import com.yuemo.ai.chat.infrastructure.ai.mcp.YuemoMcpToolCallbackProvider;
import com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutputStore;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * 工具注册中心（DDD 装配层）。
 * <p>
 * 启动时从 {@link ToolRepository} 获取所有 DDD 工具聚合根，按 {@link ToolType} 与对应 {@link ToolExecutor}
 * 配对， 构造 {@link DomainToolCallbackAdapter}（实现 {@link ToolCallback}），建立「工具名 → 适配器」映射。
 * </p>
 *
 * <p>
 * 工具本身为无状态单例（聚合根 + 执行器），请求级状态（cwd、监听器、主模型选择器）通过
 * {@link org.springframework.ai.chat.model.ToolContext} 在调用时传递，无需在此创建实例。
 * </p>
 *
 * <p>
 * 同时实现两个端口：
 * </p>
 * <ul>
 * <li>domain 端口 {@link ToolRegistry}：提供工具规格查询（{@code allToolNames}/{@code reload}），
 * 不含 Spring AI 框架类型，供 domain/application 层依赖。</li>
 * <li>infra 端口 {@link ToolCallbackProvider}：提供 {@code getTools} 返回 Spring AI
 * {@link ToolCallback}，含框架类型，仅供 infrastructure 适配器依赖。</li>
 * </ul>
 *
 * <p>
 * <b>装配流程</b>：Spring 保证 {@link ToolRepository} 的 {@code @PostConstruct}（加载所有 Tool 聚合根）
 * 先于本类构造执行，故构造器内可直接读 {@code toolRepository.findAll()} 拿到已就绪的聚合根。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["构造器注入: ToolRepository + List<ToolExecutor> + ObjectMapper + ToolConfigPort"] --> B["buildCallbacks()"]
 *     B --> C["遍历 toolRepository.findAll()"]
 *     C --> D["按 tool.type() 查 executors map"]
 *     D --> E["new DomainToolCallbackAdapter(tool, executor, ...)"]
 *     E --> F["缓存 toolName → adapter"]
 *     F --> G["volatile callbacks 替换"]
 *     H["reload()"] --> I["逐个 toolRepository.reload(name)"]
 *     I --> J["重建 adapters map（新 Tool 实例）"]
 *     J --> G
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class YuemoToolRegistryImpl implements ToolRegistry, ToolCallbackProvider {

	/** 工具仓储（提供 DDD 聚合根，启动时加载，reload 时刷新） */
	private final ToolRepository toolRepository;

	/** 执行器映射（ToolType → ToolExecutor，启动期确定，不变） */
	private final Map<ToolType, ToolExecutor<?>> executors;

	/** Jackson ObjectMapper（构造 DomainToolCallbackAdapter 传入） */
	private final ObjectMapper objectMapper;

	/** 工具配置端口（构造 DomainToolCallbackAdapter 传入） */
	private final ToolConfigPort toolConfigPort;

	/** 工具输出外置存储（Spring 单例，构造 DomainToolCallbackAdapter 传入） */
	private final ToolOutputStore toolOutputStore;

	private final YuemoMcpToolCallbackProvider mcpToolProvider;

	/** 额外日志端口（构造 DomainToolCallbackAdapter 传入，记录工具入参 JSON 解析失败现场） */
	private final ExtraLogPort extraLogPort;

	/** 内置工具适配器映射（toolName → DomainToolCallbackAdapter），volatile 保证 reload 后可见性 */
	private volatile Map<String, DomainToolCallbackAdapter> callbacks;

	public YuemoToolRegistryImpl(ToolRepository toolRepository, List<ToolExecutor<?>> executors,
			ObjectMapper objectMapper, ToolConfigPort toolConfigPort, ToolOutputStore toolOutputStore,
			YuemoMcpToolCallbackProvider mcpToolProvider, ExtraLogPort extraLogPort) {
		this.toolRepository = toolRepository;
		this.executors = executors.stream()
			.collect(Collectors.toUnmodifiableMap(ToolExecutor::supportType, Function.identity()));
		this.objectMapper = objectMapper;
		this.toolConfigPort = toolConfigPort;
		this.toolOutputStore = toolOutputStore;
		this.mcpToolProvider = mcpToolProvider;
		this.extraLogPort = extraLogPort;
		this.callbacks = buildCallbacks();
		log.info("[TOOL-REGISTER] 初始化完成，共注册 {} 个内置工具: {}", callbacks.size(), callbacks.keySet());
	}

	/**
	 * 构造内置工具适配器映射。
	 * <p>
	 * 遍历 {@link ToolRepository#findAll()} 返回的 DDD 聚合根，按 {@link Tool#type()} 从
	 * {@code executors} map 查找配对执行器，构造 {@link DomainToolCallbackAdapter}。 缺少执行器的工具直接抛
	 * {@link IllegalStateException}（fail-fast，暴露装配遗漏）。
	 * </p>
	 * @return 不可变映射（toolName → 适配器）
	 */
	private Map<String, DomainToolCallbackAdapter> buildCallbacks() {
		Map<String, DomainToolCallbackAdapter> map = new HashMap<>();
		for (Tool tool : toolRepository.findAll()) {
			ToolExecutor<?> executor = executors.get(tool.type());
			if (executor == null) {
				throw new IllegalStateException(
						"工具 " + tool.toolName() + " 缺少 ToolExecutor（supportType=" + tool.type() + "）");
			}
			DomainToolCallbackAdapter adapter = new DomainToolCallbackAdapter(tool, executor, objectMapper,
					toolConfigPort, toolOutputStore, extraLogPort);
			map.put(tool.toolName(), adapter);
		}
		return Map.copyOf(map);
	}

	/**
	 * 获取所有已注册工具名（内置 + MCP 统一口径）。
	 * <p>
	 * 与 {@link #getTools(Set)} 保持一致的工具全集：内置工具来自 {@code callbacks} Map，MCP 工具来自
	 * {@link YuemoMcpToolCallbackProvider}。两者合并返回，保证白名单（{@code ToolWhitelist.all(allToolNames())}）
	 * 能覆盖 MCP 工具，MCP 工具因此真正推送给 LLM。
	 * </p>
	 */
	@Override
	public Set<String> allToolNames() {
		return collectAllToolNames();
	}

	/**
	 * 收集工具全集名称（内置 + MCP）。
	 * <p>
	 * 作为 {@link #allToolNames()} 的工具集合唯一来源，避免与 {@link #getTools(Set)} 出现两套口径导致遗漏。 MCP
	 * 工具名动态变化，每次调用实时从 {@link YuemoMcpToolCallbackProvider} 拉取（其内部有缓存）。
	 * </p>
	 */
	private Set<String> collectAllToolNames() {
		Set<String> names = new HashSet<>(callbacks.keySet());
		for (ToolCallback cb : mcpToolProvider.getMcpToolCallbacks()) {
			names.add(cb.getToolDefinition().name());
		}
		return names;
	}

	/**
	 * 获取所有已注册工具的描述（内置 + MCP 合并，按工具名排序）。
	 * <p>
	 * 与 {@link #allToolNames()} 保持同一工具全集口径（内置 {@code callbacks} + MCP）：内置工具 scope 为
	 * {@link ResourceScope#EMBEDDED}，MCP 工具 scope 为 {@link ResourceScope#GLOBAL}（MCP
	 * 为全局配置来源）。 修复上下文面板「工具白名单」/设置页缺 MCP 工具的展示问题。
	 * </p>
	 */
	@Override
	public List<ToolDescription> listToolDescriptions() {
		List<ToolDescription> builtin = callbacks.values()
			.stream()
			.map(cb -> new ToolDescription(cb.getToolDefinition().name(), cb.getToolDefinition().description(),
					ResourceScope.EMBEDDED))
			.toList();
		List<ToolDescription> mcp = mcpToolProvider.getMcpToolCallbacks()
			.stream()
			.map(cb -> new ToolDescription(cb.getToolDefinition().name(), cb.getToolDefinition().description(),
					ResourceScope.GLOBAL))
			.toList();
		return Stream.concat(builtin.stream(), mcp.stream())
			.sorted(Comparator.comparing(ToolDescription::name, String::compareToIgnoreCase))
			.toList();
	}

	/**
	 * 按白名单获取工具定义列表（内置 + MCP 合并，含完整 schema）。
	 * <p>
	 * 直接从 {@link ToolCallback#getToolDefinition()} 提取 name/description/inputSchema，
	 * 供上下文容器 {@code ToolStore} 持有。与 {@link #getTools(Set)} 保持同一工具全集口径（内置
	 * {@code callbacks} + MCP）， 白名单中不存在的工具名静默跳过。
	 * </p>
	 */
	@Override
	public List<ToolDefinition> listToolDefinitions(Set<String> allowedNames) {
		Map<String, ToolCallback> all = new HashMap<>();
		for (Map.Entry<String, DomainToolCallbackAdapter> e : callbacks.entrySet()) {
			all.put(e.getKey(), e.getValue());
		}
		for (ToolCallback cb : mcpToolProvider.getMcpToolCallbacks()) {
			all.put(cb.getToolDefinition().name(), cb);
		}
		return allowedNames.stream()
			.map(all::get)
			.filter(Objects::nonNull)
			.map(cb -> new ToolDefinition(cb.getToolDefinition().name(), cb.getToolDefinition().description(),
					cb.getToolDefinition().inputSchema()))
			.toList();
	}

	/**
	 * 查询工具的危险类别。
	 * <p>
	 * 内置工具均为 {@link DomainToolCallbackAdapter}，调用其 {@code toolCategory()} 返回类别； MCP 工具不在
	 * {@code callbacks} map 中，由 {@code PermissionGuard} 按"未识别"处理，默认走 Ask 询问策略。
	 * </p>
	 */
	@Override
	public Optional<ToolCategory> categoryOf(String toolName) {
		DomainToolCallbackAdapter adapter = callbacks.get(toolName);
		if (adapter != null) {
			return Optional.of(adapter.toolCategory());
		}
		return Optional.empty();
	}

	/**
	 * 判断指定 MCP 工具是否声明了 {@code _meta.alwaysLoad=true}（永不隐藏）。
	 * <p>
	 * 委托 {@link YuemoMcpToolCallbackProvider#isAlwaysLoad}，供 application 层在隐藏工具功能开启时 判定
	 * MCP 工具是否固定注入 tools 数组。
	 * </p>
	 */
	@Override
	public boolean isAlwaysLoad(String toolName) {
		return mcpToolProvider.isAlwaysLoad(toolName);
	}

	/**
	 * 按白名单获取 ToolCallback 列表（内置 + MCP 合并）。
	 * <p>
	 * 内置工具从 {@code callbacks} Map 查；MCP 工具从 {@link YuemoMcpToolCallbackProvider} 按白名单过滤。
	 * 两者合并后返回。白名单中不存在的工具名静默跳过。
	 * </p>
	 */
	@Override
	public List<ToolCallback> getTools(Set<String> allowedNames) {
		List<ToolCallback> builtin = allowedNames.stream()
			.map(callbacks::get)
			.filter(Objects::nonNull)
			.map(cb -> (ToolCallback) cb)
			.toList();
		List<ToolCallback> mcp = mcpToolProvider.getMcpToolCallbacks(allowedNames);
		if (mcp.isEmpty()) {
			return builtin;
		}
		List<ToolCallback> merged = new ArrayList<>(builtin.size() + mcp.size());
		merged.addAll(builtin);
		merged.addAll(mcp);
		return merged;
	}

	/**
	 * 重新加载所有工具定义。
	 * <p>
	 * 逐个调 {@link ToolRepository#reload(String)} 刷新聚合根缓存（重新读文件 + 翻译 + 构建聚合根）， 随后用新的 Tool
	 * 实例重建 {@link DomainToolCallbackAdapter} 映射。 执行器/ObjectMapper/ToolConfigPort
	 * 为无状态单例，可直接复用。
	 * </p>
	 * <p>
	 * ponytail: 非原子两步刷新——reload 期间并发读仍用旧 {@code callbacks} 快照，自洽； 重建完成后 volatile
	 * 替换使后续读拿到新映射。reload 是低频手动操作，未引入全局锁。
	 * </p>
	 */
	@Override
	public void reload() {
		for (String toolName : callbacks.keySet()) {
			toolRepository.reload(toolName);
		}
		this.callbacks = buildCallbacks();
		log.info("[TOOL-REGISTER] reload 完成，已重新加载 {} 个工具的定义", callbacks.size());
	}

}
