package com.yuemo.ai.chat.domain.enums;

import java.util.function.Supplier;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.askuser.AskUserQuestionToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.bash.BashToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.fileedit.FileEditToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.fileread.FileReadToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.filewrite.FileWriteToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.glob.GlobToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.grep.GrepToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.invokeagent.InvokeAgentToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.planenter.PlanEnterToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.exitplanmode.ExitPlanModeToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.executeextratool.ExecuteExtraToolToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.powershell.PowerShellToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.reportfindings.ReportFindingsToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.searchextratools.SearchExtraToolsToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.searchtools.SearchToolsToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.skill.SkillToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.todoread.TodoReadToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.todowrite.TodoWriteToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.webfetch.WebFetchToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.websearch.WebSearchToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowToolPolicy;

/**
 * 工具类型枚举（聚合根的身份标识与路由键，工具名单一来源 + DDD 架构工具的注册清单）。
 * <p>
 * 每个枚举值是工具聚合根的<b>唯一身份</b>，同时承担四个职责：
 * </p>
 * <ul>
 * <li>身份标识：替代旧的 {@code ToolId}，作为 {@code Tool} 聚合根的 id</li>
 * <li>路由键：{@code ToolExecutor} 按 {@link ToolType} 枚举常量路由（{@code supportType()} 返回值）</li>
 * <li>工具名来源：{@link #toolName()} 返回的字符串与 LLM 工具定义名、Agent frontmatter 一致，<b>替代旧
 * {@code ToolNames} 常量类</b></li>
 * <li><b>Policy 工厂宿主</b>：已 DDD 化的工具持有决策策略的创建函数，{@code Tool} 聚合根构造时调用
 * {@code policyFactory.get()} 注入 Policy，消除独立 Registry/Configuration</li>
 * </ul>
 *
 * <p>
 * <b>工具名单一来源</b>：本枚举取代旧 {@code ToolNames} 常量类，所有工具名直接以字符串字面量声明于此， 由 {@code Tool} 聚合根
 * ({@code Tool.toolName()} 委托本枚举) 与 {@code DomainToolCallbackAdapter}
 * ({@code getToolDefinition().name()}) 共享访问。
 * </p>
 *
 * <p>
 * <b>Policy 工厂用 Supplier 延迟创建</b>：枚举初始化时不立即 new Policy，避免初始化循环（{@code ToolExecutor} 实现类的
 * {@code supportType()} 返回 {@link ToolType} 枚举常量，若枚举初始化时立即 new Policy 会触发 「枚举未初始化完」的循环）。
 * {@code Tool.create} 时才调 {@code policyFactory.get()}，此时 ToolType 已完全初始化。
 * </p>
 *
 * <p>
 * <b>非标准 code+desc 枚举</b>：本枚举的标识是 {@code toolName}（PascalCase 字符串，对齐 LLM 工具定义名）， 不是全小写下划线
 * code。因工具名需与 LLM 可见的工具定义名一致，保持 PascalCase。
 * </p>
 *
 * <p>
 * <b>DDD 化现状</b>：所有 Java 实现的工具均已 DDD 化（{@code policyFactory != null}），由
 * {@code FileBasedToolRepository} 加载为 DDD 聚合根 + {@code DomainToolCallbackAdapter}；
 * {@code SCHEDULE_WAKEUP} 为占位（无 Java 实现类，仅用于工具名常量与 Agent frontmatter
 * 引用），{@code policyFactory = null}。 通过 {@link #isDddEnabled()}
 * 区分，{@code FileBasedToolRepository.init()} 跳过占位工具。
 * </p>
 *
 * <p>
 * <b>扩展规则</b>：新增 DDD 化工具<b>只需改此一处</b>（追加枚举值 + policyFactory），无需额外 @Bean 注册或 Registry 配置。
 * </p>
 */
public enum ToolType {

