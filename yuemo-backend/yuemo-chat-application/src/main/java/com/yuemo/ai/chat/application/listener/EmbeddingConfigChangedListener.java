package com.yuemo.ai.chat.application.listener;

import com.yuemo.ai.chat.application.service.MemoryBindingService;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingConfigChangedEvent;
import com.yuemo.ai.chat.domain.port.memory.MemoryVectorStoreAdminPort;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Embedding 配置变更副作用消费者（监听 {@link EmbeddingConfigChangedEvent}）。
 *
 * <p>
 * 事件由 {@link EmbeddingConfigChangedEvent} 承载，双触发源：
 * </p>
 * <ol>
 * <li>{@code BusinessConfigHolder.patchSegment(ConfigSegment.EMBEDDING, ...)} ——
 * embeddingModels 段 providers 变化（新增/修改/删除 provider 或模型）</li>
 * <li>{@code BusinessConfigHolder.patchSegment(ConfigSegment.MEMORY, ...)} —— memory 段
 * {@code embeddingModel} 选择变化（用户切换记忆向量化模型）</li>
 * </ol>
 * <p>
 * 本监听器做两件事：
 * </p>
 * <ol>
 * <li>经 {@link MemoryVectorStoreAdminPort#reload()} 重建向量库：内部先经
 * {@code EmbeddingProviderRegistry.reloadAndProbe()} 重建全部模型实例（探活通过才替换引用）， 再按 memory
 * 段当前选择的模型签名决定是否重建向量索引 —— 新模型不可用时保留旧模型与旧索引， 不破坏现有记忆召回。</li>
 * <li>调 {@link MemoryBindingService#rebind()} 按当前生效配置重新绑定仓储/召回器 —— 保障「绑定实现」
 * 与「当前生效配置」一致；绑定失败保留旧绑定。</li>
 * </ol>
 *
 * <p>
 * 副作用失败不影响配置写盘结果（配置已生效，仅模型/索引切换失败），异常被捕获记录 WARN 后吞掉。
 * </p>
 */
@Component
@Slf4j
public class EmbeddingConfigChangedListener {

	private final MemoryVectorStoreAdminPort adminPort;

	private final MemoryBindingService binder;

	public EmbeddingConfigChangedListener(MemoryVectorStoreAdminPort adminPort, MemoryBindingService binder) {
		this.adminPort = adminPort;
		this.binder = binder;
	}

	@EventListener
	public void onEmbeddingConfigChanged(EmbeddingConfigChangedEvent event) {
		try {
			boolean reloaded = adminPort.reload();
			log.info("[CONFIG-CHANGE] embedding 段变更处理完成, storeReloaded={}", reloaded);
		}
		catch (Exception e) {
			log.warn("[CONFIG-CHANGE] embedding 模型/索引切换失败（不影响配置写盘）: {}", e.getMessage(), e);
		}
		// 按当前生效配置重新绑定仓储/召回器（失败保留旧绑定，见 MemoryBindingService.rebind）
		boolean rebound = binder.rebind();
		log.info("[CONFIG-CHANGE] embedding 配置变更后重新绑定记忆仓储: rebound={}", rebound);
	}

}
