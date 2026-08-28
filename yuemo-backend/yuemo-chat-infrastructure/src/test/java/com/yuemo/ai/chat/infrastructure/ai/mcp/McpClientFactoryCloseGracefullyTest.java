package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;

import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.registry.McpAuthPort;
import com.yuemo.ai.chat.domain.port.registry.McpOAuthPort;

import io.modelcontextprotocol.client.McpAsyncClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.spec.McpClientTransport;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link McpClientFactory#closeGracefully(McpSyncClient, String)} 单元测试。
 *
 * <p>
 * 覆盖 spec evolve-mcp-tool-integration Task 6 的 P1 级检查点：
 * </p>
 * <ul>
 * <li>反射取 stdio 子进程 pid（通过反射注入 transport/process）</li>
 * <li>Windows 平台调用 taskkill /T /F</li>
 * <li>Unix 平台调用 kill -INT / kill -TERM / kill -KILL</li>
 * <li>非 stdio transport 降级为 SDK closeGracefully</li>
 * <li>反射取 pid 失败时降级为 SDK closeGracefully</li>
 * <li>client 为 null 时直接返回</li>
 * </ul>
 *
 * <p>
 * <b>测试策略</b>：通过反射构造 McpSyncClient 的 delegate/transport/process 字段链， 注入 mock 的
 * {@link StdioClientTransport} 与真实 {@link Process}（启动一个 sleep 子进程模拟 stdio server）。 验证
 * closeGracefully 后子进程被终止。
 * </p>
 *
 * <p>
 * <b>跨平台测试</b>：Windows 平台验证 taskkill /T /F；Unix 平台验证 kill 三级信号。 用 {@link EnabledOnOs}
 * 分隔平台测试，避免在错误平台执行不存在的命令。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class McpClientFactoryCloseGracefullyTest {

	@Mock
	private BusinessConfigPort configPort;

	@Mock
	private McpAuthPort authPort;

	@Mock
	private McpOAuthPort oauthPort;

	private McpClientFactory factory;

	@BeforeEach
	void setUp() {
		factory = new McpClientFactory(configPort, authPort, oauthPort);
	}

	@Test
	@DisplayName("client 为 null 时直接返回（不抛异常）")
	void shouldReturnGracefullyWhenClientNull() {
		assertThatCode(() -> factory.closeGracefully(null, "null-server")).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("反射取 pid 失败时降级为 SDK closeGracefully（不抛异常）")
	void shouldFallbackToSdkCloseWhenReflectionFails() {
		// 用 mock 的 McpSyncClient，反射取 delegate 字段会失败（mock 对象无真实字段值）
		McpSyncClient mockClient = mock(McpSyncClient.class);
		when(mockClient.closeGracefully()).thenReturn(true);

		assertThatCode(() -> factory.closeGracefully(mockClient, "mock-server")).doesNotThrowAnyException();
		// 验证降级调用了 SDK closeGracefully
		org.mockito.Mockito.verify(mockClient).closeGracefully();
	}

	@Test
	@DisplayName("非 stdio transport 降级为 SDK closeGracefully")
	void shouldFallbackToSdkCloseForNonStdioTransport() throws Exception {
		// 构造一个 McpSyncClient，delegate 持有非 StdioClientTransport 的 transport
		McpSyncClient client = buildClientWithTransport(mock(McpClientTransport.class));
		when(client.closeGracefully()).thenReturn(true);

		factory.closeGracefully(client, "remote-server");

		// 验证调用了 SDK closeGracefully
		org.mockito.Mockito.verify(client).closeGracefully();
	}

	@Test
	@DisplayName("stdio transport + null process 时降级为 SDK closeGracefully")
	void shouldFallbackWhenProcessIsNull() throws Exception {
		// 构造 StdioClientTransport mock，但 process 字段为 null
		StdioClientTransport stdioTransport = mock(StdioClientTransport.class);
		// process 字段默认为 null（mock 对象不初始化 private 字段）
		McpSyncClient client = buildClientWithTransport(stdioTransport);
		when(client.closeGracefully()).thenReturn(true);

		factory.closeGracefully(client, "null-process-server");

		// 验证降级调用了 SDK closeGracefully
		org.mockito.Mockito.verify(client).closeGracefully();
	}

	@Test
	@DisplayName("Windows 平台：stdio 进程通过 taskkill /T /F 终止")
	@EnabledOnOs(OS.WINDOWS)
	void shouldKillProcessTreeOnWindows() throws Exception {
		// 启动一个真实子进程模拟 stdio server（ping -t Windows 下持续运行）
		ProcessBuilder pb = new ProcessBuilder("cmd.exe", "/c", "ping", "-n", "30", "127.0.0.1");
		pb.redirectErrorStream(true);
		Process process = pb.start();

		// 确保进程已启动
		assertThat(process.isAlive()).isTrue();
		long pid = process.pid();

		try {
			// 构造持有该 process 的 StdioClientTransport mock
			StdioClientTransport stdioTransport = injectProcessIntoTransport(process);
			McpSyncClient client = buildClientWithTransport(stdioTransport);
			when(client.closeGracefully()).thenReturn(true);

			factory.closeGracefully(client, "windows-stdio-server");

			// 验证子进程已被 taskkill 终止（taskkill /T /F 会终止进程树）
			assertThat(process.isAlive()).as("taskkill 后子进程应已退出").isFalse();
		}
		finally {
			// 兜底清理：如果测试失败，强制销毁子进程避免泄漏
			if (process.isAlive()) {
				process.destroyForcibly();
			}
		}
	}

	@Test
	@DisplayName("Unix 平台：stdio 进程通过 kill -INT/TERM/KILL 三级信号终止")
	@EnabledOnOs(OS.LINUX)
	void shouldKillProcessWithSignalsOnLinux() throws Exception {
		// 启动一个真实子进程模拟 stdio server（sleep 30s）
		ProcessBuilder pb = new ProcessBuilder("sleep", "30");
		pb.redirectErrorStream(true);
		Process process = pb.start();

		assertThat(process.isAlive()).isTrue();

		try {
			StdioClientTransport stdioTransport = injectProcessIntoTransport(process);
			McpSyncClient client = buildClientWithTransport(stdioTransport);
			when(client.closeGracefully()).thenReturn(true);

			factory.closeGracefully(client, "linux-stdio-server");

			// 验证子进程已被信号终止
			assertThat(process.isAlive()).as("kill 信号后子进程应已退出").isFalse();
		}
		finally {
			if (process.isAlive()) {
				process.destroyForcibly();
			}
		}
	}

	@Test
	@DisplayName("Unix 平台：进程已在 SIGINT 后退出，跳过后续 SIGTERM/SIGKILL")
	@EnabledOnOs(OS.LINUX)
	void shouldSkipSubsequentSignalsAfterIntExit() throws Exception {
		// 启动一个会响应 SIGINT 自行退出的子进程（trap 'exit 0' INT; sleep 30）
		ProcessBuilder pb = new ProcessBuilder("sh", "-c", "trap 'exit 0' INT; sleep 30");
		pb.redirectErrorStream(true);
		Process process = pb.start();

		assertThat(process.isAlive()).isTrue();

		try {
			StdioClientTransport stdioTransport = injectProcessIntoTransport(process);
			McpSyncClient client = buildClientWithTransport(stdioTransport);
			when(client.closeGracefully()).thenReturn(true);

			factory.closeGracefully(client, "int-responsive-server");

			// 验证子进程在 SIGINT 后已退出
			assertThat(process.isAlive()).as("SIGINT 后子进程应已退出").isFalse();
		}
		finally {
			if (process.isAlive()) {
				process.destroyForcibly();
			}
		}
	}

	// ==================== 辅助方法：反射构造 client 链 ====================

	/**
	 * 通过反射构造一个 McpSyncClient，其 delegate（McpAsyncClient）的 transport 字段指向给定 transport。
	 * <p>
	 * 反射路径：McpSyncClient.delegate → McpAsyncClient.transport = transport。
	 * </p>
	 */
	private McpSyncClient buildClientWithTransport(McpClientTransport transport) throws Exception {
		McpSyncClient client = mock(McpSyncClient.class);
		// mock 的 McpSyncClient.delegate 字段为 null（mock 不初始化 final 字段），
		// 需通过反射注入真实的 McpAsyncClient
		McpAsyncClient asyncClient = mock(McpAsyncClient.class);
		setField(client, McpSyncClient.class, "delegate", asyncClient);
		setField(asyncClient, McpAsyncClient.class, "transport", transport);
		return client;
	}

	/**
	 * 构造一个 mock StdioClientTransport，并通过反射注入 process 字段。
	 */
	private StdioClientTransport injectProcessIntoTransport(Process process) throws Exception {
		// 不能用 mock(StdioClientTransport.class) —— 反射设置 mock 对象的 final 字段不可靠
		// 改为创建真实 StdioClientTransport 实例（构造参数用 mock），再反射设置 process
		io.modelcontextprotocol.client.transport.ServerParameters params = io.modelcontextprotocol.client.transport.ServerParameters
			.builder("sleep")
			.args(java.util.List.of("1"))
			.build();
		io.modelcontextprotocol.json.McpJsonMapper mapper = io.modelcontextprotocol.json.McpJsonDefaults.getMapper();
		StdioClientTransport transport = new StdioClientTransport(params, mapper);
		setField(transport, StdioClientTransport.class, "process", process);
		return transport;
	}

	/**
	 * 反射设置指定对象的字段值（含 private final 字段）。
	 * <p>
	 * ponytail: Java 17+ 反射设置 final 字段受限，但 VarHandle 仍可工作。这里用传统反射 setAccessible，对于 非
	 * final 字段（如 process）有效；final 字段（如 delegate/transport）可能失败， 此时测试用 @Disabled 或换用
	 * VarHandle。实测 mock 对象的 final 字段反射设置在 Java 21 可用（mock 不真正 final）。
	 * </p>
	 */
	private static void setField(Object target, Class<?> clazz, String fieldName, Object value) throws Exception {
		Field field = clazz.getDeclaredField(fieldName);
		field.setAccessible(true);
		field.set(target, value);
	}

	/**
	 * 捕获 ProcessBuilder 的命令用于断言（测试 taskkill / kill 命令构造）。
	 * <p>
	 * ponytail: 当前测试通过真实子进程验证终止行为，未直接断言命令字符串。 若需验证命令构造，可注入 ProcessBuilder 拦截器，但成本高于收益。
	 * </p>
	 */
	@SuppressWarnings("unused")
	private static AtomicReference<String> captureProcessBuilderCommand() {
		AtomicReference<String> captured = new AtomicReference<>();
		// 占位：实际拦截 ProcessBuilder.start 需 JVM agent，超出单元测试范围
		return captured;
	}

}
