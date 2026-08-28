package com.yuemo.ai.chat.domain.model.chatcontext;

import java.util.List;

/**
 * agent/model 切换上下文 -- 由 {@code ChatContextAssembler.reloadForSwitch} 产出， 供
 * {@code SessionRuntime.onAgentOrModelSwitch} 调用 {@link ChatContext#onAgentOrModelSwitch}
 * 更新非事件流组件。
 * <p>
 * <b>角色定位</b>：值对象，仅携带切换后新的 sections/toolWhitelist/runtime 三字段。不涉及 messages（messages 由事件流
 * 维护，切换不影响 LLM 视图消息历史）。
 * </p>
 * <p>
 * 使用场景：
 * </p>
 * <ul>
 * <li>用户在 UI 切换 agent（如从 default 切到 plan-execute agent）-- sections/toolWhitelist
 * 变化，runtime 中 agent 字段变化</li>
 * <li>用户在 UI 切换 model（如从 gpt-4 切到 claude）-- runtime 中 modelSelector 变化，
 * sections/toolWhitelist 不变</li>
 * </ul>
 *
 * @param sections 新 SYSTEM 通道提示词分段列表（不可变）
 * @param toolWhitelist 新工具白名单
 * @param runtime 新运行时元数据
 */
public record AgentOrModelSwitchContext(List<PromptSection> sections, ToolWhitelist toolWhitelist,
		RequestRuntime runtime) {

	public AgentOrModelSwitchContext {
		if (sections == null) {
			sections = List.of();
		}
		else {
			sections = List.copyOf(sections);
		}
		if (toolWhitelist == null) {
			throw new IllegalArgumentException("工具白名单不能为空");
		}
		if (runtime == null) {
			throw new IllegalArgumentException("运行时元数据不能为空");
		}
	}

}
