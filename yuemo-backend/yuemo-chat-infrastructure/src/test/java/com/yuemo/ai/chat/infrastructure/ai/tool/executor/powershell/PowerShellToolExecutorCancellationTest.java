package com.yuemo.ai.chat.infrastructure.ai.tool.executor.powershell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.powershell.PowerShellDecision;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.shell.AbstractShellExecutor;
import com.yuemo.ai.chat.infrastructure.sandbox.SandboxContainerManager;

/**
 * PowerShell 工具取消响应等价测试（缺口 G2）。
 * <p>
 * 与 BashToolExecutorCancellationTest 验证同一 {@link AbstractShellExecutor} 实现路径 （runNative +
 * onCancel 注册表），但使用本机必然可用的 {@code powershell.exe}（Windows 5.1）： bash 工具在 Windows App
 * Execution Alias stub 环境下不可用（测试会跳过），此处提供本机可跑的取消验证， 断言取消令牌点亮时杀子进程快速返回取消文案，不等自身超时。
 * </p>
 */
class PowerShellToolExecutorCancellationTest {

	@TempDir
	Path tempDir;

	private PowerShellToolExecutor executor;

	private ToolConfigPort config;

	@BeforeEach
	void setUp() throws Exception {
		// 关闭沙箱：execUnified 走 fallback 本地分支（真实 runNative 子进程）
		config = mock(ToolConfigPort.class);
		when(config.sandbox()).thenReturn(new ToolConfigPort.Sandbox(false, null, null));
		when(config.bash()).thenReturn(new ToolConfigPort.Bash(2_000, 600_000, 1024 * 1024,
				new ToolConfigPort.Bash.PowerShell(1_000_000, 3_000L)));
		executor = new PowerShellToolExecutor(config);
		// 反射注入 resolvedShellCommand（绕过 @PostConstruct 探测，直接固定 windows powershell.exe）
		Field shellField = PowerShellToolExecutor.class.getDeclaredField("resolvedShellCommand");
		shellField.setAccessible(true);
		shellField.set(executor, List.of("powershell", "-NoProfile", "-EncodedCommand"));
		// 反射注入 sandboxContainerManager（与 BashToolExecutorSandboxTest 同模式）
		SandboxContainerManager manager = new SandboxContainerManager(config);
		Field managerField = AbstractShellExecutor.class.getDeclaredField("sandboxContainerManager");
		managerField.setAccessible(true);
		managerField.set(executor, manager);
	}

	@Test
	void 取消令牌点亮时杀子进程快速返回() {
		CompletableFuture<Void> cancellation = new CompletableFuture<>();
		// 500ms 后点亮取消令牌（模拟用户在命令执行期间点「停止」）
		CompletableFuture.delayedExecutor(500, TimeUnit.MILLISECONDS).execute(() -> cancellation.complete(null));
		ToolExecutionContext execCtx = newContext(cancellation);
		// 等价模拟 DomainToolCallbackAdapter 的统一挂点：令牌点亮 -> onCancel（杀子进程）
		execCtx.cancellation().whenComplete((v, err) -> executor.onCancel(execCtx));

		long start = System.nanoTime();
		ToolExecutionResult result = executor
			.execute(new PowerShellDecision.ExecuteCommand("Start-Sleep -Seconds 30", null, 600_000L), execCtx);

		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

		// 30s 的命令在取消后数百毫秒内返回（远小于 10s 即视为响应了取消）
		assertThat(elapsedMs).as("取消后应快速返回，实际耗时 %d ms", elapsedMs).isLessThan(10_000);
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.text()).as("取消文案").contains("取消");
	}

	@Test
	void 未取消时命令正常执行完成() {
		ToolExecutionResult result = executor
			.execute(new PowerShellDecision.ExecuteCommand("Start-Sleep -Milliseconds 500; Write-Output ps-done", null,
					null), newContext(new CompletableFuture<>()));

		assertThat(result.isSuccess()).isTrue();
	}

	@SuppressWarnings("unchecked")
	private ToolExecutionContext newContext(CompletableFuture<Void> cancellation) {
		Workspace workspace = mock(Workspace.class);
		when(workspace.cwd()).thenReturn(tempDir);
		ToolCallRequest<?> request = mock(ToolCallRequest.class);
		when(request.workspace()).thenReturn(workspace);
		// toolUseId 是取消进程注册表 key（ConcurrentHashMap 禁 null key）：不 mock 则 execute 内
		// activeProcesses.put(null, ...) 直接 NPE
		when(request.toolUseId()).thenReturn("call_cancel_test");
		return new ToolExecutionContext(request, config, mock(StreamCallbacks.class), cancellation);
	}

}