	/** 文件读取工具（Read）—— 已 DDD 化 */
	FILE_READ("Read", ToolCategory.READ_ONLY, FileReadToolPolicy::new, true),

	/** 文件写入工具（Write，覆盖写）—— 已 DDD 化 */
	FILE_WRITE("Write", ToolCategory.MUTATE_FILE, FileWriteToolPolicy::new, true),

	/** 文件精确替换工具（Edit）—— 已 DDD 化 */
	FILE_EDIT("Edit", ToolCategory.MUTATE_FILE, FileEditToolPolicy::new, true),

	/** Glob 文件查找工具 —— 已 DDD 化 */
	GLOB("Glob", ToolCategory.READ_ONLY, GlobToolPolicy::new, true),

	/** Grep 内容搜索工具 —— 已 DDD 化 */
	GREP("Grep", ToolCategory.READ_ONLY, GrepToolPolicy::new, true),

	/** Bash 命令执行工具 —— 已 DDD 化 */
	BASH("Bash", ToolCategory.EXECUTE, BashToolPolicy::new, true),

	/** PowerShell 命令执行工具（Windows 原生）—— 已 DDD 化 */
	POWER_SHELL("PowerShell", ToolCategory.EXECUTE, PowerShellToolPolicy::new, true),

	/** Agent 调度工具（对齐 Claude Code Task 协议）—— 已 DDD 化 */
	INVOKE_AGENT("Agent", ToolCategory.READ_ONLY, InvokeAgentToolPolicy::new, true),

	/** Skill 工具 —— 已 DDD 化 */
	SKILL("Skill", ToolCategory.EXECUTE, SkillToolPolicy::new, true),

	/** TodoWrite 任务清单工具 -- 已 DDD 化 */
	TODO_WRITE("TodoWrite", ToolCategory.READ_ONLY, TodoWriteToolPolicy::new, true),

	/** TodoRead 任务清单读取工具 -- 已 DDD 化（压缩后 LLM 恢复任务状态认知） */
	TODO_READ("TodoRead", ToolCategory.READ_ONLY, TodoReadToolPolicy::new, true),

	/** AskUserQuestion 向用户提问工具 —— 已 DDD 化 */
	ASK_USER_QUESTION("AskUserQuestion", ToolCategory.READ_ONLY, AskUserQuestionToolPolicy::new, true),

	/** Plan Enter 工具（进入 plan 模式）—— 已 DDD 化 */
	PLAN_ENTER("PlanEnter", ToolCategory.READ_ONLY, PlanEnterToolPolicy::new, true),

	/** ExitPlanMode 工具（退出 plan 模式）-- 已 DDD 化 */
	EXIT_PLAN_MODE("ExitPlanMode", ToolCategory.READ_ONLY, ExitPlanModeToolPolicy::new, true),

	/** ReportFindings 代码审查结果上报工具 —— 已 DDD 化 */
	REPORT_FINDINGS("ReportFindings", ToolCategory.READ_ONLY, ReportFindingsToolPolicy::new, false),

	/**
	 * ScheduleWakeup 循环调度唤醒工具 —— 无 Java 实现类，仅占位（{@code /loop} 模式由系统调度，LLM 工具定义文件已存在）。
	 * <p>
	 * ponytail: 该工具为占位（{@code policyFactory == null}），{@code YuemoToolRegistryImpl}
	 * 不会注册它为 {@code ToolCallback}， 仅用于工具名常量与 Agent frontmatter 引用。
	 * </p>
	 */
	SCHEDULE_WAKEUP("ScheduleWakeup", ToolCategory.READ_ONLY, null, true),

	/** Workflow 工作流编排工具 —— 已 DDD 化 */
	WORKFLOW("Workflow", ToolCategory.READ_ONLY, WorkflowToolPolicy::new, false),

	/** WebSearch 网络搜索工具 —— 已 DDD 化 */
	WEB_SEARCH("WebSearch", ToolCategory.NETWORK, WebSearchToolPolicy::new, false),

