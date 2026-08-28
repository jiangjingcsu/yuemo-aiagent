package com.yuemo.ai.chat.application.listener;

import com.yuemo.ai.chat.application.service.MemoryBindingService;
import com.yuemo.ai.chat.domain.model.configuration.MemoryStoreConfigChangedEvent;
import com.yuemo.ai.chat.domain.port.memory.MemoryVectorStoreAdminPort;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 记忆存储配置变更副作用消费者（监听 {@link MemoryStoreConfigChangedEvent}）。
 * <p>
 * 事件由 {@code BusinessConfigHolder.publishSegmentEvent} MEMORY 分支在「存储范式（storageMode
 * vector↔document）变化，或向量上下文中引擎（file↔chroma/milvus）/连接参数（engineParams，url/token/collection）
 * 变化」时发布。本监听器做两件事：
 * </p>
 * <ol>
 * <li>经 {@link MemoryVectorStoreAdminPort#switchStore()} 按新引擎构建并原子替换向量存储 —— 探活已在配置 写盘前由
 * {@code MemoryStoreProbe} 把关（失败不写盘），故此处仅负责构建 + 替换，不重复探活。</li>
 * <li>调 {@link MemoryBindingService#rebind()} 按当前生效配置重新绑定仓储/召回器 —— 存储范式
 * （vector↔document）变化后，绑定的仓储需随之切换（文档型绑定 markdown、向量化绑定 vector）； 绑定失败保留旧绑定（见
 * {@code MemoryBindingService.rebind} 失败语义）。</li>
 * </ol>
 * <p>
 * 副作用失败不影响配置写盘结果（配置已生效，仅引擎切换/绑定失败，保留旧引擎与旧绑定），异常被捕获记录 WARN 后吞掉。
 * </p>
 */
@Component
@Slf4j
public class MemoryStoreConfigChangedListener {

	private final MemoryVectorStoreAdminPort adminPort;

	private final MemoryBindingService binder;

	public MemoryStoreConfigChangedListener(MemoryVectorStoreAdminPort adminPort, MemoryBindingService binder) {
		this.adminPort = adminPort;
		this.binder = binder;
	}

	@EventListener
	public void onMemoryStoreConfigChanged(MemoryStoreConfigChangedEvent event) {
		try {
			boolean switched = adminPort.switchStore();
			log.info("[CONFIG-CHANGE] memory 存储引擎配置变更处理完成, storeSwitched={}", switched);
		}
		catch (Exception e) {
			log.warn("[CONFIG-CHANGE] 存储引擎切换失败（不影响配置写盘，保留旧引擎）: {}", e.getMessage(), e);
		}
		// 存储范式（vector↔document）或引擎变化后，按当前生效配置重新绑定仓储/召回器（失败保留旧绑定）
		boolean rebound = binder.rebind();
		log.info("[CONFIG-CHANGE] 存储配置变更后重新绑定记忆仓储: rebound={}", rebound);
	}

}
