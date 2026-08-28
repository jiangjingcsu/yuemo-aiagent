package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 输出格式约定段拼装器（OUTPUT_FORMAT）。
 * <p>
 * 全场景产出（主 Agent 与子 Agent 均生效）。从 classpath 资源 {@code prompts/output-format.md} 加载
 * 输出格式约定文本（如代码引用使用 {@code file_path:line_number} 格式），启动时一次性加载缓存。
 * </p>
 * <p>
 * 排在 SKILLS（500）之后、ENVIRONMENT（600）之前（{@link SectionOrders#OUTPUT_FORMAT}）。输出格式约定
 * 跨会话稳定，参与 prefix caching；放在环境段前避免 cwd/日期变化连累缓存失效。
 * </p>
 * <p>
 * ponytail: 直接在构造函数用 {@link ClassPathResource} 加载，不新增 domain 端口——输出格式是固定
 * classpath 资源，未来不太可能从其他来源加载，无需过度抽象（对齐 {@link EnvironmentSectionProvider} 的做法）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["构造 OutputFormatSectionProvider"] --> B["读 classpath output-format.md"]
 *     B --> C{"读取成功且非空?"}
 *     C -- 是 --> D["strip 后缓存"]
 *     C -- 否 --> E["抛 IllegalStateException(fail-fast)"]
 *     F["provide(ctx)"] --> G["包装为 SystemPromptSection(OUTPUT_FORMAT)"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class OutputFormatSectionProvider implements PromptSectionProvider {

	/** 输出格式约定 classpath 资源路径 */
	private static final String OUTPUT_FORMAT_RESOURCE = "prompts/output-format.md";

	/** 段落 markdown 顶级标题（标题后空一行，对齐 PromptSectionProvider 格式规范） */
	private static final String OUTPUT_FORMAT_HEADER = "# 输出格式约定\n\n";

	private final String outputFormat;

	public OutputFormatSectionProvider() {
		this.outputFormat = loadOutputFormatResource();
		log.info("[OUTPUT_FORMAT] 输出格式约定已加载，长度 {} 字符", outputFormat.length());
	}

	@Override
	public SectionKey sectionKey() {
		return SystemSectionKey.OUTPUT_FORMAT;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		return List.of(new PromptSection(SystemSectionKey.OUTPUT_FORMAT, OUTPUT_FORMAT_HEADER + outputFormat));
	}

	/**
	 * 读取 classpath 输出格式约定资源并 strip 末尾空白。
	 * <p>
	 * 资源为打包在 jar 内的固定资源，正常必然存在；缺失或为空视为打包错误， fail-fast 抛 {@link IllegalStateException}
	 * 让启动失败暴露问题，而非静默降级为空约定。
	 * </p>
	 * @return 输出格式约定文本（已 strip）
	 */
	private String loadOutputFormatResource() {
		try {
			byte[] bytes = new ClassPathResource(OUTPUT_FORMAT_RESOURCE).getContentAsByteArray();
			String content = new String(bytes, StandardCharsets.UTF_8).strip();
			if (content.isBlank()) {
				throw new IllegalStateException("输出格式约定资源为空: " + OUTPUT_FORMAT_RESOURCE);
			}
			return content;
		}
		catch (IOException e) {
			throw new IllegalStateException("加载输出格式约定资源失败: " + OUTPUT_FORMAT_RESOURCE, e);
		}
	}

}
