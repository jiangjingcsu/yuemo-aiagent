package com.yuemo.ai.chat.domain.port.registry;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolDefinition;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolDescription;

/**
 * 工具注册中心端口：查询/获取工具规格。
 * <p>
 * 由 infrastructure 层实现，提供已注册的所有工具规格。 提供工具规格查询能力，支持按名查找和列表查询。
 * </p>
 */
public interface ToolRegistry extends Reloadable {

	/**
	 * 获取所有已注册工具名（便捷方法，用于构建 ToolWhitelist.all）
	 */
	Set<String> allToolNames();

	/**
	 * 获取所有已注册工具的描述（用于设置页展示）。
	 * <p>
	 * 默认实现按工具名排序的简单映射，infrastructure 层应覆盖此方法直接从 ToolCallback 拿描述，避免双次遍历。
	 * </p>
	 */
	default List<ToolDescription> listToolDescriptions() {
		return allToolNames().stream()
			.sorted(String::compareToIgnoreCase)
			.map(name -> new ToolDescription(name, "", ResourceScope.EMBEDDED))
			.toList();
	}

	/**
	 * 获取指定工具名的工具定义列表（name + description + inputSchema，供上下文容器 ToolStore 持有）。
	 * <p>
	 * 返回完整工具定义（含 schema），供 ChatContext 上下文完整性展示与工具 token 预算估算。 白名单中不存在或未注册的
	 * 工具名会被静默跳过。默认实现仅返回「名 + 空描述 + 空 schema」，infrastructure 层应覆盖本方法直接从
	 * {@code ToolCallback.getToolDefinition()} 提取，避免双次遍历。
	 * </p>
	 * @param allowedNames 允许使用的工具名集合（非 null，可为空）
	 * @return 工具定义列表（不为 null；无匹配时为空列表）
	 */
	default List<ToolDefinition> listToolDefinitions(Set<String> allowedNames) {
		if (allowedNames == null || allowedNames.isEmpty()) {
			return List.of();
		}
		return allowedNames.stream()
			.sorted(String::compareToIgnoreCase)
			.map(name -> new ToolDefinition(name, "", ""))
			.toList();
	}

	/**
	 * 查询工具的危险类别，用于权限评估。
	 * <p>
	 * 未注册工具返回 {@link Optional#empty()}（按未识别处理，默认走 Ask）。
	 * </p>
	 * @param toolName 工具名
	 * @return 工具危险类别；工具未注册或非内置工具时返回 {@link Optional#empty()}
	 */
	Optional<ToolCategory> categoryOf(String toolName);

	/**
	 * 判断指定 MCP 工具是否声明了 {@code _meta.alwaysLoad=true}（永不隐藏）。
	 * <p>
	 * 仅对 MCP 工具有意义（内置工具的分类走 {@code ToolType.coreTool()}）。application 层在隐藏工具功能开启时， 用本方法判定
	 * MCP 工具是否固定注入 tools 数组。默认返回 false（按隐藏处理），infrastructure 层应覆盖本方法 委托 MCP provider 读取
	 * {@code _meta.alwaysLoad}。
	 * </p>
	 * @param toolName 带前缀的 MCP 工具名（如 {@code mcp__server__tool}）
	 * @return true 表示该 MCP 工具声明了 alwaysLoad=true，永不隐藏
	 */
	default boolean isAlwaysLoad(String toolName) {
		return false;
	}

}
