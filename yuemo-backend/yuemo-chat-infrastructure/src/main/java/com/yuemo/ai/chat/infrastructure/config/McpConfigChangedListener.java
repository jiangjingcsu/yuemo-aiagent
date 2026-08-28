package com.yuemo.ai.chat.infrastructure.config;

import com.yuemo.ai.chat.domain.model.configuration.McpConfigChangedEvent;
import com.yuemo.ai.chat.infrastructure.ai.mcp.YuemoMcpClientManager;

import lombok.extern.slf4j.Slf4j;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * mcp 段配置变更副作用消费者（监听 {@link McpConfigChangedEvent}）。
 *
 * <p>
 * 当 mcp 段通过 PATCH 修改后，{@code BusinessConfigHolder.patchSegment(MCP, ...)} 发布
 * {@link McpConfigChangedEvent}（携带 previous/current 的 McpSection）。本监听器对 enabled 做 diff：
 * true→false 或 false→true 时调 {@link YuemoMcpClientManager#reload()} 重连/断开所有 MCP server。
 * </p>
 *
 * <p>
 * <b>幂等性</b>：仅 enabled 真正变化时才触发 reload（MCP client 重建是重型副作用：断开所有子进程/远程连接再重连）。 其他 mcp
 * 字段变化（如 defaultTimeoutMs）不影响已建立连接，无需 reload。
 * </p>
 */
@Component
@Slf4j
public class McpConfigChangedListener {

	private final YuemoMcpClientManager mcpClientManager;

	public McpConfigChangedListener(YuemoMcpClientManager mcpClientManager) {
		this.mcpClientManager = mcpClientManager;
	}

	/**
	 * 处理 mcp 段配置变更事件：对 enabled 做 diff 触发 MCP reload。
	 * <p>
	 * 同步执行（与 {@code BusinessConfigHolder.patchSegment} 同线程），保证副作用在 PATCH 返回前完成。 副作用失败不影响
	 * PATCH 写盘结果，异常被捕获记录 WARN 日志后吞掉。
	 * </p>
	 * @param event mcp 段变更事件（previous + current 的 McpSection）
	 */
	@EventListener
	public void onMcpConfigChanged(McpConfigChangedEvent event) {
		boolean prevEnabled = event.previous() != null && event.previous().enabled();
		boolean currEnabled = event.current() != null && event.current().enabled();
		if (prevEnabled != currEnabled) {
			try {
				mcpClientManager.reload();
				log.info("[CONFIG-CHANGE] mcp.enabled 变化，已 reload MCP 客户端: {} -> {}", prevEnabled, currEnabled);
			}
			catch (Exception e) {
				log.warn("[CONFIG-CHANGE] MCP reload 失败（不影响配置生效）: {}", e.getMessage(), e);
			}
		}
	}

}