	/** WebFetch 网页抓取工具 —— 已 DDD 化 */
	WEB_FETCH("WebFetch", ToolCategory.NETWORK, WebFetchToolPolicy::new, false),

	/**
	 * SearchExtraTools 查找额外工具 —— 已 DDD 化（对齐 claude-code 隐藏工具两步工作流第一步）。
	 * <p>
	 * 隐藏工具功能开启时固定注入（coreTool=true）：LLM 经「SearchExtraTools 发现 → ExecuteExtraTool 执行」
	 * 两步调用隐藏工具。负责校验工具名存在并返回发现结果提示（不发 schema）。
	 * </p>
	 */
	SEARCH_EXTRA_TOOLS("SearchExtraTools", ToolCategory.READ_ONLY, SearchExtraToolsToolPolicy::new, true),

	/**
	 * ExecuteExtraTool 执行额外工具 —— 已 DDD 化（对齐 claude-code 隐藏工具两步工作流第二步）。
	 * <p>
	 * 隐藏工具功能开启时固定注入（coreTool=true）：作为「协议层桥梁」，LLM 在其中传 {@code toolName + params}，内部委托目标工具
	 * callback 执行，绕过「未声明工具不能调用」的协议限制。
	 * </p>
	 */
	EXECUTE_EXTRA_TOOL("ExecuteExtraTool", ToolCategory.EXECUTE, ExecuteExtraToolToolPolicy::new, true),

	/**
	 * SearchTools 动态装载工具 —— 已 DDD 化（搜索模式专用）。
	 * <p>
	 * 搜索模式（{@code ToolMode.SEARCH}）启用时固定注入（coreTool=true）：LLM 用 SearchTools 发现工具后，
	 * 找到的工具被动态加入 tools 数组，后续由 LLM 直接调用（无需 ExecuteExtraTool 中转）。 与 SearchExtraTools 的差异：
	 * SearchExtraTools 只返回发现结果文本（配合 ExecuteExtraTool 中转执行）， 而 SearchTools 会把发现的工具动态装载进
	 * tools 数组。
	 * </p>
	 */
	SEARCH_TOOLS("SearchTools", ToolCategory.READ_ONLY, SearchToolsToolPolicy::new, true),

	/**
	 * RecallMemory 召回记忆 —— 记忆模块唯一 LLM 工具。
	 * <p>
	 * 记忆的写入/删除/列表已收敛为系统自动管理（后台提取/反思/巩固协调器 + REST 手动管理）， 不再暴露给主对话 LLM （对齐
	 * ChatGPT/Mem0/opencode 的「系统自动管理记忆」流派，规避记忆操作工具的注意力税与 写路径冗余）；仅保留按需检索工具供 Agent
	 * 主动深查（mid-turn 新写记忆也仅工具路径可见，补 per-turn 快照冻结的缺口）。
	 * </p>
	 */
	RECALL_MEMORY("RecallMemory", ToolCategory.READ_ONLY,
			com.yuemo.ai.chat.domain.model.capability.tool.memory.RecallMemoryToolPolicy::new, true);

	private final String toolName;

	private final ToolCategory category;

	/** Policy 工厂（nullable：null 表示该工具为占位，无 Java 实现类） */
	private final Supplier<ToolPolicy<?, ?>> policyFactory;

	/**
	 * 是否为核心工具（永不隐藏，固定注入 tools 数组）。
	 * <p>
	 * coreTool=true 的工具始终在 fixedTools 中；coreTool=false 的工具在隐藏工具功能开启时 不进 fixedTools，需经
	 * SearchExtraTools + ExecuteExtraTool 两步调用。新增工具默认 coreTool=false， 必须显式标记为 true 才不隐藏。
	 * </p>
	 */
	private final boolean coreTool;

	ToolType(String toolName, ToolCategory category, Supplier<ToolPolicy<?, ?>> policyFactory, boolean coreTool) {
		this.toolName = toolName;
		this.category = category;
		this.policyFactory = policyFactory;
		this.coreTool = coreTool;
	}

