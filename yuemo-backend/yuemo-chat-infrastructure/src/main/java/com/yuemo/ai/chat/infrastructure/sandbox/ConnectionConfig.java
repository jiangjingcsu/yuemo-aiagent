package com.yuemo.ai.chat.infrastructure.sandbox;

import java.time.Duration;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import com.github.dockerjava.transport.DockerHttpClient;
import com.yuemo.ai.chat.infrastructure.sandbox.exception.SandboxConnectionException;

/**
 * Docker 连接配置工厂（infrastructure 层，纯静态工具）。
 * <p>
 * 负责根据运行时环境构造并 ping 通一个 {@code DockerClient}。连接端点优先级：环境变量 {@code DOCKER_HOST} → Docker
 * Desktop 默认 npipe 端点。连接建立后立即 {@code ping} 校验守护进程可达， 避免返回一个未连通的客户端。
 * </p>
 * <p>
 * 超时设置：connectionTimeout=5s + responseTimeout=10s。兼顾 Docker 未启动时快速失败与 daemon 启动初期 npipe
 * 响应缓慢的场景，配合 SandboxContainerManager 的探测重试机制避免误判。
 * </p>
 */
public final class ConnectionConfig {

	/** Docker Desktop 在 Windows 上的默认命名管道端点 */
	private static final String DEFAULT_NPIPE_HOST = "npipe:////./pipe/dockerDesktopLinuxEngine";

	/** 连接建立超时（npipe 连接可能因系统负载偶发缓慢，留足余量避免误判超时） */
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

	/** 响应等待超时（ping/exec 等命令的响应等待上限） */
	private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(10);

	private ConnectionConfig() {
	}

	/**
	 * 创建并校验 Docker 客户端连接。
	 * @return 已 ping 通的 DockerClient
	 * @throws SandboxConnectionException 未设置可用端点或守护进程不可达时抛出
	 */
	public static DockerClient createClient() {
		String host = resolveHost();
		try {
			DefaultDockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder()
				.withDockerHost(host)
				.build();
			// httpclient5 transport 不通过 ServiceLoader 注册 DockerCmdExecFactory，
			// 需显式构造 DockerHttpClient 并传给 getInstance(config, httpClient)，
			// 否则 DockerClientImpl 会因找不到 DockerCmdExecFactory 抛 NPE
			DockerHttpClient httpClient = new ApacheDockerHttpClient.Builder().dockerHost(config.getDockerHost())
				.sslConfig(config.getSSLConfig())
				.connectionTimeout(CONNECT_TIMEOUT)
				.responseTimeout(RESPONSE_TIMEOUT)
				.build();
			DockerClient client = DockerClientImpl.getInstance(config, httpClient);
			client.pingCmd().exec();
			return client;
		}
		catch (Exception e) {
			throw new SandboxConnectionException("连接 Docker 守护进程失败, host=" + host, e);
		}
	}

	/** 解析连接端点：优先 DOCKER_HOST 环境变量，缺省 Docker Desktop npipe。 */
	private static String resolveHost() {
		String host = System.getenv("DOCKER_HOST");
		return (host == null || host.isBlank()) ? DEFAULT_NPIPE_HOST : host;
	}

}