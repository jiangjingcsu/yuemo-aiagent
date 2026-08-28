package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com.yuemo.ai.chat.domain.enums.McpConnectionStatus;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerStatus;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.registry.McpAuthPort;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.ListToolsResult;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link YuemoMcpClientManager} 的 needs-auth 缓存与自动重连单元测试。
 *
 * <p>
 * 覆盖 spec evolve-mcp-tool-integration Task 5/7 的 P1 级检查点：
 * </p>
 * <ul>
 * <li>401 异常触发 NEEDS_AUTH 状态 + 缓存写入</li>
 * <li>缓存未过期再次 connect 直接返回 NEEDS_AUTH（不发连接）</li>
 * <li>OAuth 成功后清缓存（{@link YuemoMcpClientManager#clearNeedsAuthCache})</li>
 * <li>manualDisconnect=true 时 triggerReconnect 不触发重连</li>
 * <li>manualDisconnect=false 时 triggerReconnect 触发 ReconnectTask 重连成功</li>
 * <li>5 次重连失败后置 FAILED 状态</li>
 * </ul>
 *
 * <p>
 * <b>测试退避注入策略</b>：通过包级别访问修改 {@link YuemoMcpClientManager#reconnectInitialBackoffMs} 为
 * 10ms，加速重连循环（spec 建议的"反射/包级别访问注入测试退避"）。
 * </p>
 *
 * <p>
 * <b>测试上下文策略</b>：不启动 Spring，直接 new YuemoMcpClientManager + mock 依赖。{@code init()} 不触发 （无
 * mcp.json），通过 {@link #addServer(McpServerConfig, RuntimeException)} 直接调 add 注入失败场景。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class YuemoMcpClientManagerReconnectTest {

	@Mock
	private McpConfigLoader configLoader;

	@Mock
	private McpClientFactory clientFactory;

	@Mock
	private ApplicationEventPublisher eventPublisher;

	@Mock
	private BusinessConfigPort configPort;

	@Mock
	private McpAuthPort authPort;

	private YuemoMcpClientManager manager;

	@BeforeEach
	void setUp() {
		manager = new YuemoMcpClientManager(configLoader, clientFactory, eventPublisher, configPort, authPort);
		// 注入小退避时间（10ms）加速重连循环测试
		manager.reconnectInitialBackoffMs = 10L;
		// configLoader.saveServer 为 void 方法，mock 为 noop
		doNothing().when(configLoader).saveServer(any());
	}

	/**
	 * 构造一个 remote server 配置（用于 add 注入到 entries）。
	 */
	private McpServerConfig.Remote remoteConfig(String name) {
		return new McpServerConfig.Remote(name, "https://mcp.example.com/mcp", Map.of(), null, true, null);
	}

	/**
	 * 构造一个空的 ListToolsResult（无工具）。
	 */
	private ListToolsResult emptyToolsResult() {
		return new ListToolsResult(List.of(), null);
	}

	/**
	 * 调用 add 注入 server 配置，并 mock clientFactory.create 的行为。
	 * @param config server 配置
	 * @param createError clientFactory.create 抛出的异常（null 表示成功，返回 mock client）
	 */
	private void addServer(McpServerConfig config, RuntimeException createError) {
		if (createError != null) {
			when(clientFactory.create(any())).thenThrow(createError);
		}
		else {
			McpSyncClient mockClient = mock(McpSyncClient.class);
			when(mockClient.listTools()).thenReturn(emptyToolsResult());
			when(clientFactory.create(any())).thenReturn(mockClient);
		}
		manager.add(config);
	}

	@Test
	@DisplayName("401 异常触发 NEEDS_AUTH 状态 + 写入 needsAuthCache")
	void shouldSetNeedsAuthAndCacheOn401() throws Exception {
		McpServerConfig.Remote config = remoteConfig("oauth-server");
		// 模拟 401 Unauthorized 异常
		addServer(config, new RuntimeException("HTTP 401 Unauthorized"));

		McpServerStatus status = manager.getStatus("oauth-server").orElseThrow();
		assertThat(status.status()).isEqualTo(McpConnectionStatus.NEEDS_AUTH);
		assertThat(status.error()).contains("401");

		// 验证 needsAuthCache 已写入，过期时间为 15 分钟后
		Map<String, Instant> needsAuthCache = readField(manager, "needsAuthCache");
		Instant expiry = needsAuthCache.get("oauth-server");
		assertThat(expiry).isNotNull();
		assertThat(expiry).isAfter(Instant.now().plusSeconds(14 * 60));
		assertThat(expiry).isBefore(Instant.now().plusSeconds(16 * 60));
	}

	@Test
	@DisplayName("needsAuthCache 未过期时再次 connect 直接返回 NEEDS_AUTH 不发连接")
	void shouldReturnNeedsAuthWhenCacheHit() {
		McpServerConfig.Remote config = remoteConfig("cached-server");
		// 第一次连接触发 401，写入缓存
		addServer(config, new RuntimeException("HTTP 401 Unauthorized"));
		assertThat(manager.getStatus("cached-server").orElseThrow().status()).isEqualTo(McpConnectionStatus.NEEDS_AUTH);

		// 重置 mock，验证第二次 connect 不调 clientFactory.create
		org.mockito.Mockito.clearInvocations(clientFactory);

		// 第二次 connect（缓存未过期）
		manager.connect("cached-server");

		// 验证 clientFactory.create 未被调用（缓存命中跳过连接）
		verify(clientFactory, never()).create(any());
		assertThat(manager.getStatus("cached-server").orElseThrow().status()).isEqualTo(McpConnectionStatus.NEEDS_AUTH);
	}

	@Test
	@DisplayName("clearNeedsAuthCache 清除缓存后允许重新连接")
	void shouldClearCacheAndAllowReconnect() {
		McpServerConfig.Remote config = remoteConfig("clear-server");
		// 第一次连接触发 401，写入缓存
		addServer(config, new RuntimeException("HTTP 401 Unauthorized"));
		assertThat(manager.getStatus("clear-server").orElseThrow().status()).isEqualTo(McpConnectionStatus.NEEDS_AUTH);

		// 清除缓存
		manager.clearNeedsAuthCache("clear-server");

		// 重置 mock，第二次连接应发起（仍 401）
		org.mockito.Mockito.clearInvocations(clientFactory);
		// 用 doThrow().when() 语法避免 when() 触发之前的 stub 抛出异常
		doThrow(new RuntimeException("HTTP 401 Unauthorized")).when(clientFactory).create(any());

		manager.connect("clear-server");

		// 验证 clientFactory.create 被调用（缓存已清，发起新连接）
		verify(clientFactory, times(1)).create(any());
		assertThat(manager.getStatus("clear-server").orElseThrow().status()).isEqualTo(McpConnectionStatus.NEEDS_AUTH);
	}

	@Test
	@DisplayName("clearNeedsAuthCache 未命中缓存时为 noop（不抛异常）")
	void clearNeedsAuthCacheNoopWhenMissing() {
		// 未发生 401 的 server，clear 应为 noop
		manager.clearNeedsAuthCache("nonexistent-server");
		// 无异常即通过
	}

	@Test
	@DisplayName("manualDisconnect=true 时 triggerReconnect 不触发重连")
	void shouldNotReconnectWhenManualDisconnect() throws Exception {
		McpServerConfig.Remote config = remoteConfig("manual-server");
		addServer(config, null); // 成功连接
		assertThat(manager.getStatus("manual-server").orElseThrow().status()).isEqualTo(McpConnectionStatus.CONNECTED);

		// 用户主动 disconnect
		manager.disconnect("manual-server");
		assertThat(manager.getStatus("manual-server").orElseThrow().status()).isEqualTo(McpConnectionStatus.DISABLED);

		// 重置 mock，验证 triggerReconnect 不调 clientFactory.create
		org.mockito.Mockito.clearInvocations(clientFactory);

		// 触发重连（应被 manualDisconnect 标志拦截）
		manager.triggerReconnect("manual-server");

		// 等待短暂时间确保无异步任务执行
		sleepQuietly(100);

		verify(clientFactory, never()).create(any());
		assertThat(manager.getStatus("manual-server").orElseThrow().status()).isEqualTo(McpConnectionStatus.DISABLED);
	}

	@Test
	@DisplayName("manualDisconnect=false 时 triggerReconnect 触发重连成功")
	void shouldReconnectSuccessfullyWhenNotManualDisconnect() throws Exception {
		McpServerConfig.Remote config = remoteConfig("reconnect-server");
		// 第一次成功连接
		addServer(config, null);
		assertThat(manager.getStatus("reconnect-server").orElseThrow().status())
			.isEqualTo(McpConnectionStatus.CONNECTED);

		// 模拟连接断开（不通过 disconnect，直接置 FAILED 状态模拟 onclose）
		setFailedStatus("reconnect-server", "connection reset");

		// 重置 mock，让重连成功
		org.mockito.Mockito.clearInvocations(clientFactory);
		McpSyncClient newClient = mock(McpSyncClient.class);
		when(newClient.listTools()).thenReturn(emptyToolsResult());
		when(clientFactory.create(any())).thenReturn(newClient);

		// 触发重连
		manager.triggerReconnect("reconnect-server");

		// 等待重连完成（退避 10ms + 余量）
		sleepQuietly(200);

		// 验证 clientFactory.create 被调用（重连发起）
		verify(clientFactory, atLeastOnce()).create(any());
		// 验证状态恢复为 CONNECTED
		assertThat(manager.getStatus("reconnect-server").orElseThrow().status())
			.isEqualTo(McpConnectionStatus.CONNECTED);
	}

	@Test
	@DisplayName("5 次重连失败后置 FAILED 状态")
	void shouldSetFailedAfter5FailedAttempts() throws Exception {
		McpServerConfig.Remote config = remoteConfig("fail-server");
		// 先成功连接
		addServer(config, null);

		// 模拟断线
		setFailedStatus("fail-server", "connection lost");

		// 重置 mock，让重连始终失败（非 401 异常，避免触发 NEEDS_AUTH 提前终止）
		org.mockito.Mockito.clearInvocations(clientFactory);
		AtomicInteger createCallCount = new AtomicInteger(0);
		when(clientFactory.create(any())).thenAnswer(invocation -> {
			createCallCount.incrementAndGet();
			throw new RuntimeException("connection refused");
		});

		// 触发重连
		manager.triggerReconnect("fail-server");

		// 等待 5 次重连完成（退避 10+20+40+80+160=310ms + 余量）
		sleepQuietly(1000);

		// 验证 clientFactory.create 被调用 5 次
		assertThat(createCallCount.get()).isEqualTo(5);
		// 验证状态最终为 FAILED
		McpServerStatus status = manager.getStatus("fail-server").orElseThrow();
		assertThat(status.status()).isEqualTo(McpConnectionStatus.FAILED);
		assertThat(status.error()).contains("自动重连");
	}

	@Test
	@DisplayName("triggerReconnect 对不存在的 server 为 noop")
	void triggerReconnectNoopForNonexistentServer() {
		// 不存在的 server，不应抛异常
		manager.triggerReconnect("nonexistent");
		// 无异常即通过
	}

	@Test
	@DisplayName("非 401 异常触发 FAILED 状态（不写 needsAuthCache）")
	void shouldSetFailedForNon401Exception() throws Exception {
		McpServerConfig.Remote config = remoteConfig("error-server");
		addServer(config, new RuntimeException("connection timeout"));

		McpServerStatus status = manager.getStatus("error-server").orElseThrow();
		assertThat(status.status()).isEqualTo(McpConnectionStatus.FAILED);
		assertThat(status.error()).contains("connection timeout");

		// 验证 needsAuthCache 未写入
		Map<String, Instant> needsAuthCache = readField(manager, "needsAuthCache");
		assertThat(needsAuthCache.get("error-server")).isNull();
	}

	@Test
	@DisplayName("401 异常的 message 含 Unauthorized 关键字也触发 NEEDS_AUTH")
	void shouldDetectUnauthorizedByMessageOnly() {
		McpServerConfig.Remote config = remoteConfig("unauth-server");
		addServer(config, new RuntimeException("Unauthorized access"));

		McpServerStatus status = manager.getStatus("unauth-server").orElseThrow();
		assertThat(status.status()).isEqualTo(McpConnectionStatus.NEEDS_AUTH);
	}

	// ==================== 辅助方法 ====================

	/**
	 * 通过反射读取 YuemoMcpClientManager 的 private 字段。
	 */
	@SuppressWarnings("unchecked")
	private static <T> T readField(YuemoMcpClientManager manager, String fieldName) throws Exception {
		Field field = YuemoMcpClientManager.class.getDeclaredField(fieldName);
		field.setAccessible(true);
		return (T) field.get(manager);
	}

	/**
	 * 手动将指定 server 状态置为 FAILED（模拟 SDK onclose 触发的断线）。
	 * <p>
	 * 通过反射构造一个 FAILED 状态的 McpClientEntry 替换 entries 中的条目，保留原 config。
	 * </p>
	 */
	private void setFailedStatus(String serverName, String error) throws Exception {
		Field entriesField = YuemoMcpClientManager.class.getDeclaredField("entries");
		entriesField.setAccessible(true);
		Map<String, Object> entries = (Map<String, Object>) entriesField.get(manager);

		Method lockFor = YuemoMcpClientManager.class.getDeclaredMethod("lockFor", String.class);
		lockFor.setAccessible(true);
		Object lock = lockFor.invoke(manager, serverName);

		synchronized (lock) {
			Object oldEntry = entries.get(serverName);
			if (oldEntry == null) {
				return;
			}
			// 读取旧 entry 的 config
			Field configField = oldEntry.getClass().getDeclaredField("config");
			configField.setAccessible(true);
			McpServerConfig config = (McpServerConfig) configField.get(oldEntry);

			// 构造新的 FAILED entry（McpClientEntry 是 package-private static nested class）
			Class<?> entryClass = Class
				.forName("com.yuemo.ai.chat.infrastructure.ai.mcp.YuemoMcpClientManager$McpClientEntry");
			Constructor<?> ctor = entryClass.getDeclaredConstructor(McpServerConfig.class, McpSyncClient.class,
					McpServerStatus.class, List.class);
			ctor.setAccessible(true);
			McpServerStatus failedStatus = new McpServerStatus(serverName, McpConnectionStatus.FAILED, error, 0);
			Object newEntry = ctor.newInstance(config, null, failedStatus, List.of());
			entries.put(serverName, newEntry);
		}
	}

	private static void sleepQuietly(long ms) {
		try {
			Thread.sleep(ms);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

}
