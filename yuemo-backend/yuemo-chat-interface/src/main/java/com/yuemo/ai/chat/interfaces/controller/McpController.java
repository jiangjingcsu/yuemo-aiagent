package com.yuemo.ai.chat.interfaces.controller;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.application.service.McpApplicationService;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerStatus;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolsChanged;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.interfaces.dto.McpResponses.AddServerRequest;
import com.yuemo.ai.chat.interfaces.dto.McpResponses.AuthUrlResponse;
import com.yuemo.ai.chat.interfaces.dto.McpResponses.ServerDetailResponse;
import com.yuemo.ai.chat.interfaces.dto.McpResponses.ServerStatusResponse;
import com.yuemo.ai.chat.interfaces.dto.McpResponses.ServerToolsResponse;
import com.yuemo.ai.chat.interfaces.dto.McpResponses.ToolsChangedEvent;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.codec.ServerSentEvent;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

/**
 * MCP 管理控制器。
 *
 * <p>
 * 提供 MCP server 的 CRUD + 连接管理 + 工具查询 + OAuth 授权 + SSE 事件推送 REST 接口。 对应方案文档第六章 API 设计。
 * </p>
 *
 * <p>
 * MCP 是全局配置（{@code ~/.yuemoagent/mcp.json}），无 workspace 维度，因此接口不接收 workspaceId 参数 （与
 * {@link ToolController} 一致，区别于 {@code SessionController}）。
 * </p>
 *
 * <p>
 * 错误处理：server 不存在抛 {@link BusinessException}（携带
 * {@link AppError#MCP_SERVER_NOT_FOUND}，由全局异常 处理器返 404）；其他参数错误抛
 * {@link IllegalArgumentException}（由全局异常处理器返 400）。
 * </p>
 *
 * <p>
 * SSE 事件流：{@code GET /api/mcp/event} 推送 {@link ToolsChangedEvent}，前端 {@code EventSource}
 * 订阅后 自动刷新 server 状态 + 工具列表。对齐 {@code EventController} 的 heartbeat + 初始 connected comment
 * + termination 信号桥 模式（避免 sink complete 时 heartbeat 永不终止导致 SSE 连接泄漏）。
 * </p>
 */
@Slf4j
@RestController
@RequestMapping("/api/mcp")
public class McpController {

	/** SSE 事件类型 */
	private static final String SSE_EVENT_TOOLS_CHANGED = "mcp.tools.changed";

	private final McpApplicationService mcpApplicationService;

	private final BusinessConfigPort configPort;

	public McpController(McpApplicationService mcpApplicationService, BusinessConfigPort configPort) {
		this.mcpApplicationService = mcpApplicationService;
		this.configPort = configPort;
	}

	/**
	 * 列出所有 MCP server 的状态。
	 * <p>
	 * 一次性获取全部 status 与全部 config，在内存中按 name join，避免对每个 status 单独查 config 的 N 次调用。
	 * </p>
	 * @return server 状态列表（含配置摘要）
	 */
	@GetMapping("/servers")
	public List<ServerStatusResponse> listServers() {
		Map<String, McpServerConfig> configMap = mcpApplicationService.listServers()
			.stream()
			.collect(Collectors.toMap(McpServerConfig::name, Function.identity()));
		return mcpApplicationService.listStatus()
			.stream()
			.map(status -> Optional.ofNullable(configMap.get(status.name()))
				.map(config -> ServerStatusResponse.from(status, config))
				.orElseGet(() -> new ServerStatusResponse(status.name(), status.status().code(), status.error(),
						status.toolCount(), false, "unknown")))
			.toList();
	}

	/**
	 * 查询单个 server 详情（状态 + 配置）。
	 * @param name server 名称
	 * @return server 详情
	 */
	@GetMapping("/servers/{name}")
	public ResponseEntity<ServerDetailResponse> getServer(@PathVariable String name) {
		McpServerStatus status = mcpApplicationService.getStatus(name).orElseThrow(() -> serverNotFound(name));
		McpServerConfig config = mcpApplicationService.getServer(name).orElseThrow(() -> serverNotFound(name));
		return ResponseEntity.ok(ServerDetailResponse.from(status, config));
	}

	/**
	 * 新增 MCP server。
	 * @param request 请求体（含 server 配置）
	 * @return 连接后的状态
	 */
	@PostMapping("/servers")
	public ResponseEntity<ServerStatusResponse> addServer(@RequestBody AddServerRequest request) {
		McpServerStatus status = mcpApplicationService.addServer(request.server());
		McpServerConfig config = request.server();
		return ResponseEntity.status(HttpStatus.CREATED).body(ServerStatusResponse.from(status, config));
	}

	/**
	 * 删除 server（断开 + 移除配置 + 清理 OAuth token）。
	 * @param name server 名称
	 */
	@DeleteMapping("/servers/{name}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deleteServer(@PathVariable String name) {
		mcpApplicationService.removeServer(name);
	}

	/**
	 * 连接 server。
	 * @param name server 名称
	 * @return 连接后的状态
	 */
	@PostMapping("/servers/{name}/connect")
	public ServerStatusResponse connect(@PathVariable String name) {
		McpServerStatus status = mcpApplicationService.connectServer(name);
		McpServerConfig config = mcpApplicationService.getServer(name).orElseThrow(() -> serverNotFound(name));
		return ServerStatusResponse.from(status, config);
	}

