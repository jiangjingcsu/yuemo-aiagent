package com.yuemo.ai.chat.infrastructure.channel.lark;

import com.yuemo.ai.chat.domain.port.channel.LarkBindingStore;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.domain.port.channel.LarkCredentialVerifier;
import com.yuemo.ai.chat.domain.port.channel.LarkTransport;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.ObjectMapper;

/**
 * 飞书传输适配器装配（infrastructure 侧）。
 * <p>
 * 暴露 {@link LarkTransport} 与 {@link LarkBindingStore} 两个端口 Bean，供应用层
 * {@code LarkChannelService} 消费。端口实现放在 infrastructure，应用层只依赖 domain 端口，保持「infrastructure
 * 仅依赖 domain」的分层约束。
 * </p>
 * <p>
 * 端口 Bean <b>始终装配</b>（不做 {@code lark.enabled} 条件过滤）——是否建立飞书连接由运行期
 * {@code LarkConfig.enabled} 决定，由 {@code LarkChannelService.start/reconfigure} 控制，从而支持在前端
 * 运行时开关飞书通道而不重启应用。
 * </p>
 * <p>
 * 依赖注入而非显式注册（对齐项目「InfrastructureAutoConfiguration 仅保留 CorsWebFilter，其余走注解注入」的约定）。
 * </p>
 */
@Configuration
public class LarkTransportConfiguration {

	/**
	 * 飞书绑定存储：持久化到 ~/.yuemoagent/lark-bindings.json（复用 ObjectMapper）。改为真实存储时替换此 Bean。
	 */
	@Bean
	public LarkBindingStore larkBindingStore(ObjectMapper objectMapper) {
		return new LarkBindingStoreJson(objectMapper);
	}

	/**
	 * 飞书传输适配器真实实现（基于官方 {@code oapi-sdk}：WebSocket 长连接事件订阅 + CardKit 卡片实体流式回复）。
	 * <p>
	 * 凭据与开关取自运行期 {@link LarkConfigStore}（settings.json 的 {@code lark} 段），故前端可运行时改配置后 经
	 * {@code LarkChannelService.start/reconfigure} 重建连接，无需重启应用。
	 * </p>
	 */
	@Bean
	public LarkTransport larkTransport(LarkConfigStore larkConfigStore, ObjectMapper objectMapper) {
		return new FeishuTransport(larkConfigStore, objectMapper);
	}

	/**
	 * 飞书应用凭证校验器：供前端「先验证后开启」语义使用（POST /api/config/lark/verify）。
	 * <p>
	 * 独立于 transport 装配——校验只换 token 不建连接，始终可用（不依赖 {@code lark.enabled}），
	 * 让用户在开启接入前就能先验证凭证是否正确。
	 * </p>
	 */
	@Bean
	public LarkCredentialVerifier larkCredentialVerifier(ObjectMapper objectMapper) {
		return new FeishuCredentialVerifier(objectMapper);
	}

}