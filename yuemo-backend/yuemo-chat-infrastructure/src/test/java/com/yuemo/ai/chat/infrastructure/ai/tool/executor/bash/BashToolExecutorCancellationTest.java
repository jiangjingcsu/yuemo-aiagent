package com.yuemo.ai.chat.infrastructure.ai.tool.executor.bash;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.bash.BashDecision;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.shell.AbstractShellExecutor;
import com.yuemo.ai.chat.infrastructure.sandbox.SandboxContainerManager;

/**
 * Shell 工具取消响应测试（缺口 G2）：取消令牌点亮时杀子进程快速返回取消文案， 不等自身超时（对齐 claude-code treeKill / opencode
 * handle.kill 语义）。
 * <p>
 * 走本地 native 分支（关闭沙箱，真实子进程）；统一挂点（令牌 whenComplete -> onCancel） 是 DomainToolCallbackAdapter
 * 的职责，测试在此等价模拟该挂点以验证契约全链路。
 * </p>
 */
class BashToolExecutorCancellationTest {

	@TempDir
	Path tempDir;

	private BashToolExecutor executor;

	private ToolConfigPort config;

	@BeforeEach
	void setUp() throws Exception {
		// 取消语义依赖「sleep 是真执行且跑满 N 秒」：Windows App Execution Alias stub bash
		// （WSL 未安装时的 bash.exe 占位）会快速失败，无法验证杀子进程路径，跳过（与产品内
		// EnvironmentSectionProvider 的 bash 可用性探测口径一致）
		Assumptions.assumeTrue(bashActuallyRunsSleep(), "bash 不可用（疑似 App Execution Alias stub），跳过取消测试");
		// 关闭沙箱：execUnified 走 fallback 本地分支（真实 runNative 子进程）
		config = mock(ToolConfigPort.class);
		when(config.sandbox()).thenReturn(new ToolConfigPort.Sandbox(false, null, null));
		when(config.bash()).thenReturn(new ToolConfigPort.Bash(2_000, 600_000, 1024 * 1024, null));
		executor = new BashToolExecutor();
		// 反射注入 sandboxContainerManager（与 BashToolExecutorSandboxTest 同模式）
		SandboxContainerManager manager = new SandboxContainerManager(config);
		Field managerField = AbstractShellExecutor.class.getDeclaredField("sandboxContainerManager");
		managerField.setAccessible(true);
		managerField.set(executor, manager);
	}

	/**
	 * 探测 bash 是否真正执行 sleep（stub bash 会立即失败）： {@code bash -c "sleep 0.3 && echo ok"} 在真实
	 * bash 上约 300ms+ 且输出 ok。
	 */
	private boolean bashActuallyRunsSleep() {
		try {
			Process p = new ProcessBuilder("bash", "-c", "sleep 0.3 && echo bash-ok").redirectErrorStream(true).start();
			boolean finished = p.waitFor(5, TimeUnit.SECONDS);
			if (!finished) {
				p.destroyForcibly();
				return false;
			}
			byte[] bytes = p.getInputStream().readAllBytes();
			return new String(bytes).contains("bash-ok");
		}
		catch (Exception e) {
			return false;
		}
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
		ToolExecutionResult result = executor.execute(new BashDecision.ExecuteCommand("sleep 30", null, 600_000L),
				execCtx);

		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

		// 30s 的命令在取消后数百毫秒内返回（远小于 10s 即视为响应了取消）
		assertThat(elapsedMs).as("取消后应快速返回，实际耗时 %d ms", elapsedMs).isLessThan(10_000);
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.text()).as("取消文案").contains("取消");
	}

	@Test
	void 未取消时命令正常执行完成() {
		ToolExecutionResult result = executor.execute(
				new BashDecision.ExecuteCommand("sleep 1 && echo done", null, null),
				newContext(new CompletableFuture<>()));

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