package com.yuemo.ai.chat.domain.port.registry;

import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolSpec;

/**
 * 工具仓储端口：获取已构建的工具聚合根实例。
 * <p>
 * 由 infrastructure 层实现（如 {@code FileBasedToolRepository}），负责从外部数据源（classpath 文件、数据库等）加载
 * 工具定义数据， 经防腐层翻译为 {@link ToolSpec}， 调用领域工厂方法 {@code Tool.create()} 构建合法的聚合根实例并缓存。
 * </p>
 *
 * <p>
 * <b>依赖倒置</b>：领域层通过本接口获取工具实例，完全不知道数据来自文件还是数据库。 明天改成从数据库读，换仓储实现即可， 领域一行不动。
 * </p>
 *
 * <p>
 * <b>与 {@link ToolRegistry} 的区别</b>：
 * </p>
 * <ul>
 * <li>{@code ToolRegistry}：查询工具<b>规格</b>（名称、类别），不含聚合根实例，供 domain/application 层权限评估使用</li>
 * <li>{@code ToolRepository}：获取工具<b>聚合根实例</b>（含 definition 状态），供 infrastructure 适配器构建
 * {@code ToolCallback}</li>
 * </ul>
 */
public interface ToolRepository {

	/**
	 * 按工具名获取聚合根实例。
	 * @param toolName 工具名
	 * @return 工具聚合根；未注册时返回 {@link Optional#empty()}
	 */
	Optional<Tool> findById(String toolName);

	/**
	 * 获取所有已注册的工具聚合根实例。
	 * @return 工具聚合根列表
	 */
	List<Tool> findAll();

	/**
	 * 重新加载指定工具的定义（刷新缓存）。
	 * <p>
	 * 供 {@code reload} 流程调用，重新读文件 + 翻译 + 构建聚合根，替换缓存中的旧实例。
	 * </p>
	 * @param toolName 工具名
	 */
	void reload(String toolName);

}
