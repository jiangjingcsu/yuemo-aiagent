package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import org.springframework.stereotype.Component;

/**
 * 安全合规段拼装器（SAFETY）。
 * <p>
 * 全场景产出（主/子 Agent 均生效）。从 classpath 资源 {@code prompts/safety.md} 加载安全合规红线规则， 启动时一次性加载缓存。
 * </p>
 * <p>
 * 排在 {@link SectionOrders#SAFETY}（紧随 AGENT_PROMPT 身份声明之后），确保安全红线优先于用户自定义规则。
 * </p>
 */
@Component
public class SafetySectionProvider extends AbstractClasspathPromptSectionProvider {

	public SafetySectionProvider() {
		super(SystemSectionKey.SAFETY, "prompts/safety.md");
	}

}
