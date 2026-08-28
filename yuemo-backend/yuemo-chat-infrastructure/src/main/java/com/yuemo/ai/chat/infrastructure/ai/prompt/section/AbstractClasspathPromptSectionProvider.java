package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;

import org.springframework.core.io.ClassPathResource;

/**
 * classpath 资源型系统提示词段落提供者抽象基类。
 * <p>
 * 封装 classpath 资源加载 + 缓存 + 包装为 {@link SystemPromptSection} 的通用逻辑，消除
 * SafetySectionProvider/SessionSectionProvider 等 classpath 资源型 Provider 的重复代码。
 * </p>
 * <p>
 * 子类只需声明 {@code @Component} 注解，构造函数调用
 * {@code super(SectionKey.XXX, "prompts/xxx.md")} 即可，无需再写资源加载样板代码。 段落顺序由
 * {@code SectionOrders} 集中管理，Assembler 按 {@code SectionOrders} 数值排序后遍历调用，子类无需
 * {@code @Order} 注解。
 * </p>
 * <p>
 * <b>fail-fast 策略</b>：资源不存在或为空时抛 {@link IllegalStateException}，让启动失败暴露打包错误，
 * 而非静默降级为空段落（对齐 {@link OutputFormatSectionProvider} 的既有策略）。
 * </p>
 * <p>
 * <b>全场景产出</b>：{@link #provide(SystemPromptContext)} 直接返回缓存的段落，不依据上下文做场景裁剪；
 * 需要场景裁剪的 Provider 不应继承本类。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["子类构造函数 super(sectionKey, resourcePath)"] --> B["ClassPathResource 加载"]
 *     B --> C["UTF-8 解码 + strip"]
 *     C --> D{"内容为空?"}
 *     D -- 是 --> E["抛 IllegalStateException(fail-fast)"]
 *     D -- 否 --> F["缓存为 content 字段"]
 *     G["provide(ctx)"] --> H["返回 List.of(PromptSection(sectionKey, content, channel))"]
 * ```
 * @formatter:on
 */
public abstract class AbstractClasspathPromptSectionProvider implements PromptSectionProvider {

	/** 段落标识 */
	private final SectionKey sectionKey;

	/** 已加载并 strip 的资源文本（构造时一次性加载，运行时只读） */
	private final String content;

	/**
	 * 构造时加载 classpath 资源并缓存。
	 * @param sectionKey 段落标识（SYSTEM/USER 双枚举实现之一，通道由 key 推导）
	 * @param resourcePath classpath 资源路径（如 {@code "prompts/safety.md"}）
	 */
	protected AbstractClasspathPromptSectionProvider(SectionKey sectionKey, String resourcePath) {
		this.sectionKey = sectionKey;
		this.content = loadResource(resourcePath);
	}

	@Override
	public SectionKey sectionKey() {
		return sectionKey;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		return List.of(new PromptSection(sectionKey, content));
	}

	/**
	 * 读取 classpath 资源并 strip 末尾空白。
	 * <p>
	 * 资源为打包在 jar 内的固定资源，正常必然存在；缺失或为空视为打包错误， fail-fast 抛 {@link IllegalStateException}
	 * 让启动失败暴露问题，而非静默降级为空段落。
	 * </p>
	 * @param resourcePath classpath 资源路径
	 * @return 已 strip 的资源文本
	 */
	private static String loadResource(String resourcePath) {
		try {
			byte[] bytes = new ClassPathResource(resourcePath).getContentAsByteArray();
			String text = new String(bytes, StandardCharsets.UTF_8).strip();
			if (text.isBlank()) {
				throw new IllegalStateException("classpath 资源内容为空: " + resourcePath);
			}
			return text;
		}
		catch (IOException e) {
			throw new IllegalStateException("加载 classpath 资源失败: " + resourcePath, e);
		}
	}

}