	/**
	 * 工具名（PascalCase，对齐 LLM 工具定义名）。
	 * <p>
	 * 供日志、事件上报、LLM 工具定义 name 字段使用。DDD 架构内路由优先用本枚举常量（{@code this}）， 仅在需要字符串的场景（如日志、JSON
	 * 序列化）调用本方法。
	 * </p>
	 * <p>
	 * 本方法是工具名的<b>唯一来源</b>，所有代码应通过 {@code ToolType.XXX.toolName()} 访问，不再引用已删除的
	 * {@code ToolNames} 常量类（工具名现统一由本枚举管理）。
	 * </p>
	 * @return 工具名
	 */
	public String toolName() {
		return toolName;
	}

	/**
	 * 工具的危险类别（用于权限评估）。
	 * @return 危险类别
	 */
	public ToolCategory category() {
		return category;
	}

	/**
	 * 工具决策策略工厂（延迟创建，供 {@code Tool} 聚合根构造时注入 Policy）。
	 * <p>
	 * 返回 {@code Supplier<ToolPolicy<?, ?>>} 而非 {@code ToolPolicy} 实例，规避枚举初始化循环：
	 * {@code ToolExecutor} 实现类的 {@code supportType()} 返回 {@link ToolType} 枚举常量，若枚举初始化时立即
	 * new Policy 会触发「枚举未初始化完」的循环。Supplier 延迟到 {@code Tool.create} 时才执行 {@code get()}，
	 * 此时枚举已就绪。
	 * </p>
	 * <p>
	 * Policy 实现类为无状态策略，{@code get()} 每次返回新实例无副作用；{@code Tool} 聚合根为单例， 构造时调一次
	 * {@code get()} 缓存到 final 字段，无需额外单例化。
	 * </p>
	 * @return Policy 创建工厂
	 * @throws IllegalStateException 该工具为占位（{@code policyFactory == null}）时抛出
	 */
	public Supplier<ToolPolicy<?, ?>> policyFactory() {
		if (policyFactory == null) {
			throw new IllegalStateException(
					"工具 " + toolName + " 为占位工具，无 policyFactory（请通过 ToolType.isDddEnabled() 预判）");
		}
		return policyFactory;
	}

	/**
	 * 判断该工具是否已迁移到 DDD 架构。
	 * <p>
	 * 已 DDD 化的工具（{@code policyFactory != null}）由 {@code FileBasedToolRepository} 加载为聚合根 +
	 * {@code DomainToolCallbackAdapter}；占位工具（{@code policyFactory == null}，如
	 * {@code SCHEDULE_WAKEUP}） 无 Java 实现类，仅用于工具名常量与 Agent frontmatter 引用。
	 * </p>
	 * @return true 表示已 DDD 化，可调 {@link #policyFactory()}；false 表示为占位工具
	 */
	public boolean isDddEnabled() {
		return policyFactory != null;
	}

	/**
	 * 是否为核心工具（永不隐藏，固定注入 tools 数组）。
	 * <p>
	 * coreTool=true 的工具始终在 fixedTools 中；coreTool=false 的工具在隐藏工具功能开启时 不进 fixedTools，需经
	 * SearchExtraTools + ExecuteExtraTool 两步调用。新增工具默认 coreTool=false， 必须显式标记为 true 才不隐藏。
	 * </p>
	 * @return true 表示核心工具，永不隐藏
	 */
	public boolean coreTool() {
		return coreTool;
	}

	/**
	 * 按工具名查找枚举值。
	 * @param toolName 工具名（如 "Read"，与枚举声明的字符串一致）
	 * @return 对应的 ToolType
	 * @throws IllegalArgumentException 未注册的工具名
	 */
	public static ToolType fromToolName(String toolName) {
		for (ToolType t : values()) {
			if (t.toolName.equals(toolName)) {
				return t;
			}
		}
		throw new IllegalArgumentException("未注册的工具类型: " + toolName);
	}

}
