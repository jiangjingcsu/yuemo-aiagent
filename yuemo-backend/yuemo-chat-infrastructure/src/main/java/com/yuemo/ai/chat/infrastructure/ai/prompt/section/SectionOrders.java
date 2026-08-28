package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;

/**
 * 系统提示词段落顺序集中配置（facade，委托到双枚举 {@link SystemSectionKey}/{@link UserSectionKey} 的 order）。
 * <p>
 * 实际排序数据已内聚到 {@link SystemSectionKey}/{@link UserSectionKey} 枚举的 {@code order} 字段，本类常量仅作为
 * 引用入口（供 javadoc {@code @link} 与代码引用，保持新旧引用兼容）。修改段落顺序时只需调整对应枚举常量的 order 参数。
 * </p>
 *
 * <p>
 * <b>当前顺序</b>（数值小排前；SYSTEM 与 USER 分属不同消息，各自按 order 升序）：
 * </p>
 * <p>
 * <b>SYSTEM 通道</b>（{@link SystemSectionKey}）：
 * </p>
 * <ol>
 * <li>{@link #AGENT_PROMPT}（100）- Agent 专属提示词，含身份声明与行为规范</li>
 * <li>{@link #SAFETY}（200）- 安全红线（紧随身份声明，优先于用户自定义规则）</li>
 * <li>{@link #SESSION}（300）- 会话行为规范</li>
 * <li>{@link #CODE_STYLE}（400）- 代码风格</li>
 * <li>{@link #TASK_EXECUTION}（500）- 任务执行</li>
 * <li>{@link #TOOL_POLICY}（600）- 工具策略</li>
 * <li>{@link #HIDDEN_TOOLS}（700）- 隐藏工具（由 HiddenToolsSectionProvider 产出）</li>
 * <li>{@link #OUTPUT_FORMAT}（800）- 输出格式约定</li>
 * <li>{@link #MCP_INSTRUCTIONS}（900）- MCP server instructions</li>
 * </ol>
 * <p>
 * <b>USER 通道</b>（{@link UserSectionKey}，合并为一条 user 消息，置于 system 之后、对话历史之前）：
 * </p>
 * <ol>
 * <li>{@link #AGENTS}（100）- 可作子 Agent 的列表（运行中可 reload，置于 user 消息最前）</li>
 * <li>{@link #RULES}（200）- 项目规则文件</li>
 * <li>{@link #YUEMO_MD}（300）- Yuemo.md 项目根指令</li>
 * <li>{@link #SKILLS}（400）- 可用 Skill 列表</li>
 * <li>{@link #MEMORY}（450）- 记忆使用说明（稳定段，记忆内容变动不影响本段缓存）</li>
 * <li>{@link #MEMORY_INDEX}（460）- 记忆索引（全量 ACTIVE 记忆，按创建时间升序，稳定注入）</li>
 * <li>{@link #ENVIRONMENT}（500）- 环境信息（cwd/时间/git 分支）</li>
 * <li>{@link #COMPACTION_NOTE}（600）- 压缩后注入的历史摘要说明</li>
 * </ol>
 */
public final class SectionOrders {

	/** Agent 专属提示词（数值最小，最优先；含身份声明与行为规范） */
	public static final int AGENT_PROMPT = SystemSectionKey.AGENT_PROMPT.order();

	/** 安全红线（紧随 AGENT_PROMPT 身份声明之后，确保安全红线优先于用户自定义规则） */
	public static final int SAFETY = SystemSectionKey.SAFETY.order();

	/** 会话行为规范（紧随 SAFETY 之后、CODE_STYLE 之前，作为会话行为准则的开端） */
	public static final int SESSION = SystemSectionKey.SESSION.order();

	/** 代码风格（紧随 SESSION 之后，承接"会话规范"细化到代码风格层面） */
	public static final int CODE_STYLE = SystemSectionKey.CODE_STYLE.order();

	/** 任务执行（紧随 CODE_STYLE 之后，从"如何拆解任务"到"何时结束 turn"，涵盖执行与收尾） */
	public static final int TASK_EXECUTION = SystemSectionKey.TASK_EXECUTION.order();

	/** 工具策略（紧随 TASK_EXECUTION 之后，作为行为规范段的收尾） */
	public static final int TOOL_POLICY = SystemSectionKey.TOOL_POLICY.order();

	/** 隐藏工具（紧随 TOOL_POLICY 之后，由 HiddenToolsSectionProvider 产出） */
	public static final int HIDDEN_TOOLS = SystemSectionKey.HIDDEN_TOOLS.order();

	/** 可作子 Agent 的列表（USER 通道，order 最小，位于 user 消息最前） */
	public static final int AGENTS = UserSectionKey.AGENTS.order();

	/** 项目规则文件段落（USER 通道） */
	public static final int RULES = UserSectionKey.RULES.order();

	/** Yuemo.md 项目根指令段落（USER 通道） */
	public static final int YUEMO_MD = UserSectionKey.YUEMO_MD.order();

	/** 可用 Skill 列表 */
	public static final int SKILLS = UserSectionKey.SKILLS.order();

	/** 记忆使用说明（USER 通道，稳定段：记忆内容变动不影响本段缓存） */
	public static final int MEMORY = UserSectionKey.MEMORY.order();

	/** 记忆索引（USER 通道，全量 ACTIVE 记忆索引，按创建时间升序注入） */
	public static final int MEMORY_INDEX = UserSectionKey.MEMORY_INDEX.order();

	/** 输出格式约定（如代码引用 file_path:line_number 格式） */
	public static final int OUTPUT_FORMAT = SystemSectionKey.OUTPUT_FORMAT.order();

	/** 环境信息 cwd/时间/git 分支 */
	public static final int ENVIRONMENT = UserSectionKey.ENVIRONMENT.order();

	/** MCP server instructions（SYSTEM 通道收尾） */
	public static final int MCP_INSTRUCTIONS = SystemSectionKey.MCP_INSTRUCTIONS.order();

	/** 压缩后注入的历史摘要说明（USER 通道，order 最大，位于 user 消息最末） */
	public static final int COMPACTION_NOTE = UserSectionKey.COMPACTION_NOTE.order();

	private SectionOrders() {
		// 工具类，禁止实例化
	}

}
