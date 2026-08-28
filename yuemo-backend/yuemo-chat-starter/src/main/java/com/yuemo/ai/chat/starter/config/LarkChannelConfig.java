package com.yuemo.ai.chat.starter.config;

import com.yuemo.ai.chat.application.channel.LarkChannelService;
import com.yuemo.ai.chat.application.service.PermissionApplicationService;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.application.service.WorkspaceApplicationService;
import com.yuemo.ai.chat.domain.port.channel.LarkBindingStore;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.domain.port.channel.LarkTransport;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 飞书通道装配（组合根：把 infra 端口 + 应用服务 + 配置端口拼装成 {@link LarkChannelService}）。
 *
 * <p>
 * <b>装配条件</b>：始终装配（不做 {@code lark.enabled} 条件过滤）。是否建立飞书连接由运行期
 * {@code LarkConfig.enabled} 决定（见 {@code LarkChannelService.start/reconfigure}），这样前端可运行时
 * 开关飞书通道而无需重启应用。不再用 {@code @Value} 注入 lark.\* —— 配置统一走
 * {@link LarkConfigStore}（settings.json 的 {@code lark} 段），由 {@code LarkConfigSettingsLoader} 供数。
 * </p>
 *
 * <p>
 * <b>生命周期</b>：通过 {@code initMethod="start"} / {@code destroyMethod="stop"} 绑定
 * {@link LarkChannelService#start()} / {@link LarkChannelService#stop()}，应用启动即评估并（启用时）建立飞书连接、
 * 关闭即释放（断线重连等传输层可靠性由 transport 实现自担）。
 * </p>
 *
 * <p>
 * <b>热生效</b>：{@code LarkConfigChangedListener} 监听 {@code LarkConfigChangedEvent}，调
 * {@link LarkChannelService#reconfigure()} 在运行时按新配置启停连接。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["LarkChannelService bean(initMethod=start)"] --> B["依赖 LarkTransport / LarkBindingStore(infra)"]
 *     A --> C["依赖 LarkConfigStore(infra, settings.json lark 段)"]
 *     A --> D["依赖 Session/WorkspaceApplicationService(app)"]
 *     E["LarkConfigChangedEvent"] --> F["LarkConfigChangedListener.reconfigure"]
 * ```
 * @formatter:on
 */
@Configuration
public class LarkChannelConfig {

	/**
	 * 装配飞书通道编排服务。
	 * @param transport 飞书传输端口（infra 提供；当前为占位实现，接入真实 SDK 时替换该 Bean）
	 * @param bindingStore 会话/项目映射存储端口（infra 提供，JSON 落盘）
	 * @param configStore 飞书配置存储端口（infra 提供，settings.json lark 段）
	 * @param workspaceService 工作区应用服务
	 * @param sessionService 会话应用服务
	 * @param permissionService 权限询问应用服务（权限按钮回调唤醒阻塞线程）
	 * @return 已接好生命周期（start/stop）的飞书通道服务
	 */
	@Bean(initMethod = "start", destroyMethod = "stop")
	public LarkChannelService larkChannelService(LarkTransport transport, LarkBindingStore bindingStore,
			LarkConfigStore configStore, WorkspaceApplicationService workspaceService,
			SessionApplicationService sessionService, PermissionApplicationService permissionService) {
		return new LarkChannelService(transport, bindingStore, configStore, workspaceService, sessionService,
				permissionService);
	}

}