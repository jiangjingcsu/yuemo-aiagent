package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import org.springframework.stereotype.Component;

/**
 * 会话规范段拼装器（SESSION）。
 * <p>
 * 全场景产出（主/子 Agent 均生效）。从 classpath 资源 {@code prompts/session.md} 加载会话行为规范 （修改前先
 * Read、匹配现有风格、遵守项目规范文件等），启动时一次性加载缓存。
 * </p>
 * <p>
 * 排在 {@link SectionOrders#SESSION}（紧随 SAFETY 之后、CODE_STYLE 之前），作为会话行为规范的开端，
 * 确保规范优先于具体风格细节。
 * </p>
 */
@Component
public class SessionSectionProvider extends AbstractClasspathPromptSectionProvider {

	public SessionSectionProvider() {
		super(SystemSectionKey.SESSION, "prompts/session.md");
	}

}
