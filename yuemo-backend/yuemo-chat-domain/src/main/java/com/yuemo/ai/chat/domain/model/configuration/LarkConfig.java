package com.yuemo.ai.chat.domain.model.configuration;

import java.util.List;

/**
 * 飞书通道配置段（顶级 record，独立于 ChatSettings/TtsSettings/AsrSettings）。
 * <p>
 * 对应 settings.json 的 {@code lark} 字段，是飞书通道唯一的运行期配置来源。字段序列化使用 camelCase （如
 * {@code appId}/{@code allowedUserIds}），与 settings.json 其他段保持一致。
 * </p>
 * <p>
 * 该配置承载两类语义：
 * </p>
 * <ul>
 * <li><b>开关与凭证</b>：{@code enabled}（是否启动飞书连接）+
 * {@code appId}/{@code appSecret}（飞书自建应用凭据）。</li>
 * <li><b>安全与服务参数</b>：{@code allowedUserIds}/{@code allowedChatIds}（触发白名单，空表示不限制）、
 * {@code patchThrottleMillis}（卡片节流）、{@code defaultPrivateChatDirectory}（私聊默认项目目录）。</li>
 * </ul>
 * <p>
 * 加载 / 写盘 / 变更通知由独立的 {@code LarkConfigSettingsLoader} 负责（对齐 ObjectStorageSettingsLoader
 * 模式）。
 * </p>
 *
 * @param enabled 是否启用飞书通道（false 时不建立连接）
 * @param appId 飞书自建应用 App ID（形如 cli_xxx）
 * @param appSecret 飞书自建应用 App Secret
 * @param allowedUserIds 允许触发的飞书用户 open_id 白名单，空表示不限制（安全边界）
 * @param allowedChatIds 允许触发的飞书会话 chat_id 白名单，空表示不限制（安全边界）
 * @param patchThrottleMillis 卡片 patch 节流间隔（毫秒），低于下限会被强制提升到 50
 * @param defaultPrivateChatDirectory 私聊默认项目目录，空表示不支持私聊（仅群聊在绑定项目后可触发）
 */
public record LarkConfig(boolean enabled, String appId, String appSecret, List<String> allowedUserIds,
		List<String> allowedChatIds, Long patchThrottleMillis, String defaultPrivateChatDirectory) {

	/** 卡片节流最小间隔下限（毫秒），防止 0/负数导致的 patch 风暴 */
	private static final long MIN_THROTTLE_MILLIS = 50;

	public LarkConfig {
		appId = appId == null ? "" : appId;
		appSecret = appSecret == null ? "" : appSecret;
		allowedUserIds = allowedUserIds == null ? List.of() : List.copyOf(allowedUserIds);
		allowedChatIds = allowedChatIds == null ? List.of() : List.copyOf(allowedChatIds);
		patchThrottleMillis = patchThrottleMillis == null || patchThrottleMillis < MIN_THROTTLE_MILLIS
				? MIN_THROTTLE_MILLIS : patchThrottleMillis;
		defaultPrivateChatDirectory = defaultPrivateChatDirectory == null ? "" : defaultPrivateChatDirectory;
	}

	/** 默认空配置（未配置 lark 段时使用：关闭且不限制白名单） */
	public static LarkConfig empty() {
		return new LarkConfig(false, "", "", List.of(), List.of(), MIN_THROTTLE_MILLIS, "");
	}
}