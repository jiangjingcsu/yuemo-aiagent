package com.yuemo.ai.chat.application.content;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprint;
import com.yuemo.ai.chat.domain.model.configuration.CompatibilityChangedEvent;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ReloadableContentSource;

import lombok.extern.slf4j.Slf4j;

/**
 * 内容动态感知引擎 —— 请求驱动的惰性指纹校验。
 * <p>
 * 在 LLM 调用前（经 {@code onStepStart}）被调用，对全部 {@link ReloadableContentSource} 执行草率指纹比对：
 * 某源当前指纹与上次快照不一致则触发该源 {@link ReloadableContentSource#reload()} 并通知回调方（application 层
 * {@code OrchestratorStreamCallbacks}）重拼 ChatContext 双通道 prompt sections。
 * </p>
 * <p>
 * <b>开关</b>：仅当 {@code chat.contentSensing.dynamic=true} 才启用感知；关闭（默认）时本引擎完全 no-op，行为
 * 退回现有「仅手动 reload + 配置事件」。兼容开关切换（{@link CompatibilityChangedEvent}）时清空指纹缓存。
 * </p>
 * <p>
 * <b>统一抽象</b>：skill/agent/rules/yuemo.md/mcp 各自实现 {@link ReloadableContentSource}（mcp 承载
 * {@code mcp.json} 单文件感知 + 重连，infra 层实现并注入），本引擎只依赖 domain 端口，不感知任何 infra 具体类， 依赖方向保持
 * application → domain。
 * </p>
 * <p>
 * <b>并发</b>：refresh 由单 turn 串行调用，指纹缓存用 {@link ConcurrentHashMap} 兜底多 turn 并发； reload 各源均为
 * 清 project 缓存 + volatile 原子替换，无锁安全（设计文档 §7.3）。
 * </p>
 */
@Component
@Slf4j
public class ContentChangeGauge {

	/** 指纹缓存：sourceType+workspaceKey -> 上次聚合指纹 */
	private final Map<String, ContentFingerprint> lastFingerprints = new ConcurrentHashMap<>();

	private final List<ReloadableContentSource> sources;

	private final BusinessConfigPort businessConfigPort;

	public ContentChangeGauge(List<ReloadableContentSource> sources, BusinessConfigPort businessConfigPort) {
		this.sources = sources;
		this.businessConfigPort = businessConfigPort;
	}

	/**
	 * 检测并刷新内容（开关关闭时直接返回，零开销）。
	 * <p>
	 * 逐个源做指纹比对，变化者 {@code reload()} 后记入变化集；最后统一交付回调方。
	 * </p>
	 * @param workspace 工作区聚合根（可为 null，仅做全局感知）
	 * @param onChanged 内容变化回调，参数为变化的 resourceType；无变化时不回调
	 */
	public void refreshIfChanged(Workspace workspace, Consumer<String> onChanged) {
		if (!dynamicEnabled()) {
			return;
		}
		if (onChanged == null) {
			return;
		}
		Set<String> changed = new LinkedHashSet<>();
		for (ReloadableContentSource source : sources) {
			if (sourceChanged(source, workspace)) {
				try {
					source.reload();
					changed.add(source.resourceType());
				}
				catch (Exception e) {
					// 单源 reload 失败不阻断其他源与整体请求，记录 warn 兜底（对齐各 Loader 容错哲学）
					log.warn("[CONTENT-GAUGE] 源 reload 失败: type={} - {}", source.resourceType(), e.getMessage());
				}
			}
		}
		for (String type : changed) {
			onChanged.accept(type);
		}
		if (!changed.isEmpty()) {
			log.info("[CONTENT-GAUGE] 检测到内容变化并已刷新: {}", changed);
		}
	}

	/** 开关：{@code chat.contentSensing.dynamic} 缺省视为 false。 */
	private boolean dynamicEnabled() {
		var sensing = businessConfigPort.current().chat().contentSensing();
		return sensing != null && sensing.dynamic() != null && sensing.dynamic();
	}

	/** 单源指纹有变化则更新缓存并返回 true。 */
	private boolean sourceChanged(ReloadableContentSource source, Workspace workspace) {
		String key = cacheKey(source.resourceType(), workspace);
		ContentFingerprint current = source.fingerprint(workspace);
		ContentFingerprint previous = lastFingerprints.get(key);
		if (current.equals(previous)) {
			return false;
		}
		// 首次感知（previous 为 null）时视为一次基准建立，不触发 reload——避免启动首轮无谓重扫
		if (previous == null) {
			lastFingerprints.put(key, current);
			return false;
		}
		lastFingerprints.put(key, current);
		log.info("[CONTENT-GAUGE] 源发生变化: type={} workspace={}", source.resourceType(),
				workspace == null ? "全局" : workspace.cwd());
		return true;
	}

	/** 指纹缓存 key：{sourceType}@{sanitizeCwd}（全局用 "global"）。 */
	private String cacheKey(String resourceType, Workspace workspace) {
		String scope = workspace == null || workspace.cwd() == null ? "global" : workspace.cwd().toString();
		return resourceType + "@" + scope;
	}

	/**
	 * 监听兼容开关变更事件：清空指纹缓存。
	 * <p>
	 * 兼容开关变化会导致各 {@link ReloadableContentSource} 的感知目录集合（含 {@code .trae/}、
	 * {@code .claude/}）改变，旧指纹基线不再适用，需清空待下次重新建立。（避免监听旧的整快照事件 被无关配置误触发。）
	 * </p>
	 * @param event 兼容开关变更事件（不关心具体开关，仅作为触发信号）
	 */
	@EventListener(CompatibilityChangedEvent.class)
	public void onCompatibilityChanged(CompatibilityChangedEvent event) {
		this.lastFingerprints.clear();
	}

}