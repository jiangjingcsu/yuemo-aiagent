package com.yuemo.ai.chat.infrastructure.ai.tool;

import java.util.List;
import java.util.Set;

import org.springframework.ai.tool.ToolCallback;

/**
 * 工具回调提供者：按白名单返回 Spring AI {@link ToolCallback}。
 * <p>
 * infrastructure 层内部端口（非 domain 端口）。之所以独立于 domain 的
 * {@link com.yuemo.ai.chat.domain.port.registry.ToolRegistry}： {@code getTools} 的返回类型
 * {@link ToolCallback} 属于 Spring AI 框架类型， 若放进 domain 端口会令领域层反向依赖基础设施框架，违反 DDD 依赖方向。
 * 因此把「工具规格查询」（领域用，无框架类型）与「工具回调获取」（infra 用，含框架类型） 按接口隔离原则拆成两个端口。
 * </p>
 *
 * <p>
 * 典型消费方：infra 适配器（如 {@code ChatContextToolAdapter}）将 ChatContext 的工具策略 解析为
 * {@code ToolCallback[]} 时注入本接口，便于单测 mock 工具源。
 * </p>
 */
public interface ToolCallbackProvider {

	/**
	 * 按白名单获取已注册的 {@link ToolCallback} 列表。
	 * <p>
	 * 白名单中不存在或未注册的工具名会被静默跳过（由实现保证非 null 元素）。
	 * </p>
	 * @param allowedNames 允许使用的工具名集合（非 null，可为空）
	 * @return 工具回调列表（不为 null；无匹配时为空列表）
	 */
	List<ToolCallback> getTools(Set<String> allowedNames);

}
