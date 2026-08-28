package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import org.springframework.stereotype.Component;

/**
 * 代码风格段拼装器（CODE_STYLE）。
 * <p>
 * 全场景产出（主/子 Agent 均生效）。从 classpath 资源 {@code prompts/code-style.md} 加载代码风格规范
 * （简洁优先、不加未要求功能、修改精准等），启动时一次性加载缓存。
 * </p>
 * <p>
 * 排在 {@link SectionOrders#CODE_STYLE}（紧随 SESSION 之后），承接"会话规范"细化到代码风格层面，
 * 顺序上先讲规范再讲风格，避免风格细节脱离规范上下文。
 * </p>
 */
@Component
public class CodeStyleSectionProvider extends AbstractClasspathPromptSectionProvider {

	public CodeStyleSectionProvider() {
		super(SystemSectionKey.CODE_STYLE, "prompts/code-style.md");
	}

}
