package com.yuemo.ai.chat.domain.model.configuration;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.yuemo.ai.chat.domain.enums.DocumentFormat;
import com.yuemo.ai.chat.domain.enums.ExternalTool;
import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;

/**
 * 聊天模型与业务配置用户级配置（领域值对象，从用户级配置文件加载）。
 * <p>
 * 对标 Claude Code 的 {@code ~/.claude/settings.json}：将 provider/apiKey/models 等用户偏好
 * <b>以及</b> 软件业务级配置 （工具超时/压缩参数/LLM HTTP 超时/MCP 全局参数等）外置为 JSON 文件， 由基础设施层的
 * ChatSettingsLoader 加载。 配置缺失不阻止启动，仅在调用时抛业务异常，避免因漏配置导致整个应用启动失败。
 * </p>
 * <p>
 * 放在 domain 层（而非 infrastructure）是因为它是用户级配置的领域模型， application 层的
 * {@code AdminApplicationService} 需通过 domain 端口 {@code ChatSettingsProvider} 返回此类型给
 * interface 层的 {@code SettingsController}，符合 DDD 严格分层。
 * </p>
 * <p>
 * <b>运行时生效策略</b>：本 record 仅承载结构，<b>不再做任何默认值兜底</b>。 yml 的业务段默认值通过
 * {@code Binder.get(environment)} 启动时一次绑定；settings.json 仅存用户覆盖项。
 * {@code BusinessConfigHolder} 启动时合并 yml 默认 + json 覆盖得到 {@code current} 快照，运行时任何 PATCH
 * 立即重合并并发布段级副作用事件（如兼容开关变化）通知消费者。删除 settings.json 中某字段时该字段自然回退到 yml 默认值。
 * </p>
 * <p>
 * 配置文件结构示例（settings.json，仅存覆盖项；未列出的字段使用 yml 默认值）：
 * </p>
 * <pre>
 * {
 *   "chatModels": {
 *     "defaultModel": { "provider": "openai-compatible", "model": "agnes-2.0-flash" },
 *     "defaultAgent": "coder",
 *     "providers": { "...": "见 ProviderDefinition" }
 *   },
 *   "theme": "system",
 *   "trustedWorkspaces": ["/path/a"],
 *   "chat": { "ask": { "timeoutSeconds": 120 }, "compaction": { "autoCompactThresholdPct": 0.85 } },
 *   "tools": { "bash": { "defaultTimeout": 120000 } },
 *   "mcp": { "enabled": true }
 * }
 * </pre>
 *
 * @param chatModels 聊天模型配置段（含 defaultModel/defaultAgent/providers），可为 null（settings.json
 * 未配置时）
 * @param theme 主题模式（system/light/dark），null 表示未设置（前端用默认 system）
 * @param trustedWorkspaces 已信任的目录集合（绝对路径），null/空表示无信任目录
 * @param chat 聊天业务配置（ask/compaction/llmHttp/debug），null 表示该段未在 settings.json 中覆盖
 * @param tools 工具业务配置（bash/read/subagent/web），null 表示该段未在 settings.json 中覆盖
 * @param mcp MCP 全局参数配置（不含 server 列表，server 列表在 mcp.json），null 表示该段未在 settings.json 中覆盖
 */
