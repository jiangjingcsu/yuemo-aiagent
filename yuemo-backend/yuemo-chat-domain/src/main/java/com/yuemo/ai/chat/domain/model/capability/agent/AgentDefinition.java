package com.yuemo.ai.chat.domain.model.capability.agent;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.yuemo.ai.chat.domain.enums.AgentMode;
import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.configuration.PermissionRule;

/**
 * Agent 规格值对象（完整对齐 5.0 的 15 字段）。
 * <p>
 * 描述一个 Agent 的完整配置：标识、名称、描述、系统提示词、权限规则、最大步数、模式、隐藏标记、模型、温度、topP、变体、nativeRuntime、颜色、扩展选项。
 * 不可变，配置驱动生成，运行时无状态变化。业务规则集中在值对象内部（充血值对象）。
 * </p>
 * <p>
 * 与 5.0 的差异：model 字段为模型名字符串（运行时跨 provider 查找解析），而非 5.0 的 ModelRef。
 * </p>
 * <p>
 * 权限模型：使用 {@link PermissionRule} 列表替代 6.0 早期的 tools 白名单。工具白名单通过
 * {@link #isToolDisabled(String)} 反向过滤实现（对齐 5.0 设计）。
 * </p>
 *
 * <p>
 * 工具权限匹配流程（findLast + DENY + 整工具/内容级区分）：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TB
 *     A["canInvokeTool(toolName)"] --> B{toolName 为空?}
 *     B -->|是| F["返回 false"]
 *     B -->|否| C["isToolDisabled(toolName)"]
 *
 *     C --> D["反向遍历 permissions（从尾到头）"]
 *     D --> E{找到 matchesPermission 的 rule?}
 *     E -->|否| G["返回 false（默认不禁用）"]
 *     E -->|是| H{rule.effect == DENY 且 pattern 为整工具(*)?}
 *     H -->|是| I["返回 true（整体禁用，静态移除）"]
 *     H -->|否| G["返回 false（内容级 deny 交由运行时按 input 拦截）"]
 *
 *     C --> J{isToolDisabled?}
 *     J -->|true| K["返回 false（不允许调用）"]
 *     J -->|false| L["返回 true（允许调用）"]
 * ```
 * @formatter:on
 *
 * @param id Agent 唯一标识（来自文件名，如 "coder"）
 * @param name Agent 内部名称（作为注册 key，用于配置引用）
 * @param displayName UI 显示名称（可空，为空时前端回退显示 name）
 * @param avatar 头像 emoji（可空，为空时前端使用默认图标）
 * @param description 使用场景描述（给主 LLM 选择用）
 * @param systemPrompt Agent 专属提示词
 * @param permissions 权限规则列表（空列表表示仅用全局默认规则）
 * @param maxSteps 最大步数（防止无限循环）
 * @param mode Agent 模式（PRIMARY/SUBAGENT/ALL）
 * @param hidden 是否隐藏（隐藏 Agent 不出现在用户可见列表）
 * @param model 绑定的模型名（纯模型名，运行时跨 provider 查找；为 null 时继承主聊天模型）
 * @param temperature 温度参数（null 用模型默认）
 * @param topP top-p 参数（null 用模型默认）
 * @param variant 变体标识（预留，null）
 * @param nativeRuntime 是否使用 native runtime（预留，null）
 * @param color UI 颜色（hex 字符串，可空）
 * @param options 扩展选项（键值对，不可变）
 * @param scope 资源来源层级（EMBEDDED / GLOBAL / PROJECT），用于前端按层级分组显示与同名覆盖优先级判断
 * @param configSource 来源工具标识（兼容读取 .trae/.claude agents 时为 TRAE/CLAUDE_CODE，yuemo 自有为 YUEMO），
 * 用于同名覆盖裁决（builtin &lt; yuemo全局 &lt; 外部 &lt; yuemo项目级）与前端来源展示
 */
