package com.yuemo.ai.chat.domain.enums;

/**
 * SYSTEM 通道提示词段落标识枚举。
 *
 * <p>
 * 承载归 {@link PromptChannel#SYSTEM} 的稳定/配置段（Agent 身份、安全红线、会话规范、工具策略等）， 各段按整百 {@code order}
 * 独立编排（预留插入间隙），Assembler 按 {@link #order()} 升序遍历产出段落并合并为单条 system 消息。本枚举常量名（如
 * {@code AGENT_PROMPT}）与拆分前一致，前端展示 key 不受影响。
 * </p>
 *
 * <p>
 * 通道归属由枚举类型物理决定：本枚举恒为 SYSTEM，无需额外的 Provider 通道声明。
 * </p>
 */
public enum SystemSectionKey implements SectionKey {

	/** Agent 自带 systemPrompt（数值最小，最优先；含身份声明与行为规范） */
	AGENT_PROMPT("agent_prompt", "Agent 专属提示词", 100),

	/** 安全红线（紧随 AGENT_PROMPT，确保安全优先于用户规则） */
	SAFETY("safety", "安全红线", 200),

	/** 会话行为规范 */
	SESSION("session", "会话规范", 300),

	/** 代码风格 */
	CODE_STYLE("code_style", "代码风格", 400),

	/** 任务执行 */
	TASK_EXECUTION("task_execution", "任务执行", 500),

	/** 工具策略 */
	TOOL_POLICY("tool_policy", "工具策略", 600),

	/** 隐藏工具（隐藏工具模式开启时由 HiddenToolsSectionProvider 产出，列出延迟工具清单与两步调用工作流） */
	HIDDEN_TOOLS("hidden_tools", "隐藏工具", 700),

	/** 输出格式约定（如代码引用 file_path:line_number 格式） */
	OUTPUT_FORMAT("output_format", "输出格式约定", 800),

	/** MCP server instructions（注入已连接 MCP server 的 instructions 引导 LLM 使用其工具与资源） */
	MCP_INSTRUCTIONS("mcp_instructions", "MCP server 指引", 900);

	private final String code;

	private final String desc;

	private final int order;

	SystemSectionKey(String code, String desc, int order) {
		this.code = code;
		this.desc = desc;
		this.order = order;
	}

	@Override
	public String code() {
		return code;
	}

	@Override
	public String desc() {
		return desc;
	}

	@Override
	public int order() {
		return order;
	}

}