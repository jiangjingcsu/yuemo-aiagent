package com.yuemo.ai.chat.domain.enums;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 上下文变更分区标记 —— ContextChangedSignal.changedSections 元素类型，标识 ChatContext 哪个分区发生了结构变化。
 *
 * <p>
 * 消费者：前端 ContextPanel。收到 ContextChangedSignal 后根据本标记决定拉取哪些分区的最新详情。 三个分区可组合（一次信号可携带多个标记），如
 * agent 切换会同时变更 SYSTEM + MESSAGES + TOOLS。
 * </p>
 *
 * <p>
 * <b>分区语义</b>：
 * </p>
 * <ul>
 * <li>{@link #SYSTEM}：系统提示词分段（ChatContext.systemSections）变化——agent 切换、规则文件变更等</li>
 * <li>{@link #MESSAGES}：历史消息列表（ChatContext.messages）变化——Prompted/ToolSuccess/ToolFailed/StepEnded/压缩完成等</li>
 * <li>{@link #TOOLS}：工具白名单（ChatContext.toolWhitelist）变化——agent 切换导致工具集变更</li>
 * </ul>
 *
 * <p>
 * <b>唯一性校验</b>：static 块在类加载时严格校验 code 唯一，重复立即抛 {@link IllegalStateException}（快速失败）。
 * </p>
 */
public enum ChangedSection {

	/** 系统提示词分区变化 */
	SYSTEM("system", "系统提示词"),

	/** 历史消息分区变化 */
	MESSAGES("messages", "历史消息"),

	/** 工具白名单分区变化 */
	TOOLS("tools", "工具白名单"),

	;

	private static final Map<String, ChangedSection> CODE_MAP;

	static {
		Map<String, ChangedSection> map = new HashMap<>();
		for (ChangedSection cs : values()) {
			ChangedSection existing = map.put(cs.code(), cs);
			if (existing != null) {
				throw new IllegalStateException("ChangedSection code 重复: '" + cs.code() + "' 同时被 " + existing.name()
						+ " 和 " + cs.name() + " 使用");
			}
		}
		CODE_MAP = Collections.unmodifiableMap(map);
	}

	private final String code;

	private final String desc;

	ChangedSection(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	@JsonCreator
	public static ChangedSection fromCode(String code) {
		ChangedSection cs = CODE_MAP.get(code);
		if (cs == null) {
			throw new IllegalArgumentException("未知的 ChangedSection 编码: " + code);
		}
		return cs;
	}

}
