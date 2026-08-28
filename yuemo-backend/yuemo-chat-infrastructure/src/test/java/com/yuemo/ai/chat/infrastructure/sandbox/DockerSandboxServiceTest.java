package com.yuemo.ai.chat.infrastructure.sandbox;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Volume;
import com.yuemo.ai.chat.infrastructure.sandbox.DockerSandboxService.ExecResult;
import com.yuemo.ai.chat.infrastructure.sandbox.DockerSandboxService.SandboxSettings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Docker 沙箱 PoC 端到端验证（手动/本机 Docker 场景）。
 * <p>
 * 验证四条链路：① docker-java 连接本机守护进程；② 镜像保障（拉取 alpine）；③ 创建容器 + bind mount 目录映射；④ 容器内 exec
 * 命令并分离 stdout/stderr。 Docker 不可用时整体跳过（ {@link Assumptions}）， 不影响 CI。
 * </p>
 */
class DockerSandboxServiceTest {

	/** PoC 用最小镜像（约 3MB，拉取快；产品态可换 ubuntu:22.04 等更全镜像） */
	private static final String IMAGE = "alpine:3.20";

	@Test
	void sandboxEndToEnd_withBindMount() throws Exception {
		DockerClient docker;
		try {
			docker = DockerSandboxService.connect();
		}
		catch (RuntimeException e) {
			Assumptions.assumeTrue(false, "Docker 不可用，跳过沙箱 PoC: " + e.getMessage());
			return;
		}

		DockerSandboxService service = new DockerSandboxService(docker, new SandboxSettings(IMAGE, "/workspace"));
		String containerId = null;
		try {
			service.ensureImageAvailable(IMAGE);

			// 宿主机临时目录 -> 容器 /workspace 的 bind mount，验证路径映射
			Path hostDir = Files.createTempDirectory("sandbox-poc");
			Files.writeString(hostDir.resolve("greeting.txt"), "hello from host");
			String hostPath = hostDir.toString().replace('\\', '/');
			Bind bind = new Bind(hostPath, new Volume("/workspace"));
			containerId = service.createContainer("sandbox-poc-" + System.currentTimeMillis(), IMAGE, List.of(bind));

			// ① 基础连通：echo
			ExecResult echo = service.exec(containerId, "echo hello-sandbox", 30_000);
			assertEquals(0, echo.exitCode(), "echo 应成功退出");
			assertTrue(echo.stdout().contains("hello-sandbox"), "echo 应输出 hello-sandbox");

			// ② bind mount 路径映射：读取宿主机写入的文件
			ExecResult cat = service.exec(containerId, "cat /workspace/greeting.txt", 30_000);
			assertEquals(0, cat.exitCode(), "cat 应成功退出");
			assertTrue(cat.stdout().contains("hello from host"), "容器内应读到宿主机文件内容");

			// ③ stderr 分离：命令向 stderr 写错误
			ExecResult err = service.exec(containerId, "echo oops >&2", 30_000);
			assertEquals(0, err.exitCode());
			assertTrue(err.stderr().contains("oops"), "stderr 应独立捕获 oops");
		}
		finally {
			if (containerId != null) {
				service.stopAndRemove(containerId);
			}
		}
	}

}