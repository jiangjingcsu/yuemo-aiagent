package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import com.yuemo.ai.chat.domain.model.chatcontext.RequestRuntime;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.registry.ModelRegistry;
import com.yuemo.ai.chat.infrastructure.ai.tool.ToolCallbackProvider;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

/**
 * 工具白名单与运行时的工具侧适配器。
 * <p>
 * 把工具策略与运行时元数据解析为 Spring AI 可消费的 {@link ToolCallback} 数组与
 * {@code ToolContext} Map，作为 {@code SessionEventGateway.chatStream} 与 Spring AI {@code ChatClient}
 * 之间的工具侧适配层。
 * </p>
 * <p>
 * 与 {@link ChatContextMessageConverter} 的职责分割：
 * </p>
 * <ul>
 * <li>{@link ChatContextMessageConverter}：消息侧适配（ChatContext -> Spring AI {@code List<Message>}，
 * 含 system 段拼接 + 消息历史转换）</li>
 * <li>本类：工具侧适配（ToolWhitelist/RequestRuntime -> Spring AI {@code ToolCallback[]} + {@code ToolContext}）</li>
 * </ul>
 *
 * <p>
 * 职责：
 * </p>
 * <ul>
 * <li>工具：将 application 编排层已过滤的工具名集合物化为 {@link ToolCallback[]}（过滤决策归
 * {@code OrchestratorStreamCallbacks.resolveLoadedToolNames}，本类只做物化，不再做白名单/Agent 禁用过滤）。</li>
 * <li>ToolContext：从 {@code runtime} 构建 Spring AI ToolContext Map（workspace、subagentDepth 等）。</li>
 * </ul>
 *
 * <p>
 * <b>模型解析不在本类</b>：Agent 模型解析是领域规则，由 {@link RequestRuntime#resolveModel(ModelRegistry)}
 * 承担，调用方（gateway）自行调用获取 {@code ModelSelector}。
 * </p>
 *
 * <p>
 * 转换流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     C["编排层 resolveLoadedToolNames（已加载：固定+SEARCH动态）"] --> E1["已过滤工具名 Set"]
 *     E1 --> G["toolCallbackProvider.getTools"]
 *     G --> R1["ToolCallback[]"]
 *     RT["RequestRuntime"] --> TC["runtime.workspace / subagentDepth"]
 *     TC --> TC1["构建 ToolContext Map"]
 *     TC1 --> R["Map<String, Object>"]
 * ```
 * @formatter:on
 */
@Component
public class ChatContextToolAdapter {

	private final ToolCallbackProvider toolCallbackProvider;

	public ChatContextToolAdapter(ToolCallbackProvider toolCallbackProvider) {
		this.toolCallbackProvider = toolCallbackProvider;
	}

	/**
	 * 将过滤后的工具名集合物化为 Spring AI {@link ToolCallback} 数组。
	 * <p>
	 * 仅做物化，不做过滤：过滤决策（白名单 ∩ 非 Agent 禁用，含内置工具与 MCP 工具）已上移到 application 编排层
	 * （{@code OrchestratorStreamCallbacks.resolveLoadedToolNames}），本方法只按已过滤的工具名从
	 * {@link ToolCallbackProvider} 取出对应回调。
	 * </p>
	 * @param allowedToolNames 已过滤的可用工具名集合（由编排层通过 callbacks 提供）
	 * @return 工具回调数组（可能为空数组）
	 */
	public ToolCallback[] toTools(Set<String> allowedToolNames) {
		return toolCallbackProvider.getTools(allowedToolNames).toArray(new ToolCallback[0]);
	}

	/**
	 * 从 {@link StreamCallbacks} 构建 Spring AI ToolContext Map。
	 * <p>
	 * 注入 per-request 状态：仅 {@link StreamCallbacks} 端口实例。workspace/subagentDepth 领域状态 不再塞入
	 * ToolContext Map -- 由工具执行侧经 {@code StreamCallbacks.currentWorkspace()}/
	 * {@code currentSubagentDepth()} 端口直接向编排层查询，对齐 "Spring AI 只管 LLM 产生数据 + 回调通知领域"
	 * 的隔离原则。
	 * </p>
	 * <p>
	 * <b>模型解析不在本类</b>：Agent 模型解析由 {@link RequestRuntime#resolveModel(ModelRegistry)} 承担。
	 * </p>
	 * @param callbacks 统一回调契约（step/tool 边界 + 流式增量 + 压缩触发 + 领域状态查询）
	 * @return Spring AI ToolContext Map
	 */
	public Map<String, Object> toToolContext(StreamCallbacks callbacks) {
		Map<String, Object> toolContext = new HashMap<>();
		toolContext.put(AdvisorConstants.CTX_STREAM_CALLBACKS, callbacks);
		return toolContext;
	}

}
