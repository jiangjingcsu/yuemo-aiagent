package com.yuemo.ai.chat.domain.model.channel.lark;

import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.port.channel.LarkInboundMessage;

/**
 * 飞书触发白名单策略（领域规则）。
 * <p>
 * 决定一条入站消息是否被允许触发 Agent：用户白名单与会话白名单任一配置为非空集合时必须命中， 两者都为空表示不限制（开放 触发）。校验基于
 * {@link LarkConfig}（settings.json {@code lark} 段）， 由应用层在受理入站消息前调用。
 * </p>
 * <p>
 * <b>安全语义</b>：白名单是触发边界（谁可以驱动 Agent 干活），非数据访问边界——绑定后的文件操作范围由目录绑定决定。
 * </p>
 *
 * @param config 当前生效的飞书配置（用户/会话白名单）
 * @param message 入站消息（chatId / userId）
 * @return true 表示允许触发
 */
public final class LarkWhitelistPolicy {

	/**
	 * 入站消息白名单校验。
	 * @param config 当前生效的飞书配置（用户/会话白名单）
	 * @param message 入站消息（chatId / userId）
	 * @return true 表示允许触发
	 */
	public boolean isAllowed(LarkConfig config, LarkInboundMessage message) {
		return isAllowed(config, message.userId(), message.chatId());
	}

	/**
	 * 卡片按钮回调白名单校验（与 {@link #isAllowed(LarkConfig, LarkInboundMessage)} 同口径）。
	 * <p>
	 * 回调的定位字段（chatId / userId）与入站消息一致，白名单判定规则完全相同，仅载体不同。
	 * </p>
	 * @param config 当前生效的飞书配置（用户/会话白名单）
	 * @param action 卡片回调（chatId / userId / 所选 workspaceId）
	 * @return true 表示允许触发
	 */
	public boolean isAllowed(LarkConfig config, LarkCardAction action) {
		return isAllowed(config, action.userId(), action.chatId());
	}

	/** 用户或会话任意一项配置为非空集合时必须命中，否则拒绝（两条入口共用的核心判定）。 */
	private boolean isAllowed(LarkConfig config, String userId, String chatId) {
		if (!config.allowedUserIds().isEmpty() && !config.allowedUserIds().contains(userId)) {
			return false;
		}
		return config.allowedChatIds().isEmpty() || config.allowedChatIds().contains(chatId);
	}

}
