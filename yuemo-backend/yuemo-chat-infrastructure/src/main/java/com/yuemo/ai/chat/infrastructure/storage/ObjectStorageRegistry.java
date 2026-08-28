package com.yuemo.ai.chat.infrastructure.storage;

import java.util.HashMap;
import java.util.Map;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.configuration.ObjectStorageConfigChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.ObjectStorageSettings;
import com.yuemo.ai.chat.domain.model.storage.StorageCategory;
import com.yuemo.ai.chat.domain.model.storage.StorageRef;
import com.yuemo.ai.chat.domain.port.config.ObjectStorageConfigPort;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;
import com.yuemo.ai.chat.domain.port.storage.ObjectStorageResolver;

import lombok.extern.slf4j.Slf4j;

/**
 * 对象存储注册表：持有所有已配置的 {@link ObjectStoragePort} 实例，支持配置变更后 reload 重建，并按
 * provider key 解析实例。
 * <p>
 * 对齐 {@code AsrProviderRegistry}/{@code TtsProviderRegistry} 的模式：启动时按配置为每个 provider 创建实例，
 * 配置变更时 reload。与 TTS/ASR 不同，对象存储以 Map&lt;key, ObjectStoragePort&gt; 并存全部 provider，
 * 由请求方按 {@code Delivery.provider} 指定用哪个。
 * </p>
 * <p>
 * 同时实现 {@link ObjectStorageResolver}（按 key 解析实例）与 {@link ObjectStoragePort}（{@code resolve(null)}
 * 回退到第一个），让 interface 层可直接注入 domain 端口，不依赖 infrastructure 层。
 * </p>
 * <p>
 * 后端运行在虚拟线程池，{@code volatile} Map 引用赋值原子，无需 synchronized；reload 期间可能短暂返回旧实例，
 * 调用方 {@code upload/loadBytes} 本身无状态依赖，可接受。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Config as ObjectStorageConfigPort
 *     participant Factory as ObjectStorageFactory
 *     participant Registry as ObjectStorageRegistry
 *
 *     Config->>Registry: init()/reload()
 *     Registry->>Config: current()
 *     Config-->>Registry: ObjectStorageSettings
 *     Registry->>Registry: 遍历 providers Map 逐个 create
 *     Registry-->>Registry: Map&lt;key, ObjectStoragePort&gt;
 *     Caller->>Registry: resolve(providerKey)
 *     Registry-->>Caller: 对应实例（缺省回退第一个）
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class ObjectStorageRegistry implements ObjectStoragePort, ObjectStorageResolver {

	private final ObjectStorageConfigPort configPort;

	private final ObjectStorageFactory factory;

	private volatile Map<String, ObjectStoragePort> instances = Map.of();

	public ObjectStorageRegistry(ObjectStorageConfigPort configPort, ObjectStorageFactory factory) {
		this.configPort = configPort;
		this.factory = factory;
		init();
	}

	private void init() {
		ObjectStorageSettings settings = configPort.current();
		Map<String, ObjectStoragePort> built = new HashMap<>();
		settings.providers().forEach((key, def) -> built.put(key, factory.create(def)));
		this.instances = Map.copyOf(built);
		log.info("[STORAGE] 已初始化 {} 个对象存储后端: {}", built.size(), built.keySet());
	}

	/** 配置变更后重建所有实例（原子替换 volatile Map 引用） */
	public void reload() {
		init();
	}

	/**
	 * 监听对象存储配置变更事件，自动 reload 重建实例。
	 * <p>
	 * 对齐 TTS/ASR 的 ConfigChangedEvent → Registry.reload 模式：
	 * {@code ObjectStorageSettingsLoader.patchAndSave} 写盘后发布事件，本方法捕获后重建。
	 * </p>
	 */
	@EventListener
	public void onConfigChanged(ObjectStorageConfigChangedEvent event) {
		log.info("[STORAGE] 配置变更事件，开始 reload");
		reload();
	}

	// ==================== ObjectStorageResolver 实现 ====================

	@Override
	public ObjectStoragePort resolve(String providerKey) {
		ObjectStoragePort port = providerKey == null ? null : instances.get(providerKey);
		if (port != null) {
			return port;
		}
		// 未指定或 key 不存在时回退到第一个已配置 provider；无任何配置时返回 NoOp（不抛空）
		return instances.values().stream().findFirst().orElse(NoOpObjectStorage.INSTANCE);
	}

	// ==================== ObjectStoragePort 委托实现（转发给 resolve(null) 解析的实例）
	// ====================

	@Override
	public StorageRef upload(byte[] bytes, String filename, StorageCategory category) {
		return resolve(null).upload(bytes, filename, category);
	}

	@Override
	public byte[] loadBytes(StorageRef ref) {
		return resolve(null).loadBytes(ref);
	}

	@Override
	public StorageRef resolveRef(String publicUrl) {
		return resolve(null).resolveRef(publicUrl);
	}

	@Override
	public boolean isConfigured() {
		return resolve(null).isConfigured();
	}

	/**
	 * 未配置时的空实现：所有调用抛异常，{@link #isConfigured()} 返回 false。
	 * <p>
	 * 让 {@code resolve()} 永不返回 null，调用方无需做空判断。
	 * </p>
	 */
	private static class NoOpObjectStorage implements ObjectStoragePort {

		/** 单例（无状态空实现） */
		private static final NoOpObjectStorage INSTANCE = new NoOpObjectStorage();

		@Override
		public StorageRef upload(byte[] bytes, String filename, StorageCategory category) {
			throw new IllegalStateException("对象存储未配置");
		}

		@Override
		public byte[] loadBytes(StorageRef ref) {
			throw new IllegalStateException("对象存储未配置");
		}

		@Override
		public StorageRef resolveRef(String publicUrl) {
			throw new IllegalStateException("对象存储未配置");
		}

		@Override
		public boolean isConfigured() {
			return false;
		}

	}

}