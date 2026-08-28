package com.yuemo.ai.chat.application.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerStatus;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolInfo;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolsChanged;
import com.yuemo.ai.chat.domain.port.registry.McpClientManager;
import com.yuemo.ai.chat.domain.port.registry.McpOAuthPort;
import com.yuemo.ai.chat.domain.port.registry.McpRegistry;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/**
 * MCP 应用服务（薄委派 + SSE 事件总线）。
 *
 * <p>
 * 接口层 {@code McpController} 通过本服务调用 domain 端口（{@link McpClientManager} 写操作 +
 * {@link McpRegistry} 读操作），避免接口层直接依赖 domain 端口，符合 DDD 严格分层（interface → application
 * → domain）。
 * </p>
 *
 * <p>
 * MCP 是全局配置（{@code ~/.yuemoagent/mcp.json}），无 workspace 维度，因此本服务不处理 workspaceId 转换
 * （与 {@link AdminApplicationService} 不同）。
 * </p>
 *
 * <p>
 * 业务规则集中在 {@code YuemoMcpClientManager} 内（连接生命周期 + 状态机 + 工具拉取），本服务仅做委派。
 * </p>
 *
 * <p>
 * SSE 事件总线：维护全局 {@link Sinks.Many}<{@link McpToolsChanged}>， 通过 {@link EventListener} 监听
 * {@code YuemoMcpClientManager} 发布的 Spring 事件并转发到 sink， {@code McpController} 通过
 * {@link #subscribeToolsChanged} 订阅推送给前端。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["YuemoMcpClientManager"] -->|"ApplicationEventPublisher"| B["Spring 事件 McpToolsChanged"]
 *     B -->|"@EventListener"| C["McpApplicationService → Sinks.Many"]
 *     C -->|"subscribeToolsChanged"| D["McpController GET /api/mcp/event"]
 *     D --> E["前端 EventSource"]
 * ```
 * @formatter:on
 */
@Component
public final class McpApplicationService {

	/**
	 * SSE 事件总线（多播，服务端推送）。
	 * <p>
	 * autoCancel=false：MCP 面板关闭/重开时前端会断开再重连 SSE，sink 必须在最后一个订阅者取消后 保持开放，否则重连后 asFlux() 立即
	 * complete，永远收不到事件。
	 * </p>
	 */
	private final Sinks.Many<McpToolsChanged> toolsChangedSink = Sinks.many()
		.multicast()
		.onBackpressureBuffer(256, false);

	private final McpClientManager clientManager;

	private final McpRegistry registry;

	/** OAuth 委派端口（infrastructure 层 YuemoMcpOAuthProvider 实现，按端口注入避免循环依赖） */
	private final McpOAuthPort oauthPort;

	public McpApplicationService(McpClientManager clientManager, McpRegistry registry, McpOAuthPort oauthPort) {
		this.clientManager = clientManager;
		this.registry = registry;
		this.oauthPort = oauthPort;
	}

	/** 列出所有 server 的状态（按 name 排序） */
	public List<McpServerStatus> listStatus() {
		List<McpServerStatus> result = new ArrayList<>(clientManager.status().values());
		result.sort(Comparator.comparing(McpServerStatus::name, String.CASE_INSENSITIVE_ORDER));
		return result;
	}

	/** 查询单个 server 的配置 */
	public Optional<McpServerConfig> getServer(String name) {
		return registry.getServer(name);
	}

	/** 查询单个 server 的运行时状态（O(1) 直接 entries.get） */
	public Optional<McpServerStatus> getStatus(String name) {
		return clientManager.getStatus(name);
	}

	/** 列出所有已连接 server 的工具 */
	public List<McpToolInfo> listTools() {
		return clientManager.tools();
	}

	/** 列出所有 server 配置（按 name 排序） */
	public List<McpServerConfig> listServers() {
		return registry.listServers();
	}

	/** 新增 server 并按配置决定是否立即连接 */
	public McpServerStatus addServer(McpServerConfig config) {
		return clientManager.add(config);
	}

	/** 连接已存在的 server */
	public McpServerStatus connectServer(String name) {
		return clientManager.connect(name);
	}

	/** 断开 server */
	public McpServerStatus disconnectServer(String name) {
		return clientManager.disconnect(name);
	}

	/** 删除 server（断开 + 移除配置） */
	public void removeServer(String name) {
		clientManager.remove(name);
	}

	/** 重新加载 mcp.json 并重连所有 enabled server */
	public void reload() {
		registry.reload();
	}

	// ==================== OAuth 委派 ====================

	/**
	 * 获取 OAuth 授权 URL（前端打开浏览器跳转授权页）。
	 * @param serverName server 名称（需为 remote + oauth 配置完整）
	 * @return 完整授权 URL
	 */
	public String getAuthorizationUrl(String serverName) {
		return oauthPort.buildAuthorizationUrl(serverName);
	}

	/**
	 * 处理 OAuth 回调：用 code 换 token 并持久化，清 needs-auth 缓存后触发重连。
	 * <p>
	 * token 持久化成功后调 {@link McpClientManager#clearNeedsAuthCache(String)} 清除 needs-auth
	 * 缓存（解除 15 分钟内不再重试的限制）， 再调 {@link McpClientManager#connect(String)} 重新发起连接。 连接结果（成功
	 * /失败/仍需授权）反映在 server 状态中，前端通过后续 GET /servers 或 SSE 事件感知。
	 * </p>
	 * @param code OAuth server 回调返回的授权码
	 * @param state CSRF 防护 state（内部反查关联的 serverName）
	 * @return 关联的 server 名称（供 controller 重定向到正确页面）
	 */
	public String handleOAuthCallback(String code, String state) {
		String serverName = oauthPort.exchangeCodeForToken(code, state);
		// 清 needs-auth 缓存（解除 15 分钟内不再重试的限制），再触发重连
		clientManager.clearNeedsAuthCache(serverName);
		clientManager.connect(serverName);
		return serverName;
	}

	// ==================== SSE 事件总线 ====================

	/**
	 * 监听 {@code YuemoMcpClientManager} 发布的 {@link McpToolsChanged} Spring 事件， 转发到 SSE
	 * sink 供前端订阅。
	 * <p>
	 * ponytail: 用 {@link EventListener} 而非直接注入 {@code YuemoMcpClientManager}， 避免
	 * application → infrastructure 反向依赖与循环依赖。
	 * </p>
	 * @param event 工具变更事件
	 */
	@EventListener
	public void onToolsChanged(McpToolsChanged event) {
		toolsChangedSink.tryEmitNext(event);
	}

	/**
	 * 订阅工具列表变更事件流（{@code McpController} 调用，转为 SSE 推送给前端）。
	 * @return 事件流
	 */
	public Flux<McpToolsChanged> subscribeToolsChanged() {
		return toolsChangedSink.asFlux();
	}

}
