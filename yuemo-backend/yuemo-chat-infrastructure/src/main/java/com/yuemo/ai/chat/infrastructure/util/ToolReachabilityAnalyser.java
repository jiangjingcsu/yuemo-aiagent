package com.yuemo.ai.chat.infrastructure.util;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingProviderDefinition;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingSettings;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.EmbeddingSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.ToolReachabilityPort;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 工具运行时可达性分析器（infrastructure，每 turn 实时探测一次并作为当前 turn 快照缓存）。
 * <p>
 * 替代旧 {@code BashAvailabilityProbe}——旧实现启动期探测一次并缓存整个 JVM 生命周期，用户安装 bash / 重新配置记忆
 * 后必须重启服务才生效。本分析器每个 turn 装配 ChatContext 前经 {@link #analyze()} 实时探测一次：
 * </p>
 * <ul>
 * <li><b>bash 可达性</b>：复用原 {@code BashAvailabilityProbe} 的探测逻辑（仅 Windows，POSIX 默认可用），
 * 不缓存，每次调用实时执行</li>
 * <li><b>记忆可达性</b>：仅当 {@code memory.enabled()} 为 true 且已选择 embedding 模型
 * （{@code memory.embeddingModel}）时，探测该 provider baseUrl 连通性（短超时 HTTP）， 未启用/未选择模型则直接不可达
 * （记忆工具不召入，无需分析）</li>
 * </ul>
 * <p>
 * 探测结果缓存为 volatile {@code current}，仅供当前 turn 内消费（工具过滤 + 环境段同源，避免重复探测）；turn 结束即弃， 下一个 turn
 * 重新探测。任何探测失败降级为不可达，绝不抛出、绝不阻断 turn 启动。
 * </p>
 *
 * @param configPort 业务配置端口（读取 bash 探测超时 / memory.enabled）
 * @param embeddingSettingsProvider Embedding 配置提供者（读取默认 provider 的 baseUrl 探测连通性）
 */
@Component
@Slf4j
public class ToolReachabilityAnalyser implements ToolReachabilityPort {

	/** bash 可用性探针字符串，通过 {@code bash -c "echo __yuemo_bash_probe__"} 执行 */
	private static final String BASH_PROBE_MARKER = "__yuemo_bash_probe__";

	/** bash 探测默认超时（ms），读取 {@code chat.prompt.bashDetectTimeoutMs} 兜底值 */
	private static final long DEFAULT_BASH_DETECT_TIMEOUT_MS = 2000L;

	/** 记忆 embedding 可达性探测超时（秒，短超时避免慢主机阻塞每 turn 装配） */
	private static final int MEMORY_PROBE_TIMEOUT_SECONDS = 3;

	private final BusinessConfigPort configPort;

	private final EmbeddingSettingsProvider embeddingSettingsProvider;

	/** 当前 turn 的可达性快照（每 {@link #analyze()} 刷新一次；volatile 保证虚拟线程可见性） */
	private volatile ToolReachability current = ToolReachability.unknown();

	public ToolReachabilityAnalyser(BusinessConfigPort configPort,
			EmbeddingSettingsProvider embeddingSettingsProvider) {
		this.configPort = configPort;
		this.embeddingSettingsProvider = embeddingSettingsProvider;
	}

	@Override
	public ToolReachability analyze() {
		boolean bashReachable = probeBash();
		boolean memoryReachable = probeMemoryReachable();
		String bashDescription = bashDescription(bashReachable);
		ToolReachability result = new ToolReachability(bashReachable, memoryReachable, bashDescription);
		this.current = result;
		return result;
	}

	@Override
	public ToolReachability current() {
		return current;
	}

	/** 探测 bash 可用性（仅 Windows 探测；POSIX 默认可用）。失败/超时均视为不可达，失败不抛错。 */
	private boolean probeBash() {
		long timeoutMs = bashDetectTimeoutMs();
		if (!SystemUtils.isWindows()) {
			return true;
		}
		Process process = null;
		try {
			process = new ProcessBuilder("bash", "-c", "echo " + BASH_PROBE_MARKER).start();
			if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
				log.warn("[REACH] bash 探测超时（{}ms），视为不可达", timeoutMs);
				return false;
			}
			if (process.exitValue() != 0) {
				log.warn("[REACH] bash 探测退出码非 0: {}，视为不可达", process.exitValue());
				return false;
			}
			String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			return stdout.contains(BASH_PROBE_MARKER);
		}
		catch (IOException e) {
			log.warn("[REACH] bash 探测失败（可能 PATH 中无 bash）: {}，视为不可达", e.getMessage());
			return false;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			log.warn("[REACH] bash 探测被中断，视为不可达");
			return false;
		}
		finally {
			if (process != null && process.isAlive()) {
				process.destroyForcibly();
			}
		}
	}

	/** 探测记忆 embedding 可达性（仅 memory.enabled() 且已选择 embedding 模型时探测；否则不可达） */
	private boolean probeMemoryReachable() {
		ChatSettings.MemorySection memory = configPort.current().memory();
		if (memory == null || !Boolean.TRUE.equals(memory.enabled())) {
			return false;
		}
		// 文档型范式无需 embedding 即可达（markdown 仓储不依赖嵌入模型）
		if (memory.storageMode() == MemoryStorageMode.DOCUMENT) {
			return true;
		}
		ModelSelector selector = memory.embeddingModel();
		if (selector == null || selector.provider() == null || selector.model() == null) {
			log.warn("[REACH] 记忆已启用但未选择 embedding 模型（memory.embeddingModel），记忆工具视为不可达");
			return false;
		}
		EmbeddingSettings settings = embeddingSettingsProvider.load();
		if (settings == null || settings.providers().isEmpty()) {
			log.warn("[REACH] 记忆已启用但未配置 embedding providers，记忆工具视为不可达");
			return false;
		}
		EmbeddingProviderDefinition providerDef = settings.providers().get(selector.provider());
		if (providerDef == null) {
			log.warn("[REACH] 记忆已启用但选择 provider {} 不存在，记忆工具视为不可达", selector.provider());
			return false;
		}
		// 统一走领域 record 的 effectiveBaseUrl()（留空时按 type 使用默认端点），与 EmbeddingProviderFactory
		// 解析一致
		String baseUrl = providerDef.effectiveBaseUrl();
		if (baseUrl == null) {
			log.warn("[REACH] 记忆已启用但 provider type {} 无默认 baseUrl，记忆工具视为不可达", providerDef.type());
			return false;
		}
		try {
			HttpClient client = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(MEMORY_PROBE_TIMEOUT_SECONDS))
				.build();
			HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl))
				.GET()
				.timeout(Duration.ofSeconds(MEMORY_PROBE_TIMEOUT_SECONDS))
				.build();
			// 任一响应（含 4xx/5xx）都代表服务可达；仅 IOException/超时/拒绝连接视为不可达
			client.send(request, HttpResponse.BodyHandlers.discarding());
			return true;
		}
		catch (Exception e) {
			log.warn("[REACH] 记忆 embedding 探测失败（{}），记忆工具视为不可达", e.getMessage());
			return false;
		}
	}

	/** 生成环境段 "- Bash:" 行文案（与工具过滤同源；不可达时追加 "请使用 PowerShell" 提示给 LLM） */
	private String bashDescription(boolean available) {
		return available ? "可用" : "不可用（请使用 PowerShell）";
	}

	/** 读取 bash 探测超时（ms），缺失时兜底默认值 */
	private long bashDetectTimeoutMs() {
		ChatSettings.Prompt prompt = configPort.current().chat() != null ? configPort.current().chat().prompt() : null;
		return prompt != null && prompt.bashDetectTimeoutMs() != null ? prompt.bashDetectTimeoutMs()
				: DEFAULT_BASH_DETECT_TIMEOUT_MS;
	}

}