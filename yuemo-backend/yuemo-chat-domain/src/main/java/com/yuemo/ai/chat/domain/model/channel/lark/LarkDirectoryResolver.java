package com.yuemo.ai.chat.domain.model.channel.lark;

import java.util.Optional;
import java.util.function.Function;

import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.port.channel.LarkInboundMessage;

/**
 * 飞书项目目录解析策略（领域规则）。
 * <p>
 * 决定一条入站消息归属哪个项目目录：<b>会话绑定优先</b>（{@code chatId -> directory} 映射）， 其次<b>私聊默认目录</b>（配置
 * {@code defaultPrivateChatDirectory}，仅私聊场景生效）；均无时返回空，由应用层提示先绑定。
 * </p>
 * <p>
 * <b>职责边界</b>：绑定映射的读取通过函数式入参 {@code boundDirectoryLookup} 注入（应用层以
 * {@code LarkBindingStore::directoryForChat} 提供），本策略保持纯净可独立单元测试。
 * </p>
 *
 * @param message 入站消息（chatId / 是否私聊）
 * @param config 当前生效的飞书配置（私聊默认目录）
 * @param boundDirectoryLookup 会话 -> 绑定目录 查询函数（应用层注入端口实现）
 * @return 解析到的项目目录绝对路径；无绑定时返回 {@link Optional#empty()}
 */
public final class LarkDirectoryResolver {

	/** 解析会话绑定目录：优先会话绑定，其次私聊默认目录，均无返回 empty（提示先绑定）。 */
	public Optional<String> resolve(LarkInboundMessage message, LarkConfig config,
			Function<String, Optional<String>> boundDirectoryLookup) {
		Optional<String> bound = boundDirectoryLookup.apply(message.chatId());
		if (bound.isPresent()) {
			return bound;
		}
		if (message.privateChat() && !config.defaultPrivateChatDirectory().isBlank()) {
			return Optional.of(config.defaultPrivateChatDirectory());
		}
		return Optional.empty();
	}

}
