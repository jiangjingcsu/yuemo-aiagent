package com.yuemo.ai.chat.domain.port.channel;

import java.util.Map;

import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;

/**
 * 飞书配置存储端口（domain 层抽象）。
 * <p>
 * 由 infrastructure 层的 {@code LarkConfigSettingsLoader} 实现，从 settings.json 的 {@code lark}
 * 段读取 运行期配置。配置消费端（{@code LarkChannelService}）直接调用本端口方法，无需做 null 兜底——合并后的
 * {@link LarkConfig} 各字段必为非 null 默认值。
 * </p>
 * <p>
 * 实现带内存缓存（对齐 {@code ChatSettingsLoader} 策略 A）：{@link #current()} 首次读盘后缓存，后续直接
 * 返回内存值；{@link #patchAndSave} 写盘后失效缓存。该缓存仅对写路径保证一致性（项目所有写入口均走
 * {@link #patchAndSave}），进程外直接改 settings.json 不被感知（与无缓存时语义一致）。
 * </p>
 */
public interface LarkConfigStore {

	/** 获取当前生效的飞书配置快照（未配置时返回 {@link LarkConfig#empty()}；有内存缓存，非首次调用不读盘） */
	LarkConfig current();

	/**
	 * PATCH 飞书配置段并写盘。
	 * <p>
	 * patches 的 key 相对 {@code lark} 段根（如 {@code "enabled"}、{@code "appId"}、
	 * {@code "allowedUserIds"}），非 null 覆盖、null 删除。写盘后发布 {@code LarkConfigChangedEvent} 触发
	 * {@code LarkChannelService.reconfigure()}。
	 * </p>
	 * @param patches 字段路径→值（相对 lark 段根）
	 * @return 写盘后的新配置快照
	 */
	LarkConfig patchAndSave(Map<String, Object> patches);

}