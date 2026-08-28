package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import org.springframework.stereotype.Component;

/**
 * 工具使用策略段拼装器（TOOL_POLICY）。
 * <p>
 * 全场景产出（主/子 Agent 均生效）。从 classpath 资源 {@code prompts/tool-policy.md} 加载工具使用策略
 * （调用优先级、并行调用、子 Agent 委派强制规则、用户交互类工具、关键禁忌），启动时一次性加载缓存。
 * </p>
 * <p>
 * 排在 {@link SectionOrders#TOOL_POLICY}（紧随 TASK_EXECUTION 之后、YUEMO_MD 之前），作为行为规范段的
 * 收尾，紧接项目规则段——先立行为规范，再叠加项目级规则，顺序上保证通用策略不被项目规则覆盖。
 * </p>
 */
@Component
public class ToolPolicySectionProvider extends AbstractClasspathPromptSectionProvider {

	public ToolPolicySectionProvider() {
		super(SystemSectionKey.TOOL_POLICY, "prompts/tool-policy.md");
	}

}
