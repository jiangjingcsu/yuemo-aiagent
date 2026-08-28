package com.yuemo.ai.chat.domain.model.chatcontext;

import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * 工具白名单值对象。
 * <p>
 * 描述一次 LLM 调用允许使用哪些工具。主 LLM 默认全部允许，子 Agent 按其 tools 配置构造白名单。
 * </p>
 *
 * @param allowedToolNames 允许使用的工具名集合
 */
public record ToolWhitelist(Set<String> allowedToolNames) {

	public ToolWhitelist {
		allowedToolNames = allowedToolNames == null ? Set.of() : Set.copyOf(allowedToolNames);
	}

	/** 全部禁用（纯对话场景） */
	public static ToolWhitelist none() {
		return new ToolWhitelist(Set.of());
	}

	/** 全部允许（主 LLM 默认） */
	public static ToolWhitelist all(Collection<String> allToolNames) {
		if (allToolNames == null) {
			throw new IllegalArgumentException("工具名集合不能为空");
		}
		return new ToolWhitelist(new HashSet<>(allToolNames.stream().filter(Objects::nonNull).toList()));
	}

	/** 从工具名列表构造白名单 */
	public static ToolWhitelist whitelist(Collection<String> tools) {
		return all(tools);
	}

	/** 是否允许指定工具 */
	public boolean allows(String toolName) {
		if (toolName == null) {
			return false;
		}
		return allowedToolNames.contains(toolName);
	}
}