public record AgentDefinition(String id, String name, String displayName, String avatar, String description,
		String systemPrompt, List<PermissionRule> permissions, int maxSteps, AgentMode mode, boolean hidden,
		String model, Double temperature, Double topP, String variant, Boolean nativeRuntime, String color,
		Map<String, Object> options, ResourceScope scope, ConfigSource configSource) {

	public AgentDefinition {
		Objects.requireNonNull(id, "agent id 不能为空");
		Objects.requireNonNull(name, "agent name 不能为空");
		Objects.requireNonNull(mode, "mode 不能为空");
		Objects.requireNonNull(scope, "scope 不能为空");
		Objects.requireNonNull(configSource, "configSource 不能为空");
		if (description == null || description.isBlank()) {
			throw new IllegalArgumentException("Agent 描述不能为空");
		}
		if (systemPrompt == null || systemPrompt.isBlank()) {
			throw new IllegalArgumentException("Agent 系统提示词不能为空");
		}
		if (maxSteps <= 0) {
			throw new IllegalArgumentException("maxSteps 必须大于 0: maxSteps=" + maxSteps);
		}
		permissions = permissions == null ? List.of() : List.copyOf(permissions);
		options = options == null ? Map.of() : Map.copyOf(options);
	}

	/**
	 * 简化构造器（用于内置 Agent，核心字段）。
	 * <p>
	 * 仅提供核心字段，displayName/avatar/color 等为 null，其余字段使用默认值。
	 * </p>
	 * @param id Agent 唯一标识
	 * @param name Agent 内部名称
	 * @param description 使用场景描述
	 * @param systemPrompt Agent 专属提示词
	 * @param maxSteps 最大步数
	 * @param mode Agent 模式
	 */
	public AgentDefinition(String id, String name, String description, String systemPrompt, int maxSteps,
			AgentMode mode) {
		this(id, name, null, null, description, systemPrompt, List.of(), maxSteps, mode, false, null, null, null, null,
				null, null, Map.of(), ResourceScope.EMBEDDED, ConfigSource.YUEMO);
	}

	/**
	 * 获取 UI 显示名称：优先 displayName，为空则回退到 name。
	 * @return 前端应显示的名称
	 */
	public String uiDisplayName() {
		return (displayName != null && !displayName.isBlank()) ? displayName : name;
	}

	/**
	 * 工具是否被 Agent 自身权限规则<b>整体</b>禁用（findLast + DENY + 整工具语义）。
	 * <p>
	 * 从后往前找最后一条匹配工具名的规则，仅当其为包含 pattern 的"整工具禁用"（{@code *}）且 effect=DENY 时才返回 true。带具体
	 * pattern 的内容级 deny（如 {@code Bash rm -rf DENY}）不在此禁用——该工具仍注册给 LLM， 由运行时
	 * {@code PermissionService.decide} 按实际输入（command/file_path 等）做内容级拦截。
	 * </p>
	 * <p>
	 * 对齐 opencode {@code whollyDisabled}（仅 {@code resource==="*"} 才静态移除）与 claude code
	 * {@code toolMatchesRule}（仅无 ruleContent 的 deny 才静态过滤）的"整工具/内容级"区分语义， 避免内容级 deny
	 * 被错误升级为整工具禁用。
	 * </p>
	 * @param toolName 工具名
	 * @return 是否被整体禁用（静态移除出 LLM 工具列表）
	 */
	public boolean isToolDisabled(String toolName) {
		for (int i = permissions.size() - 1; i >= 0; i--) {
			PermissionRule rule = permissions.get(i);
			if (rule.matchesPermission(toolName)) {
				return rule.effect() == PermissionEffect.DENY && isBlanketPattern(rule.pattern());
			}
		}
		return false;
	}

	/**
	 * 判断 pattern 是否为"整工具"通配（{@code *} 或空白）。
	 * <p>
	 * 仅整工具 pattern 的 DENY 才做静态移除；具体 pattern（如 {@code *.env}、{@code rm -rf}）属于内容级 deny，
	 * 交由运行时按输入评估。
	 * </p>
	 * @param pattern 权限规则的 pattern（由 PermissionRule 构造器保证非 null）
	 * @return true 表示整工具禁用语义
	 */
	private static boolean isBlanketPattern(String pattern) {
		return "*".equals(pattern) || pattern.isBlank();
	}

	/**
	 * 判断此 Agent 是否可以调用指定工具。
	 * <p>
	 * 业务规则：工具未被 Agent 自身权限规则禁用，则允许调用。 对齐 5.0 的 isToolDisabled 反向过滤语义。
	 * </p>
	 * @param toolName 工具名
	 * @return 是否允许调用
	 */
	public boolean canInvokeTool(String toolName) {
		if (toolName == null || toolName.isBlank()) {
			return false;
		}
		return !isToolDisabled(toolName);
	}

	/**
	 * 判断此 Agent 是否在 permissions 中<b>显式声明</b>允许调用指定工具。
	 * <p>
	 * findLast 语义与 {@link #isToolDisabled(String)} 对称：从尾到头找最后一条匹配工具名的规则，仅当其为 ALLOW 时返回
	 * true；该规则为 DENY 或无任何匹配规则时均返回 false（<b>默认拒绝</b>）。
	 * </p>
	 * <p>
	 * 典型用途：subagent 嵌套开关。与 canInvokeTool（无 deny 即允许的默认放行）语义相反，这里要求显式 allow
	 * 才放行，满足"subagent 默认不允许嵌套调用 subagent，除非显式声明 InvokeAgent 规则"的设计契约。
	 * </p>
	 * @param toolName 工具名
	 * @return 是否显式声明允许调用
	 */
	public boolean hasExplicitAllow(String toolName) {
		if (toolName == null || toolName.isBlank()) {
			return false;
		}
		for (int i = permissions.size() - 1; i >= 0; i--) {
			PermissionRule rule = permissions.get(i);
			if (rule.matchesPermission(toolName)) {
				return rule.effect() == PermissionEffect.ALLOW;
			}
		}
		return false;
	}

	/**
	 * 是否可作为主 Agent。
	 * <p>
	 * 业务规则：mode 可作为主 Agent 且非隐藏。
	 * </p>
	 * @return 是否可作为主 Agent
	 */
	public boolean selectableAsPrimary() {
		return mode.canBePrimary() && !hidden;
	}

	/**
	 * 是否可作为子 Agent。
	 * <p>
	 * 业务规则：mode 可作为子 Agent。
	 * </p>
	 * @return 是否可作为子 Agent
	 */
	public boolean canBeSubagent() {
		return mode.canBeSubagent();
	}

	/**
	 * 是否可出现在系统提示词的子 Agent 列表中。
	 * <p>
	 * 业务规则：非隐藏且可作为子 Agent。对齐已有的 {@link #selectableAsPrimary()} 语义。
	 * </p>
	 * @return 是否可被选为子 Agent
	 */
	public boolean selectableAsSubagent() {
		return !hidden && canBeSubagent();
	}

	/**
	 * 是否显式指定了自己的模型。
	 * @return 是否有自身模型
	 */
	public boolean hasOwnModel() {
		return model != null && !model.isBlank();
	}

	/**
	 * Agent 定义模板（骨架），供前端展示供用户参考如何手写 agent.md。
	 * <p>
	 * 字段对齐本 record 全部可解析字段，含中文注释说明含义与默认值。 SnakeYAML 会忽略 {@code #} 注释行， 故此模板可直接被 Agent
	 * 定义加载器解析（用户复制后修改字段值即可生成合法 Agent 定义）。
	 * </p>
	 * <p>
	 * 字段含义与默认值由加载器解析逻辑决定，body 部分作为 systemPrompt（为空时使用默认值）。
	 * </p>
	 */
	public static final String AGENT_TEMPLATE = """
			---
			# name: 必填，内部名称（注册 key，用于配置引用）。缺省时回退到文件名
			name: my-agent
			# displayName: 可选，UI 显示名称。为空时前端回退显示 name
			displayName: 我的助手
			# avatar: 可选，头像 emoji。为空时前端使用默认图标
			avatar: "🤖"
			# description: 必填，使用场景描述（给主 LLM 选择 Agent 用）
			description: 自定义助手，承接特定任务
			# model: 可选，纯模型名（运行时跨 provider 查找）。为空继承主聊天模型
			model: gpt-4o
			# mode: 可选，Agent 模式。primary=主 Agent / subagent=子 Agent / all=两者皆可（默认 all）
			mode: primary
			# maxSteps: 可选，最大步数（防止无限循环，默认由 agents.defaultMaxSteps 配置）
			maxSteps: 50
			# hidden: 可选，是否隐藏（true 时不出现在用户可见列表）
			hidden: false
			# temperature: 可选，采样温度（null 用模型默认）
			temperature: 0.7
			# topP: 可选，top-p 采样参数（null 用模型默认）
			topP: 0.9
			# color: 可选，UI 颜色（hex 字符串）
			color: "#1890ff"
			# permissions: 可选，权限规则列表。空列表表示仅用全局默认规则
			# 语义：findLast + DENY（从尾到头找最后一条匹配规则，DENY 则禁用）
			permissions:
			  - permission: Edit           # 工具名（如 Read/Edit/Bash/PowerShell 等）
			    pattern: "*"               # 匹配模式（* 表示匹配所有参数）
			    effect: allow              # allow=允许 / deny=禁用
			---

			# 系统提示词（System Prompt）

			此部分作为 Agent 的 systemPrompt，定义 Agent 的角色、职责、工作规范、输出约束等。 body 为空时使用默认值"你是一个助手。"。

			建议结构：
			- ## 核心职责：明确 Agent 的角色定位与主要任务
			- ## 工作规范：列出 Agent 的行为准则
			- ## 工具说明：说明「本会话实际可用工具以 tools 声明为准、可用性与 shell 以 Environment 段为准」，
			  不要硬编码「可用工具」清单（会与运行时 tools 声明不一致、诱导 LLM 幻觉调用）
			- ## 输出约束：语言、格式、长度等要求
			""";

}
