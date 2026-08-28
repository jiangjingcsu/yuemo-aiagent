package com.yuemo.ai.chat.infrastructure.ai.tool.executor.bash;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.model.capability.tool.bash.BashDecision;
import com.yuemo.ai.chat.domain.model.capability.tool.bash.BashInput;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.shell.AbstractShellExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ShellOutput;
import com.yuemo.ai.chat.infrastructure.sandbox.DockerSandboxService;
import com.yuemo.ai.chat.infrastructure.sandbox.SandboxContainerManager;

/**
 * Bash 工具真实执行（沙箱分支）集成测试：验证 {@link BashToolExecutor} 在 {@code sandbox.enabled=true} 时，经
 * {@link AbstractShellExecutor#runShellCommand} 委托沙箱策略在 Docker 容器内执行命令，且工作区文件经 bind mount
 * 在容器内可见。
 * <p>
 * 需要 Docker 可用；不可用时跳过（{@link Assumptions}），与 {@code SandboxShellExecStrategyTest} 一致。 命令用
 * {@code uname -o} 返回 {@code Linux} 证明在 Linux 容器内执行（Windows 本地 MINGW bash 返回
 * {@code MINGW64_NT-...}，不含 {@code Linux}），用 {@code cat hello.txt} 证明宿主机工作区文件在容器内可见。
 * <p>
 * 注：PoC 用 {@code alpine:3.20}（busybox）时 {@code uname -o} 输出 {@code Linux}；产品态默认
 * {@code ubuntu:22.04}（glibc）时输出 {@code GNU/Linux}，故断言取交集 {@code Linux}。
 * </p>
 * </p>
 */
class BashToolExecutorSandboxTest {

	/** PoC 用最小镜像（产品态由配置控制，默认 ubuntu:22.04） */
	private static final String IMAGE = "alpine:3.20";

	@Test
	void bash_tool_runs_command_in_sandbox_container() throws Exception {
		Assumptions.assumeTrue(dockerAvailable(), "Docker 不可用，跳过沙箱集成测试");

		// 1. 配置端口：沙箱开启 + bash 超时配置
		ToolConfigPort config = mock(ToolConfigPort.class);
		when(config.sandbox()).thenReturn(new ToolConfigPort.Sandbox(true, IMAGE, "/workspace"));
		when(config.bash()).thenReturn(new ToolConfigPort.Bash(120_000, 600_000, 1_048_576, null));

		// 2. 隧道：真实容器管理器，反射注入 BashToolExecutor 的 @Autowired sandboxContainerManager 字段
		SandboxContainerManager manager = new SandboxContainerManager(config);
		try {
			BashToolExecutor executor = new BashToolExecutor();
			Field managerField = AbstractShellExecutor.class.getDeclaredField("sandboxContainerManager");
			managerField.setAccessible(true);
			managerField.set(executor, manager);

			// 3. 临时 workspace（容器复用 key 与 bind mount 源），写入宿主机文件
			Path workspacePath = Files.createTempDirectory("bash-sandbox-integration");
			Files.writeString(workspacePath.resolve("hello.txt"), "hi from host");
			Workspace workspace = Workspace.create("sandbox-ws", workspacePath);

			// 4. 构造请求上下文
			BashInput input = new BashInput("cat hello.txt && echo container-bash-ok && uname -o", null, null);
			ToolCallRequest<BashInput> request = new ToolCallRequest<>(input, "{}", "tool-sandbox-1", workspace,
					PermissionMode.DEFAULT, 0);
			ToolExecutionContext ctx = new ToolExecutionContext(request, config, mock(StreamCallbacks.class));

			// 5. 执行 Bash 工具（沙箱分支）
			ToolExecutionResult result = executor.execute(new BashDecision.ExecuteCommand(input.command(), null, null),
					ctx);

			// 6. 验证：容器内执行（Linux）+ 工作区文件可见 + 命令成功
			ShellOutput shellOutput = (ShellOutput) result.structured();
			assertEquals(0, shellOutput.exitCode(), "命令应在容器内成功退出");
			assertTrue(result.text().contains("hi from host"), "容器内应读到 bind mount 的宿主机文件 hello.txt");
			assertTrue(result.text().contains("container-bash-ok"), "应在容器内执行命令");
			assertTrue(result.text().contains("Linux"), "uname -o 应返回 Linux 证明在 Linux 容器内执行");
		}
		finally {
			// cleanupAll() 为 package-private（sandbox 包），跨包需反射调用；JVM 退出的 shutdown hook
			// 同样会兜底清理
			Method cleanup = SandboxContainerManager.class.getDeclaredMethod("cleanupAll");
			cleanup.setAccessible(true);
			cleanup.invoke(manager);
		}
	}

	/** 探测 Docker 守护进程是否可达。 */
	private boolean dockerAvailable() {
		try {
			DockerSandboxService.connect();
			return true;
		}
		catch (RuntimeException e) {
			return false;
		}
	}

}