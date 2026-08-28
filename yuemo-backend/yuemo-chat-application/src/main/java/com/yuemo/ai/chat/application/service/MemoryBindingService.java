package com.yuemo.ai.chat.application.service;

import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryRecaller;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepository;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepositoryFactory;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

/**
 * 记忆运行组件绑定服务 —— 在解析完配置后按配置内容绑定对应的仓储与召回器（回调绑定，非 Spring 自动注册）。
 * <p>
 * <b>为什么需要本服务</b>：记忆仓储有两种范式实现（DOCUMENT 文档型 / VECTOR 向量化），选型依赖
 * 「解析完成后的配置内容」（{@code memory.storageMode}），且配置变更后需按新配置重新选型。若靠 Spring 自动注册，两个实现会同时成为候选
 * bean（产生歧义），也无法保证「绑定的实现」与「当前生效 配置」一致。本服务作为 application 层的绑定入口：经
 * {@link MemoryRepositoryFactory} 按配置取到 目标仓储后，以 {@code volatile} 引用原子替换，并回调
 * {@link MemoryRecallService#bind} 让召回器 跟随当前仓储 —— 消费者（{@code MemoryApplicationService}
 * 等）统一经 {@link #repository} / {@link #recaller} 读取当前绑定，配置变化后无需重启即切到新实现。
 * </p>
 * <p>
 * <b>重新绑定语义</b>（对齐「配置正确才重新绑定，失败保留旧绑定」）：配置变更由 {@code MemoryStoreConfigChangedListener}
 * 监听事件后调 {@link #rebind()}；重建/选型失败（异常） 时保留旧引用不替换（失败不破坏现有记忆读写），仅记录 WARN。首次绑定在
 * {@link #initialize()} （容器启动、配置解析完成后）执行。
 * </p>
 * <pre>
 *  配置解析完成（BusinessConfigPort.current()）
 *       │  storageMode
 *       ▼
 *  MemoryRepositoryFactory.create(mode) ─► 目标仓储（markdown / vector）
 *       │
 *       ▼
 *  volatile repository = 目标仓储 ; recaller.bind(目标仓储)
 *       │
 *       ├── 消费者经 repository()/recaller() 读取当前绑定
 *       └── 配置变更 → rebind()（失败保留旧绑定）
 * </pre>
 */
@Slf4j
@Component
public class MemoryBindingService {

	private final MemoryRepositoryFactory factory;

	private final BusinessConfigPort configPort;

	/** 召回器（Spring 管理生命周期；经 {@link MemoryRecallService#bind} 跟随当前仓储） */
	private final MemoryRecallService recaller;

	/** 当前绑定的记忆仓储（volatile 原子替换；rebind 成功后才更新） */
	private volatile MemoryRepository repository;

	/**
	 * 重新绑定串行化锁（ReentrantLock：虚拟线程池下 synchronized 持锁阻塞会 pin 载体线程）。
	 * <p>
	 * ponytail: 全局锁天花板 —— rebind 是低频操作（仅启动 + 配置 PATCH 触发），并发 rebind 概率极低；
	 * 若未来出现高频切换需求，可改为读写锁细化。
	 * </p>
	 */
	private final ReentrantLock bindLock = new ReentrantLock();

	public MemoryBindingService(MemoryRepositoryFactory factory, BusinessConfigPort configPort,
			MemoryRecallService recaller) {
		this.factory = factory;
		this.configPort = configPort;
		this.recaller = recaller;
	}

	/**
	 * 首次绑定：容器启动、配置解析完成后按当前生效存储范式绑定仓储与召回器。
	 */
	@PostConstruct
	void initialize() {
		rebind();
	}

	/**
	 * 按当前生效配置重新绑定仓储与召回器。
	 * <p>
	 * 选型失败（工厂抛异常）时保留旧绑定并返回 false，不破坏现有记忆读写（对齐「失败不重新绑定」）。
	 * </p>
	 * @return 是否绑定成功
	 */
	public boolean rebind() {
		bindLock.lock();
		try {
			MemoryStorageMode mode = storageMode();
			MemoryRepository target = factory.create(mode);
			this.repository = target;
			this.recaller.bind(target);
			log.info("[MEMORY-BIND] 按当前配置绑定记忆仓储: storageMode={}, repository={}", mode,
					target.getClass().getSimpleName());
			return true;
		}
		catch (Exception e) {
			log.warn("[MEMORY-BIND] 仓储重新绑定失败，保留旧绑定: {}", e.getMessage(), e);
			return false;
		}
		finally {
			bindLock.unlock();
		}
	}

	/** 当前绑定的记忆仓储（未绑定前为 null） */
	public MemoryRepository repository() {
		return repository;
	}

	/** 当前绑定的召回器（固定实例，其内部仓储已随 rebind 更新） */
	public MemoryRecaller recaller() {
		return recaller;
	}

	/** 当前生效存储范式（memory.storageMode；配置缺失回退向量化 VECTOR） */
	public MemoryStorageMode storageMode() {
		BusinessConfigSnapshot snapshot = configPort.current();
		var memory = snapshot != null ? snapshot.memory() : null;
		MemoryStorageMode mode = memory != null ? memory.storageMode() : null;
		return mode != null ? mode : MemoryStorageMode.VECTOR;
	}

}
