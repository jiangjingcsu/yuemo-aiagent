package com.yuemo.ai.chat.domain.port.registry;

/**
 * 可重新加载的资源端口契约。
 * <p>
 * 所有支持运行时重新加载配置的 Registry 实现此接口，统一 reload 语义：配置文件变更后调用 {@link #reload()}
 * 即可生效，无需重启应用；进行中的请求使用旧快照不受影响，新请求拿到最新配置。
 * </p>
 * <p>
 * 实现必须保证线程安全（reload 与并发读不互斥、不损坏内部状态）。
 * </p>
 */
public interface Reloadable {

	/**
	 * 重新加载资源配置。
	 * <p>
	 * 实现策略由具体 Registry 决定（重建实例 / 替换快照 / 主动重载字段等）， 但语义统一为"调用后下次查询拿到最新配置"。
	 * </p>
	 */
	void reload();

}
