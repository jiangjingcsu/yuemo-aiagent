package com.yuemo.ai.chat.domain.port.storage;

/**
 * 对象存储 provider 解析端口：按 provider key 解析对应的 {@link ObjectStoragePort} 实例。
 * <p>
 * 对象存储不再有"单一全局启用 provider"，而是多 provider 并存。调用方（上传控制器等）根据请求携带的 provider key 解析对应实例上传。由
 * {@code ObjectStorageRegistry} 实现。
 * </p>
 */
public interface ObjectStorageResolver {

	/**
	 * 按 provider key 解析对象存储端口。
	 * <p>
	 * key 为 null/空白或未匹配时回退到第一个已配置的 provider；整个未配置时返回 NoOp 实例（{@code isConfigured()} 为
	 * false）。调用方无需对返回值做 null 判断。
	 * </p>
	 * @param providerKey 对象存储 provider key（可为 null）
	 * @return 对应的 ObjectStoragePort 实例（永不返回 null）
	 */
	ObjectStoragePort resolve(String providerKey);

}