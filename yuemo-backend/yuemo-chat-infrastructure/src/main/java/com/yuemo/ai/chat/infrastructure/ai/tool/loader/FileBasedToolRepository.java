package com.yuemo.ai.chat.infrastructure.ai.tool.loader;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.port.registry.ToolRepository;

import org.springframework.stereotype.Repository;

import jakarta.annotation.PostConstruct;

import lombok.extern.slf4j.Slf4j;

/**
 * 基于文件的工具仓储实现（infrastructure 层）。
 * <p>
 * 启动时（{@link PostConstruct}）遍历所有已注册的 {@link ToolType} 枚举值，对每个<b>已 DDD 化</b>的类型： 调
 * {@link ToolAssembler#assembleTool(ToolType)} 加载 spec + 创建聚合根实例，缓存到 {@code toolName → Tool} 映射。
 * 未 DDD 化的占位工具（{@link ToolType#isDddEnabled()} 返回 false，如 {@code SCHEDULE_WAKEUP}）被跳过，
 * 它们仅用于工具名常量声明与 Agent frontmatter 引用，无 Java 实现类。
 * </p>
 *
 * <p>
 * <b>工具来源</b>：{@link ToolType} 枚举是工具的唯一注册声明——每完成一个工具的 DDD 迁移， 把对应枚举值的
 * {@code policyFactory} 从 {@code null} 替换为 {@code () -> new XxxToolPolicy()}， 本仓储自动加载。无需额外的 ToolRegistration
 * Bean。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：
 * </p>
 * <ul>
 * <li>本仓储只做「遍历枚举 + 调 assembler + 缓存」，不做业务判断</li>
 * <li>不变量校验由 {@code ToolSpec} 紧凑构造器 + {@code Tool.create} 工厂方法负责</li>
 * <li>文件 IO 由 {@link ToolFileReader} 负责</li>
 * <li>原始数据→值对象翻译由 {@link ToolAssembler} 负责</li>
 * </ul>
 *
 * <p>
 * 仓储构建与查询流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     subgraph 启动期 PostConstruct
 *         A["遍历 ToolType.values()"] --> A1{"isDddEnabled()?"}
 *         A1 -- 否 --> A2["跳过（占位工具）"]
 *         A1 -- 是 --> B["assembler.assembleTool(type)"]
 *         B --> C["缓存 toolName → Tool"]
 *         C --> A
 *     end
 *     subgraph 运行期查询
 *         D["findById(toolName)"] --> E["cache.get(toolName)"]
 *         E --> F["返回 Optional<Tool>"]
 *     end
 * ```
 * @formatter:on
 */
@Repository
@Slf4j
public class FileBasedToolRepository implements ToolRepository {

	private final ToolAssembler assembler;

	/** 工具实例缓存（toolName → 聚合根），启动时填充，reload 时替换 */
	private final Map<String, Tool> cache = new ConcurrentHashMap<>();

	public FileBasedToolRepository(ToolAssembler assembler) {
		this.assembler = assembler;
	}

	/**
	 * 启动时构建所有已 DDD 化的工具聚合根实例。
	 * <p>
	 * 遍历 {@link ToolType} 枚举的所有值，跳过未 DDD 化的占位工具（{@link ToolType#isDddEnabled()} 返回
	 * false）， 对已 DDD 化的每个类型调 {@link ToolAssembler#assembleTool(ToolType)} 构建聚合根。
	 * 任一工具构建失败抛异常导致应用启动失败（fail-fast，暴露配置缺失或定义错误）。
	 * </p>
	 */
	@PostConstruct
	void init() {
		for (ToolType type : ToolType.values()) {
			if (!type.isDddEnabled()) {
				log.debug("[TOOL-REPO] 跳过占位工具: {}（无 Java 实现类）", type.toolName());
				continue;
			}
			Tool tool = assembler.assembleTool(type);
			cache.put(type.toolName(), tool);
		}
		log.info("[TOOL-REPO] 初始化完成，共加载 {} 个 DDD 工具聚合根: {}", cache.size(), cache.keySet());
	}

	@Override
	public Optional<Tool> findById(String toolName) {
		return Optional.ofNullable(cache.get(toolName));
	}

	@Override
	public List<Tool> findAll() {
		return List.copyOf(cache.values());
	}

	/**
	 * 重新加载指定工具的定义并重建聚合根实例。
	 * <p>
	 * 重新读文件 + 翻译 + 构建聚合根，替换缓存中的旧实例。 未在 {@link ToolType} 注册或未 DDD 化的工具名静默忽略。
	 * </p>
	 * @param toolName 工具名；未注册或未 DDD 化时静默忽略
	 */
	@Override
	public void reload(String toolName) {
		ToolType type;
		try {
			type = ToolType.fromToolName(toolName);
		}
		catch (IllegalArgumentException e) {
			log.warn("[TOOL-REPO] reload 忽略未注册的工具: {}", toolName);
			return;
		}
		if (!type.isDddEnabled()) {
			log.debug("[TOOL-REPO] reload 忽略占位工具: {}（无 Java 实现类）", toolName);
			return;
		}
		Tool tool = assembler.assembleTool(type);
		cache.put(toolName, tool);
		log.info("[TOOL-REPO] reload 完成: {}", toolName);
	}

}
