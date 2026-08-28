package com.yuemo.ai.chat;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Spring AI 聊天项目启动类。
 * <p>
 * 包扫描范围：com.yuemo.ai.chat 及其子包（覆盖 domain/application/infrastructure/interface 所有模块）。
 * </p>
 * <p>
 * 不依赖 Spring AI 的自动配置：ChatModel 由
 * {@link com.yuemo.ai.chat.infrastructure.ai.chat.ChatClientRegistry} 根据
 * {@code ~/.yuemoagent/settings.json} 手动组装，避免强制要求 {@code spring.ai.openai.api-key}
 * 等配置项导致启动失败（漏配置时仅在调用时抛业务异常）。
 * </p>
 * <p>
 * <b>配置生效策略</b>：业务配置（chat/tools/mcp）由
 * {@link com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder} 在启动时通过
 * {@link org.springframework.boot.context.properties.bind.Binder Binder} 从
 * {@link org.springframework.core.env.Environment} 绑定 yml 默认值，运行时合并 settings.json
 * 覆盖项得到生效快照，PATCH 立即生效并发布段级 副作用事件（如
 * {@link com.yuemo.ai.chat.domain.model.configuration.CompatibilityChangedEvent}）通知消费者。
 * 不再使用 {@code @ConfigurationProperties} 自动注册（record 不可变，不支持运行时刷新）。
 * </p>
 * <p>
 * <b>全局目录初始化</b>：{@code ~/.yuemoagent} 由
 * {@link com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout} 类加载时自动 ensure（见
 * {@code resolveAndEnsureBaseDir}），无需 main 主动调用；各子目录 (agents/rules/skills 等)
 * 为用户手动维护的配置目录, 各 Loader 读盘时若不存在则打印日志并返回空列表,不主动创建。项目级目录 {@code <cwd>/.yuemoagent/*} 同理由各
 * Loader 的 {@code loadProject(cwd)} 自管。
 * </p>
 * <p>
 * <b>定时任务</b>：{@link EnableScheduling} 启用 Spring 调度，供 {@code SessionInactiveCleanupTask}
 * 等定时清理任务使用。
 * </p>
 */
@SpringBootApplication
@EnableScheduling
public class ChatApplication {

	public static void main(String[] args) {
		SpringApplication.run(ChatApplication.class, args);
	}

}
