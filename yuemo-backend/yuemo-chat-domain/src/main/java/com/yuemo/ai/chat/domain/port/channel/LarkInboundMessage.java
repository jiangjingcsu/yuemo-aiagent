package com.yuemo.ai.chat.domain.port.channel;

/**
 * 飞书入站消息（Inbound：飞书 -> Agent）。
 * <p>
 * 值对象，描述一条飞书里 @ 机器人发来的消息事件，剥离 SDK 细节（如 open_message_id/sender_type 等）， 统一收敛为 Agent
 * 通道所需的四个字段。由飞书传输适配器（infrastructure）在收到事件后构造并交给 应用层 {@code LarkChannelService} 消费，domain
 * 不感知飞书 SDK 类型。
 * </p>
 *
 * @param chatId 飞书会话 ID（私聊为单聊 chat_id），决定项目绑定与文件操作范围
 * @param userId 发送者飞书 open_id，决定会话隔离维度
 * @param text 文本正文（已剥离 @ 机器人前缀等场景噪音）
 * @param privateChat 是否私聊（P2P）。私聊无群聊概念，允许走默认项目目录配置；群聊必须预先绑定项目
 */
public record LarkInboundMessage(String chatId, String userId, String text, boolean privateChat) {

	public LarkInboundMessage {
		if (chatId == null || chatId.isBlank()) {
			throw new IllegalArgumentException("飞书 chatId 不能为空");
		}
		if (userId == null || userId.isBlank()) {
			throw new IllegalArgumentException("飞书 userId 不能为空");
		}
	}

}