	/**
	 * 断开 server。
	 * @param name server 名称
	 * @return 断开后的状态
	 */
	@PostMapping("/servers/{name}/disconnect")
	public ServerStatusResponse disconnect(@PathVariable String name) {
		McpServerStatus status = mcpApplicationService.disconnectServer(name);
		McpServerConfig config = mcpApplicationService.getServer(name).orElseThrow(() -> serverNotFound(name));
		return ServerStatusResponse.from(status, config);
	}

	/**
	 * 列出所有已连接 server 的工具（按 server 分组）。
	 * @return 工具列表（按 server 分组）
	 */
	@GetMapping("/tools")
	public List<ServerToolsResponse> listTools() {
		return ServerToolsResponse.groupByServer(mcpApplicationService.listTools());
	}

	/**
	 * 重新加载 mcp.json 配置。
	 */
	@PostMapping("/reload")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void reload() {
		mcpApplicationService.reload();
	}

	// ==================== OAuth 授权（阶段 5） ====================

	/**
	 * 获取 OAuth 授权 URL。
	 * <p>
	 * 前端调用此接口拿到授权 URL，用 {@code shell.openExternal} 打开浏览器跳转到 OAuth server 授权页。 用户授权后 OAuth
	 * server 回调 {@code GET /api/mcp/oauth/callback?code=xxx&state=xxx}。
	 * </p>
	 * @param name server 名称（需为 remote + oauth 配置完整）
	 * @return 授权 URL 响应
	 */
	@PostMapping("/servers/{name}/auth")
	public AuthUrlResponse getAuthorizationUrl(@PathVariable String name) {
		String url = mcpApplicationService.getAuthorizationUrl(name);
		return new AuthUrlResponse(url);
	}

	/**
	 * OAuth 授权回调端点。
	 * <p>
	 * OAuth server 在用户授权后重定向到此端点，携带 {@code code} 和 {@code state} 参数。 后端用 state 反查
	 * serverName，用 code 换 token 并持久化，然后重定向到前端 MCP 管理页（避免留下浏览器停留在回调 URL）。
	 * </p>
	 * @param code OAuth server 返回的授权码
	 * @param state CSRF 防护 state（由后端在 buildAuthorizationUrl 时生成，用于反查 serverName）
	 * @return 重定向到前端 MCP 管理页
	 */
	@GetMapping("/oauth/callback")
	public ResponseEntity<Void> oauthCallback(@RequestParam String code, @RequestParam String state) {
		try {
			String serverName = mcpApplicationService.handleOAuthCallback(code, state);
			// 授权成功后重定向到前端 MCP 管理页（前端路由需对应）
			return ResponseEntity.status(HttpStatus.FOUND)
				.header("Location", "/settings/mcp?auth=success&server=" + serverName)
				.build();
		}
		catch (Exception e) {
			// 授权失败（state 不匹配 / code 换 token 失败等）：重定向回前端并携带错误标记，避免浏览器停留在原始错误页
			log.warn("[MCP-OAuth] 回调处理失败: state={}, err={}", state, e.getMessage());
			return ResponseEntity.status(HttpStatus.FOUND).header("Location", "/settings/mcp?auth=failed").build();
		}
	}

	// ==================== SSE 事件推送（阶段 6） ====================

	/**
	 * MCP 全局事件流（SSE）。
	 * <p>
	 * 推送 {@link ToolsChangedEvent} 给前端，前端收到后刷新 server 状态 + 工具列表。 使用
	 * {@link SseHeartbeat#withHeartbeat} 共享标准装配，与 {@link EventController} 对齐，消除重复逻辑。
	 * </p>
	 * @return SSE 事件流
	 */
	@GetMapping(value = "/event", produces = "text/event-stream")
	public Flux<ServerSentEvent<ToolsChangedEvent>> mcpEvents() {
		log.info("[MCP-SSE] 客户端订阅 MCP 事件流");
		Flux<ServerSentEvent<ToolsChangedEvent>> dataStream = mcpApplicationService.subscribeToolsChanged()
			.map(this::toSse);
		return SseHeartbeat.withHeartbeat(dataStream, configPort, "[MCP-SSE]");
	}

	/** 将 McpToolsChanged 转为 SSE 推送载荷 */
	private ServerSentEvent<ToolsChangedEvent> toSse(McpToolsChanged event) {
		ToolsChangedEvent payload = new ToolsChangedEvent(SSE_EVENT_TOOLS_CHANGED, event.serverName(),
				event.timestamp().toString());
		return ServerSentEvent.<ToolsChangedEvent>builder().event(SSE_EVENT_TOOLS_CHANGED).data(payload).build();
	}

	/**
	 * 构造 MCP server 不存在异常（HTTP 404）。
	 * @param name server 名称
	 * @return 携带 {@link AppError#MCP_SERVER_NOT_FOUND} 的业务异常
	 */
	private BusinessException serverNotFound(String name) {
		return new BusinessException(AppError.MCP_SERVER_NOT_FOUND, name);
	}

}