public record ChatSettings(ChatModels chatModels, String theme, List<String> trustedWorkspaces, ChatSection chat,
		ToolsSection tools, McpSection mcp, AgentsSection agents, MemorySection memory) {

	public ChatSettings {
		trustedWorkspaces = trustedWorkspaces == null ? List.of() : List.copyOf(trustedWorkspaces);
	}

	/** 默认空配置（用户级配置文件不存在或无内容时使用，应用仍可启动） */
	public static ChatSettings empty() {
		return new ChatSettings(null, null, List.of(), null, null, null, null, null);
	}

	/** 是否未配置任何 provider */
	public boolean isEmpty() {
		return chatModels == null || chatModels.providers().isEmpty();
	}

	/**
	 * 聊天模型配置段（defaultModel + defaultAgent + providers）。
	 * <p>
	 * 对应 settings.json 中 {@code chatModels} 字段下的内容。三者均可为 null（settings.json 未配置时）。
	 * </p>
	 *
	 * @param defaultModel 默认模型（用户在 InputBar 切换模型时持久化到 settings.json；创建 session 时填充
	 * session.model），可为 null（未选择模型时，createSession 抛配置错误）
	 * @param defaultAgent 默认主 Agent 名（用户未指定 agent 时使用），可为 null（fallback 到内置 CODER → 首个
	 * selectableAsPrimary 的 Agent）；对齐 opencode 的 default_agent
	 * @param providers 提供商映射（key 为提商标识，如 openai-compatible、ollama），非 null（空时为空 Map）
	 */
	public record ChatModels(ModelSelector defaultModel, String defaultAgent,
			Map<String, ProviderDefinition> providers) {

		public ChatModels {
			if (providers == null) {
				providers = Map.of();
			}
			else {
				// 保序不可变包装：保留 settings.json 中 provider 的添加顺序。
				// Map.copyOf 会按哈希表顺序打散条目，导致每次保存/读取显示顺序漂移
				providers = Collections.unmodifiableMap(new LinkedHashMap<>(providers));
			}
		}
	}

	/**
	 * 单个提供商定义（含多个模型）。
	 * <p>
	 * baseUrl 必填；apiKey 对 OpenAI 兼容接口必填（调用时校验），Ollama 本地模型不需要；models 允许为空。 前端支持「先添加
	 * Provider、后添加模型」的两步交互（AddProviderDialog），空 models 表示 Provider 已就绪但 尚未配置任何模型（零模型
	 * Provider 不产 ChatModel，仅占位，属合法中间态）。
	 * </p>
	 *
	 * @param baseUrl API 基础地址
	 * @param apiKey API Key（Ollama 可为 null/空）
	 * @param apiFormat API 协议格式（openai/ollama/anthropic，为空时默认 openai）。 ponytail:
	 * 字符串而非枚举，因协议家族属"运行时配置驱动"分类（CLAUDE.md 第 6 条）， 方便后期扩展 anthropic/gemini 等；协议增多时可重构为
	 * ChatModelFactory 注册中心模式。
	 * @param models 模型列表（允许为空：Provider 先建后配模型的中间态）
	 */
	public record ProviderDefinition(String baseUrl, String apiKey, String apiFormat, List<ModelDefinition> models) {

		public ProviderDefinition {
			if (baseUrl == null || baseUrl.isBlank()) {
				throw new IllegalArgumentException("base-url 不能为空");
			}
			// 允许空 models（前端两步添加交互），null 归一为空列表避免 List.copyOf NPE
			models = models == null ? List.of() : List.copyOf(models);
			// 老配置兼容：apiFormat 为空时按 ollama/openai 推断（Loader 兜底逻辑双保险）
			if (apiFormat == null || apiFormat.isBlank()) {
				apiFormat = "openai";
			}
		}

		/** apiKey 是否已配置（非 null 且非空白） */
		public boolean hasApiKey() {
			return apiKey != null && !apiKey.isBlank();
		}
	}

	/**
	 * 单个模型定义（每个模型可独立配置 temperature、maxTokens、inputMaxTokens 与 extraBody 扩展参数）。
	 *
	 * @param model 模型标识（如 agnes-2.0-flash、qwen2.5:7b）
	 * @param displayName 展示名（为空时回退到 model）
	 * @param temperature 采样温度（可为 null，使用模型默认值）
	 * @param multimodal 是否支持多模态（支持图片输入等）。为 false 时前端聊天框不显示图片按钮
	 * @param maxTokens 最大输出 token 数（可为 null）。null 时 OpenAI 协议默认 32000（覆盖 Agnes 服务端 4096
	 * 默认值，避免 finish_reason=length 截断产生残缺 tool call，预留 1536 余量防边界计数差异）；Ollama
	 * 协议不设置（走模型默认）。 下限 4096，由构造器校验
	 * @param inputMaxTokens 模型上下文窗口大小即最大输入 token 数（可为 null）。配齐后压缩阈值按百分比计算： autoCompact =
	 * inputMaxTokens × autoCompactThresholdPct，warning/hardLimit 同理； 未配置（null）时由
	 * {@code ContextWindowRules} 用默认值 128000 兜底。 非 null 时必须 &gt; 0，由构造器校验
	 * @param reasoningEffort 推理等级（low/medium/high/max/xhigh，可为 null）。仅对 OpenAI 推理系列模型生效；
	 * null 或空白表示不设置该参数（普通聊天模型不识别 reasoningEffort，发送可能导致服务端报错或忽略）。 仅对 apiFormat=openai
	 * 生效，Ollama 协议忽略。
	 * @param extraBody OpenAI 兼容 provider 的请求体扩展参数（可为 null）。 通过 Spring AI
	 * {@code OpenAiChatOptions.extraBody} 注入到 HTTP 请求体顶层字段， 用于传递 provider 专属扩展能力（如 Agnes
	 * 的 {@code chat_template_kwargs.enable_thinking}、vLLM 的 {@code top_k} 等）。 仅对
	 * apiFormat=openai 生效。
	 * @param delivery 投递方式（mode=url 经对象存储上传 / mode=base64 直接编码），null 时默认 url
	 * @param pushReasoningToLlm 是否把本模型上一轮产生的推理内容（reasoning_content）回传给 LLM。
	 * <b>语义</b>：工具调用轮次按模型要求回传推理内容，用于 {@code DeepSeek}、{@code Kimi} 等思考模式下开启推理时 必须回传
	 * reasoning_content（否则报 400）的协议要求；而对 OpenAI/Qwen 等模型，回传推理内容属于噪音 （污染下一轮、白花 input
	 * token），应保持关闭。默认关闭（null/false 均不开启），由配置显式开启。
	 */
	public record ModelDefinition(String model, String displayName, Double temperature, boolean multimodal,
			Integer maxTokens, Integer inputMaxTokens, String reasoningEffort, Map<String, Object> extraBody,
			Delivery delivery, Boolean pushReasoningToLlm) {

		/** maxTokens 下限：低于此值会频繁触发 finish_reason=length 截断，无实际意义 */
		private static final int MAX_TOKENS_MIN = 4096;

		/**
		 * 合法推理等级集合（OpenAI ReasoningEffort 枚举取值；DeepSeek 思考模式额外接受 max/xhigh，其中 low/medium
		 * 服务端映射为 high、xhigh 映射为 max）
		 */
		private static final Set<String> REASONING_EFFORTS = Set.of("low", "medium", "high", "max", "xhigh");

		public ModelDefinition {
			if (model == null || model.isBlank()) {
				throw new IllegalArgumentException("model 不能为空");
			}
			// reasoningEffort 空白归一为 null（等价于不设置）；非空白时校验取值合法性，避免把拼写错误传给服务端
			if (reasoningEffort != null && reasoningEffort.isBlank()) {
				reasoningEffort = null;
			}
			if (reasoningEffort != null && !REASONING_EFFORTS.contains(reasoningEffort)) {
				throw new IllegalArgumentException(
						"reasoningEffort 仅支持 low/medium/high/max/xhigh，实际: " + reasoningEffort);
			}
			// displayName 为空时回退到 model，配置层统一处理，避免下游做 null 判断
			if (displayName == null || displayName.isBlank()) {
				displayName = model;
			}
			if (maxTokens != null && maxTokens < MAX_TOKENS_MIN) {
				throw new IllegalArgumentException("maxTokens 不能小于 " + MAX_TOKENS_MIN + "，实际: " + maxTokens);
			}
			if (inputMaxTokens != null && inputMaxTokens <= 0) {
				throw new IllegalArgumentException("inputMaxTokens 必须为正数，实际: " + inputMaxTokens);
			}
			extraBody = extraBody == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(extraBody));
			// delivery 为 null 时默认 url（紧凑构造器内的默认值归一化，非运行时空判断）
			if (delivery == null) {
				delivery = new Delivery(Delivery.DEFAULT_MODE, null);
			}
			// pushReasoningToLlm 为基本类型 boolean，缺字段/null 一律归一化为 false（默认关闭推理内容回传）。
			// 用 Boolean 包装类型接收，避免旧 settings.json 无此字段时 Jackson 遇 null 无法映射基本类型报错
			pushReasoningToLlm = Boolean.TRUE.equals(pushReasoningToLlm);
		}
	}

	/**
	 * 按 {@link ModelSelector} 查找模型定义。
	 * <p>
	 * 遍历 {@link #providers()} 匹配 provider key + model 名，返回首个匹配的 {@link ModelDefinition}。
	 * 供 {@code SpringAiContextCompactor} 查询 per-model 的 inputMaxTokens 用于压缩阈值计算。
	 * </p>
	 * @param selector 模型选择（provider + model），null 返回 empty
	 * @return 匹配的模型定义；未找到返回 empty
	 */
	public Optional<ModelDefinition> findModelDefinition(ModelSelector selector) {
		if (selector == null || chatModels == null) {
			return Optional.empty();
		}
		ProviderDefinition def = chatModels.providers().get(selector.provider());
		if (def == null) {
			return Optional.empty();
		}
		return def.models().stream().filter(m -> m.model().equals(selector.model())).findFirst();
	}

	// ==================== 聊天业务配置段 ====================

	/**
	 * 聊天业务配置段（ask/compaction/llmHttp/debug/sse/event/prompt）。
	 *
	 * <p>
	 * 各子段均可为 null（settings.json 未配置该段时），表示该段无覆盖项， 由 {@code BusinessConfigHolder} 合并时回退到
	 * yml 默认值。各数值字段也不做兜底——yml 完整提供默认值， 缺失字段表示「使用 yml 默认」而非「使用代码默认」。
	 * </p>
	 *
	 * @param ask 询问交互配置
	 * @param compaction 上下文压缩配置
	 * @param llmHttp LLM HTTP 客户端超时配置
	 * @param retry LLM 流式调用失败自动重试配置
	 * @param turn 会话 turn 分页配置
	 * @param todo Todo 列表配置
	 * @param debug 调试配置
	 * @param sse SSE 心跳配置（chat 与 mcp 共用）
	 * @param event 事件总线配置
	 * @param prompt 系统提示词探测配置（git 根目录深度/bash 探测超时等）
	 * @param compatibility 外部工具配置兼容开关
	 * @param permissionMode 新会话默认权限模式（草稿态前端预选后，创建 session 时作为初始值下发；settings.json 未配置时回退
	 * yml 默认值 default）
	 */
	public record ChatSection(Ask ask, Compaction compaction, LlmHttp llmHttp, Retry retry, Turn turn, Todo todo,
			Debug debug, Sse sse, Event event, Prompt prompt, HiddenTools hiddenTools, Compatibility compatibility,
			ContentSensing contentSensing, PermissionMode permissionMode) {
	}

	/**
	 * 工具管理模式全局默认配置。
	 * <p>
	 * 作为 session 创建时 {@code toolMode} 初值的来源（对齐 TTS 不同——TTS 直接 false，
	 * 工具模式需读全局默认）。字段级合并：settings.json 未配置时回退到 yml 默认值。
	 * </p>
	 *
	 * @param mode 全局默认工具管理模式（session 创建时继承，创建后不可变）
	 */
	public record HiddenTools(ToolMode mode) {
	}

	/**
	 * 外部工具配置兼容开关（按工具独立控制）。
	 * <p>
	 * 三个独立布尔开关，用户可任意组合开启。某工具开启时 Loader 额外扫描 workspace 内该工具的项目级配置并注入提示词体系：
	 * <ul>
	 * <li>{@code trae} - {@code .trae/rules/}（限深
	 * 3）、{@code .trae/agents/}、{@code .trae/skills/}</li>
	 * <li>{@code claudeCode} -
	 * {@code .claude/rules/}、{@code .claude/agents/}、{@code .claude/skills/}、
	 * {@code CLAUDE.md}</li>
	 * <li>{@code codex} - 仅 {@code AGENTS.md}</li>
	 * </ul>
	 * 全部关闭时行为与现状完全一致。PATCH 后发布 {@code CompatibilityChangedEvent}，四个配置 Loader 监听该事件触发
	 * reload，运行时热切换、无需重启。
	 * </p>
	 * <p>
	 * 同名冲突（agents/skills 覆盖语义资源）优先级：{@code builtin < yuemo全局 < 外部 < yuemo项目级}。
	 * </p>
	 *
	 * @param trae 是否启用 Trae 配置兼容读取（yml 默认 false）
	 * @param claudeCode 是否启用 Claude Code 配置兼容读取（yml 默认 false）
	 * @param codex 是否启用 Codex 配置兼容读取（yml 默认 false）
	 */
	public record Compatibility(Boolean trae, Boolean claudeCode, Boolean codex) {

		/**
		 * 指定外部工具是否启用兼容读取。
		 * @param tool 外部工具枚举值（null 视为未启用）
		 * @return true 表示需扫描该工具的项目级配置；null 字段一律按 false 处理（yml 默认全关）
		 */
		public boolean isEnabled(ExternalTool tool) {
			if (tool == null) {
				return false;
			}
			return switch (tool) {
				case TRAE -> trae != null && trae;
				case CLAUDE_CODE -> claudeCode != null && claudeCode;
				case CODEX -> codex != null && codex;
			};
		}
	}

	/**
	 * 内容动态感知配置（skill/agent/rules/yuemo.md/mcp 磁盘文件变化的惰性检测开关）。
	 * <p>
	 * {@code dynamic} 为 {@code true} 时，在 LLM advisor 的 {@code doBeforeStream} 钩子内对五类内容做
	 * 请求驱动的惰性指纹校验：检测到磁盘变化即 reload 对应 Registry/Provider 缓存，并重拼 ChatContext 双通道 prompt
	 * sections，保证本次 LLM 调用即用最新内容。{@code false}（默认）时行为完全退回现有「仅手动 reload +
	 * 配置事件」，本体系不起作用。缺省视为 {@code false}（保守，不改任何现有行为）。
	 * </p>
	 *
	 * @param dynamic 是否启用磁盘动态感知/自动刷新（yml 默认 false）
	 */
	public record ContentSensing(Boolean dynamic) {
	}

	/**
	 * 询问交互配置（AskUserQuestion 等阻塞-回复型工具的行为参数）。
	 *
	 * @param timeoutSeconds 阻塞等待用户回复的超时秒数。默认值由 yml
	 * 提供（{@code yuemo.chat.ask.timeout-seconds}）。包装类型：null 表示 settings.json 未覆盖，合并时走 yml
	 * 默认。
	 */
	public record Ask(Long timeoutSeconds) {
	}

	/**
	 * 上下文压缩配置（自动压缩与手动压缩共用）。
	 *
	 * <p>
	 * 三档百分比阈值（{@code warningThresholdPct}/{@code autoCompactThresholdPct}/{@code hardLimitThresholdPct}）
	 * 基于模型上下文窗口动态计算压缩触发时机（窗口构成取模型定义的 {@code inputMaxTokens}/{@code maxTokens}， 见
	 * {@code ContextWindowRules}），不再配置固定 token 阈值。
	 * </p>
	 *
	 * @param tailTurns select 保留的最近 user turn 数（对齐 opencode {@code tail_turns}，默认 2）。
	 * 从末尾往前取最近 N 个以 USER 消息起始的 turn 作为近端候选；{@code <=0} 时全部进 head 摘要。
	 * @param preserveRecentTokens 近端保留 token 预算（对齐 opencode
	 * {@code preserve_recent_tokens}）。 {@code null} 时按
	 * {@code max(2000, min(8000, effectiveWindow*0.25))} 自适应；非 null 时使用显式值。
	 * @param warningThresholdPct 警告阈值百分比（默认 0.70），超此推送 CompactionWarning 提示前端
	 * @param autoCompactThresholdPct 自动压缩阈值百分比（默认 0.85），超此触发 Layer 2 LLM 摘要
	 * @param hardLimitThresholdPct 硬上限阈值百分比（默认 0.95），超此触发 Layer 3 强制全量摘要
	 * @param microcompactKeepRecent Layer 1 规则裁剪保留近端 tool 数（默认 5）
	 * @param microcompactToolWhitelist Layer 1 工具白名单（仅裁剪白名单内 tool 输出，SKILL 永不裁剪）
	 * @param pruneEnabled 是否启用独立 prune 机制（异步修剪旧 tool 输出）
	 * @param pruneProtectTokens prune 保护阈值（累计 token 超此才开始收集修剪候选）
	 * @param pruneMinimumTokens prune 最小修剪量（toPrune 总 token 超此才实际标记清理）
	 * @param perTurnBudgetTokens Layer 0 per-turn 聚合预算阈值（token 数，与 Layer 1 计量单位统一）。同 turn
	 * 内 tool_result 聚合 token 超此值时，按单条结果 token 数从大到小选 fresh 结果落盘+preview 替换（seenIds 定稿冻结
	 * 保证已定稿结果不再裁剪）。默认 20000
	 * @param budgetPreviewChars Layer 0 落盘后的 preview 长度（字符数，head+tail 总和上限）。默认 2000
	 * @param summaryToolOutputMaxChars 摘要投影中单条工具结果允许的最大字符数（对齐 opencode
	 * TOOL_OUTPUT_MAX_CHARS=2000）。在生成摘要前，把待压缩段里的工具结果截断到此长度并加截断标记，避免完整工具 JSON 噪音污染摘要。默认
	 * 2000
	 * @param cacheTtlMinutes 缓存 TTL 时长（分钟），用于 Layer 1 微压缩的缓存冷热判断。距上次成功请求超过该时长
	 * 视为缓存已冷，此时清理旧工具结果不产生额外缓存 miss；缓存热时跳过 Layer 1 避免破坏前缀缓存（对齐 Claude Code time-based
	 * microcompact 的 60 分钟缓存 TTL 对齐）。默认 60
	 * @param sessionInactiveArchiveDays 不活跃 session 自动归档天数（两阶段 retention 的第一阶段）。0=关闭
	 * 自动归档；&gt;0=将最近 N 天内未活跃的活跃 session 归档（仅改状态，数据全保留，可手动恢复）。默认 30 （对齐 Claude
	 * Code）。建议小于等于删除天数
	 * @param sessionInactiveDeleteDays 不活跃 session 物理删除天数（两阶段 retention 的第二阶段）。0=永不
	 * 删除；&gt;0=将最近 N 天内未活跃（含已归档）的 session 连同其全部数据（事件流、快照、todos、 per-session tool-output
	 * 外置文件等）彻底清除。默认 180。建议大于等于归档天数
	 */
	public record Compaction(Integer tailTurns, Integer preserveRecentTokens, Double warningThresholdPct,
			Double autoCompactThresholdPct, Double hardLimitThresholdPct, Integer reservedTokens,
			Integer microcompactKeepRecent, List<String> microcompactToolWhitelist, Boolean pruneEnabled,
			Integer pruneProtectTokens, Integer pruneMinimumTokens, Integer perTurnBudgetTokens,
			Integer budgetPreviewChars, Integer summaryToolOutputMaxChars, Integer cacheTtlMinutes,
			Integer sessionInactiveArchiveDays, Integer sessionInactiveDeleteDays) {
	}

	/**
	 * LLM HTTP 客户端超时配置（所有 LLM 提供商共用）。
	 *
	 * <p>
	 * Spring AI 的 {@code OpenAiChatOptions} 有一个 per-request
	 * timeout（{@code .timeout(Duration)}）， 它会在 {@code SpringAiOpenAiHttpClient.newCall()}
	 * 中覆盖 OkHttpClient 的全部超时项（connect/read/write/call）。 因此 OkHttp 层单独配置
	 * connect/read/write 没有意义——per-request timeout 一把覆盖。 这里只保留一个
	 * {@code callTimeoutSeconds} 作为 per-request timeout 的唯一来源，简洁且正确。
	 * </p>
	 * <p>
	 * 设为 0 表示不超时（无限等待）。默认值由 yml 提供（{@code yuemo.chat.llm-http.call-timeout-seconds}）。
	 * </p>
	 *
	 * @param callTimeoutSeconds 整体调用超时（秒，默认 900）。作为 OpenAiChatOptions 的 per-request
	 * timeout
	 * @param chunkTimeoutSeconds SSE chunk 间隔超时（秒，默认 300）。0=不超时，由 advisor 层 Flux.timeout
	 * 检测
	 */
	public record LlmHttp(Long callTimeoutSeconds, Long chunkTimeoutSeconds) {
	}

	/**
	 * 调试配置。
	 *
	 * @param llmHttpEnabled 是否开启 LLM HTTP 通信流量审计（总开关，默认 false）。开启后才可能拦截请求/响应 body 写入
	 * logs/llm-http/
	 * @param llmHttpRequestEnabled 是否记录 LLM HTTP 请求 body（仅在 llmHttpEnabled 为 true 时生效，默认
	 * true）。可空， 留空表示不记录请求
	 * @param llmHttpResponseEnabled 是否记录 LLM HTTP 响应 body（仅在 llmHttpEnabled 为 true 时生效，默认
	 * true）。可空， 留空表示不记录响应
	 */
	public record Debug(boolean llmHttpEnabled, Boolean llmHttpRequestEnabled, Boolean llmHttpResponseEnabled) {
	}

	/**
	 * LLM 流式调用失败自动重试配置（仅对可重试错误生效：stream_reset/timeout/network_error 等）。
	 *
	 * @param maxAttempts 最大重试次数（默认 3）。超过则放弃重试，向上游抛出错误
	 * @param backoffInitialMs 首次退避时长（毫秒，默认 1000）。采用指数退避（倍数固定 2）：1s, 2s, 4s...
	 * @param backoffMaxMs 单次退避上限（毫秒，默认 30000）。避免单次重试等待过久
	 */
	public record Retry(Integer maxAttempts, Long backoffInitialMs, Long backoffMaxMs) {
	}

	/**
	 * 会话 turn 分页配置。
	 *
	 * @param defaultLimit 默认每页返回 turn 数（默认 20）
	 * @param maxLimit 允许的最大每页 turn 数上限（默认 50），防止客户端请求过大页
	 */
	public record Turn(Integer defaultLimit, Integer maxLimit) {
	}

	/**
	 * Todo 列表配置。
	 *
	 * @param maxItems 单次会话 Todo 列表最大数量（默认 20），防止 LLM 生成过多任务
	 */
	public record Todo(Integer maxItems) {
	}

	/**
	 * SSE 心跳配置（chat 与 mcp SSE 共用同一间隔）。
	 *
	 * @param heartbeatIntervalSeconds SSE 心跳间隔秒数（默认 30），用于保持客户端连接活跃、及时检测断连
	 */
	public record Sse(Long heartbeatIntervalSeconds) {
	}

	/**
	 * 事件总线配置。
	 *
	 * @param sinkBufferSize 全局 SSE 总线事件缓冲容量；null 表示用户未配置，采用<b>无界队列</b>（不限制缓冲）。 配置值 &gt; 0
	 * 时有界（超出丢弃最旧事件，live 靠 TextEnded.finalText、durable 靠前端 HTTP 补偿兜底）， 配置 0
	 * 与未配置同义（归为无界）。此字段已从 yml 默认值移除，仅 settings.json 用户覆盖项。
	 */
	public record Event(Integer sinkBufferSize) {
	}

	/**
	 * 系统提示词探测配置（EnvironmentSectionProvider 用）。
	 *
	 * @param gitRootMaxDepth 向上搜索 git 根目录的最大深度（默认 10），避免在深目录树中无限回溯
	 * @param bashDetectTimeoutMs bash 可用性探测超时（毫秒，默认 2000），超时视为不可用
	 */
	public record Prompt(Integer gitRootMaxDepth, Long bashDetectTimeoutMs) {
	}

	// ==================== Agent 全局配置段 ====================

	/**
	 * Agent 全局配置段（独立于 chat/tools/mcp 之外的顶层段）。
	 *
	 * @param defaultMaxSteps Agent 定义未配置 maxSteps 时的全局默认值（默认 50）
	 */
	public record AgentsSection(Integer defaultMaxSteps) {
	}

	// ==================== 记忆配置段 ====================

	/**
	 * 记忆模块配置段（独立于 chat/tools/mcp/agents 之外的顶层段）。
	 *
	 * <p>
	 * 各子段均可为 null（settings.json 未配置该段时），表示该段无覆盖项，由 {@code BusinessConfigHolder} 合并时回退到
	 * yml 默认值（{@code yuemo.memory.*}）。{@code embeddingModel} 为纯用户覆盖项，无 yml 默认值。
	 * </p>
	 * <p>
	 * 生效语义（对齐设计决策）：storePath 修改<b>重启生效</b>（SimpleVectorStore 启动时持有 embedding 模型引用，
	 * 重建成本高）；lifecycle/maxExtractLength 修改 PATCH 后<b>即时生效</b> （下次定时任务/下次提取读取最新值）；
	 * embeddingModel 修改 PATCH 后<b>触发向量库重建</b>（模型签名变化时按
	 * {@code autoRevectorizeOnModelChange} 决定是否全量重新向量化，见
	 * {@code MemoryVectorStoreConfig}）。
	 * </p>
	 * <p>
	 * <b>embedding 已独立</b>：原 {@code MemorySection.Embedding}（Ollama 硬编码配置）已移除，embedding
	 * provider+model 定义由独立 {@link EmbeddingSettings} 段（settings.json 的
	 * {@code embeddingModels} 字段）承载， 无 yml 默认值，纯用户配置。本段仅通过 {@code embeddingModel}
	 * 引用该段中的某个 provider+model 组合作为记忆向量化模型。
	 * </p>
	 *
	 * @param enabled 记忆模块总开关（默认 false；仅在开启且 embedding 可达时才把记忆工具召入白名单）
	 * @param autoRevectorizeOnModelChange 切换 embedding 模型后是否自动对全部记忆重新向量化（默认 true）。
	 * <b>意义</b>：现有记忆的向量由旧模型生成，切换模型后若新旧模型向量空间不一致（维度/语义分布不同），
	 * 新写入记忆（新模型向量）与旧记忆（旧模型向量）在同一向量库混合检索会降低语义召回质量。开启时模型变化后自动
	 * 全量重新向量化，确保所有记忆处于同一向量空间、检索语义一致；关闭时切换模型生效但保留旧向量（后续新记忆用
	 * 新模型向量化，可能产生混合向量空间），适合新模型不可用或耗时敏感等场景
	 * @param embeddingModel 记忆向量化使用的 embedding 模型选择（provider + model，对应
	 * {@code embeddingModels.providers} 的 key），null 表示未选择（记忆向量功能不启用）。无 yml
	 * 默认值，由用户在记忆配置中选择
	 * @param storageMode 存储范式（{@link MemoryStorageMode}：document | vector，提升为两级结构顶层分界）：
	 * document 文档型存文档本身（markdown/txt/html，零 embedding 依赖）；vector 向量化必须嵌入模型 （底层引擎
	 * file/chroma）。两范式并列可切换。非法值在配置加载/写盘时由枚举反序列化 fail-fast
	 * @param documentStore 文档型范式配置（storageMode=document 时生效），storePath 为文档文件持久化目录（重启生效）。
	 * 文档型范式存储路径不再由顶层持有，改由其 documentStore.storePath 定义
	 * @param vectorStore 向量化范式配置（storageMode=vector 时生效），storePath 为向量库 JSON 文件持久化目录
	 * （重启生效），由 vectorStore.storePath 定义
	 * @param maxExtractLength 用户输入启发式提取的长度上限（超过则跳过提取避免噪声）
	 * @param compactionSummaryMaxChars 压缩摘要记忆（SESSION_SUMMARY）的内容长度上限，超限截断并附截断标记；
	 * 防「压缩摘要整段入库撑爆记忆」（毫秒级即时生效，每次压缩钩子保存最新值）
	 * @param lifecycle 记忆生命周期阈值（保留评分归档/物理清理/重要性豁免）
	 * @param maxContentLength 单条记忆内容全局长度上限（字符，超限拒绝写入返回明确错误；防大段文本入库稀释召回质量
	 * 与撑爆注入体积；仅约束注入上下文的 GLOBAL/PROJECT 记忆，SESSION 摘要类走 compactionSummaryMaxChars）
	 * @param maxActiveMemories ACTIVE 记忆条数维持上限（蒸馏收敛后仍超限按低分+久未访问归档压回； 注入上下文 = 该上限，控制每 turn
	 * 记忆段 token 预算）
	 */
	public record MemorySection(Boolean enabled, Boolean autoRevectorizeOnModelChange, ModelSelector embeddingModel,
			MemoryStorageMode storageMode, DocumentStore documentStore, VectorStoreSection vectorStore,
			Integer maxExtractLength, Integer compactionSummaryMaxChars, Lifecycle lifecycle, Integer maxContentLength,
			Integer maxActiveMemories) {

		/**
		 * 文档型范式配置（storageMode=document 时生效）。
		 *
		 * @param format 文档格式（{@link DocumentFormat}：当前仅 markdown，规划
		 * txt/html）。非法值在配置加载/写盘时 由枚举反序列化 fail-fast
		 * @param storePath 文档文件持久化目录（重启生效）
		 */
		public record DocumentStore(DocumentFormat format, String storePath) {

			/**
			 * 生效的文档存储目录：storePath 已配置时返回配置值；留空时回退默认目录
			 * {@code ~/.yuemoagent/memory-documents}。
			 * <p>
			 * 防回退规约：默认值常量唯一来源，消费方（MarkdownMemoryRepository/MemoryStoreProbe/
			 * ChatSettingsMetadataProvider）一律调用本方法或 {@link #defaultStorePath()}，禁止各自硬编码
			 * {@code user.home + "/.yuemoagent/..."}。
			 * </p>
			 */
			public String storePathOrDefault() {
				return storePath == null || storePath.isBlank() ? defaultStorePath() : storePath;
			}

			/**
			 * 文档存储目录默认值（storePath 留空时使用）：{@code ~/.yuemoagent/memory-documents}。
			 */
			public static String defaultStorePath() {
				return Path.of(System.getProperty("user.home"), ".yuemoagent", "memory-documents").toString();
			}
		}

		/**
		 * 向量化范式配置（storageMode=vector 时生效）。
		 *
		 * @param engine 底层引擎（{@link VectorStoreEngine}：file 本地 JSON 文件 / chroma、milvus
		 * 向量数据库）。 非法值在配置加载/写盘时由枚举反序列化 fail-fast；引擎装配/探活/参数元数据由 infrastructure 的引擎模块
		 * （{@code MemoryStoreEngineModule}）承载，本模型不感知引擎连接细节
		 * @param storePath 向量库 JSON 文件持久化目录（file 引擎生效，重启生效）
		 * @param engineParams 引擎连接参数袋（外层 key=引擎 code，内层 key=参数名，如 {@code {chroma: {url,
		 * token, collection}}}）：领域只承载「选择 + 一袋参数」，参数含义（必填性/默认值/标签） 由各引擎模块的 paramSchema
		 * 描述并驱动前端字段元数据与探活合并；settings.json 中 null 删除经 applyPatch 物理移除，存在即用户覆盖项
		 */
		public record VectorStoreSection(VectorStoreEngine engine, String storePath,
				Map<String, Map<String, String>> engineParams) {

			/**
			 * 生效的向量库持久化目录：storePath 已配置时返回配置值；留空时回退默认目录 {@code ~/.yuemoagent/memory}。
			 * <p>
			 * 防回退规约：默认值常量唯一来源，消费方（MemoryStoreRegistry/ChatSettingsMetadataProvider）
			 * 一律调用本方法或 {@link #defaultStorePath()}。
			 * </p>
			 */
			public String storePathOrDefault() {
				return storePath == null || storePath.isBlank() ? defaultStorePath() : storePath;
			}

			/** 向量库持久化目录默认值（storePath 留空时使用）：{@code ~/.yuemoagent/memory} */
			public static String defaultStorePath() {
				return Path.of(System.getProperty("user.home"), ".yuemoagent", "memory").toString();
			}
		}

		/**
		 * 记忆生命周期阈值。
		 *
		 * @param archiveScoreBelow 保留评分低于此值且闲置超时自动归档（默认 0.2）
		 * @param archiveAfterDays 超过此天数未被访问且评分低于阈值时归档（默认 30）
		 * @param purgeDeletedAfterDays 删除状态超过此天数的记忆物理清理（默认 14；SUPERSEDED/MERGED 不参与清理）
		 * @param minImportance 重要性豁免阈值：importance &gt;= 此值的记忆永不自动归档（默认 0.9）
		 * @param supersedeScanEnabled 蒸馏前是否执行矛盾取代扫描（默认 true）：对近期新增的 ACTIVE 记忆做同命名空间
		 * 相似对检测，交由 memory-supersede-judge 判定取代/共存，补上写入时相似度不够高的矛盾记忆共存缺口
		 * @param supersedeSimilarityThreshold 相似对进入 LLM 判定的阈值（默认 0.85）：低于此值的记忆对视为不相关，
		 * 不消耗判定调用
		 */
		public record Lifecycle(Float archiveScoreBelow, Integer archiveAfterDays, Integer purgeDeletedAfterDays,
				Float minImportance, Boolean supersedeScanEnabled, Float supersedeSimilarityThreshold) {
		}
	}

	// ==================== 工具业务配置段 ====================

	/**
	 * 工具业务配置段（bash/read/subagent/web 等）。
	 *
	 * <p>
	 * 各子段复用 {@link ToolConfigPort} 的 record 定义（仅承载结构）。 子段为 null 时表示该段在 settings.json
	 * 中无覆盖项， 由 {@code BusinessConfigHolder} 合并时回退到 yml 默认值。
	 * </p>
	 *
	 * @param bash Bash/PowerShell 工具配置
	 * @param sandbox 沙箱工具执行配置(Docker 容器隔离执行双分支开关)
	 * @param read Read 工具配置
	 * @param subagent 子 Agent 执行配置
	 * @param web Web 工具配置（WebSearch/WebFetch）
	 * @param common 跨工具通用配置（输出截断等）
	 * @param fileEdit FileEdit 工具配置
	 * @param fileWrite FileWrite 工具配置
	 * @param workflow Workflow 工具配置
	 * @param skill Skill 工具配置（SkillScanner/SkillShellExecutor/SkillTool）
	 * @param report Report 工具配置（ReportFindingsTool）
	 */
	public record ToolsSection(ToolConfigPort.Bash bash, ToolConfigPort.Sandbox sandbox, ToolConfigPort.Read read,
			ToolConfigPort.Subagent subagent, ToolConfigPort.Web web, ToolConfigPort.Common common,
			ToolConfigPort.FileEdit fileEdit, ToolConfigPort.FileWrite fileWrite, ToolConfigPort.Workflow workflow,
			ToolConfigPort.Skill skill, ToolConfigPort.Report report) {
	}

	// ==================== MCP 全局参数配置段 ====================

	/**
	 * MCP 全局参数配置段（控制 MCP 客户端全局行为，server 列表在 mcp.json）。
	 *
	 * @param enabled 总开关：false 时跳过 MCP 初始化
	 * @param defaultTimeoutMs 默认请求超时（毫秒，默认 30000）
	 * @param defaultInitTimeoutMs 默认 initialize 超时（毫秒，默认 20000）
	 * @param oauth OAuth 回调服务器配置
	 */
	public record McpSection(boolean enabled, Long defaultTimeoutMs, Long defaultInitTimeoutMs, OAuth oauth) {
	}

	/**
	 * OAuth 回调配置。
	 * <p>
	 * 回调端点复用主应用的 {@code GET /api/mcp/oauth/callback}，不单独维护 callbackPort/callbackPath。
	 * </p>
	 *
	 * @param stateTtlMinutes OAuth state 参数有效期（分钟，默认 10），过期后拒绝回调（CSRF 防护）
	 * @param http OAuth token 交换 WebClient 超时配置
	 */
	public record OAuth(Long stateTtlMinutes, Http http) {

		/**
		 * OAuth token 交换 WebClient 超时配置。
		 *
		 * @param connectTimeoutSeconds 连接超时（秒，默认 15）
		 * @param readTimeoutSeconds 读取超时（秒，默认 30）
		 */
		public record Http(Long connectTimeoutSeconds, Long readTimeoutSeconds) {
		}
	}

}
