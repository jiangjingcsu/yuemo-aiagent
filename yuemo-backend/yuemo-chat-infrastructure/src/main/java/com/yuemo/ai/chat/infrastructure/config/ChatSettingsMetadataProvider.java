package com.yuemo.ai.chat.infrastructure.config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.yuemo.ai.chat.domain.enums.DocumentFormat;
import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection.DocumentStore;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection.VectorStoreSection;
import com.yuemo.ai.chat.domain.model.configuration.FieldMeta;
import com.yuemo.ai.chat.infrastructure.memory.engine.EngineParamMeta;
import com.yuemo.ai.chat.infrastructure.memory.engine.MemoryStoreEngineModule;
import com.yuemo.ai.chat.infrastructure.memory.engine.MemoryStoreEngines;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * ChatSettings 业务配置字段元数据提供者。
 * <p>
 * 集中定义所有业务配置字段的渲染与校验规则（min/max/枚举/默认值/单位/描述）， 供 {@code SettingsController} GET
 * 接口返回给前端，前端据此渲染表单控件并做前端校验； 后端 PATCH 时按本元数据做硬限制校验。
 * </p>
 * <p>
 * <b>defaultValue 来源</b>：启动时通过 Spring
 * {@link org.springframework.boot.context.properties.bind.Binder} 从 {@link Environment}
 * 绑定 {@code yuemo.chat}/{@code yuemo.tools}/{@code yuemo.mcp} 三段 yml 默认值， 缓存为 JSON
 * 树后按字段路径取值。这样前端展示的默认值与后端 {@code BusinessConfigHolder.ymlDefaults()} 完全一致（同源 yml），
 * 避免硬编码默认值与 yml 不同步。 yml 对齐且非空的字段用 {@code ymlRequired} 声明<b>必填</b>， 启动时一次性覆盖校验缺失即失败（见
 * {@link #verifyRequiredYml()}），便于定位「yml 没配」。
 * </p>
 * <p>
 * <b>独立绑定原因</b>：本类被 {@code ChatSettingsLoader} 注入，而 {@code ChatSettingsLoader} 被
 * {@code BusinessConfigHolder} 注入。若本类再注入 {@code BusinessConfigHolder} 会形成循环依赖
 * （Holder→Loader→MetadataProvider→Holder）。因此本类直接注入 {@link Environment} 自己绑定 yml，
 * 完全独立，无循环。 yml 默认值启动后不可变，重复绑定一次的成本可忽略。
 * </p>
 * <p>
 * group 字段用于前端路由：{@code appearance}→外观 tab，{@code chat}→高级 tab，{@code tools}→Tools
 * tab，{@code mcp}→MCP tab，{@code agents}→Agents tab。按段 PATCH 时通过 {@link #byGroup(String)}
 * 过滤该校段 FieldMeta 做精准校验，避免无关段字段被误校验。
 * </p>
 */
@Component
public class ChatSettingsMetadataProvider {

	/** yml 默认值不涉及的字段（如 theme）的兜底默认值 */
	private static final String THEME_FALLBACK = "system";

	private final Environment environment;

	private final ObjectMapper objectMapper;

	private final MemoryStoreEngines engines;

	/** yml 默认值 JSON 树（启动时一次绑定，运行期不可变） */
	private JsonNode ymlDefaults;

	/** 启动覆盖校验收集到的缺失必填路径（yml 对齐且必填，缺失即启动失败并一次性报出） */
	private final List<String> missingRequired = new ArrayList<>();

	public ChatSettingsMetadataProvider(Environment environment, ObjectMapper objectMapper,
			MemoryStoreEngines engines) {
		this.environment = environment;
		this.objectMapper = objectMapper;
		this.engines = engines;
	}

	/**
	 * 启动时绑定 yml 三段为 JSON 树缓存。
	 * <p>
	 * 绑定到
	 * {@link ChatSettings.ChatSection}/{@link ChatSettings.ToolsSection}/{@link ChatSettings.McpSection}
	 * record 后序列化为 JSON 树，便于 {@link #ymlDefault(String, Object)} 按 camelCase 点分路径取值。 yml
	 * 缺失某段时该段不写入树，取值时回退到 fallback。
	 * </p>
	 */
	@PostConstruct
	void init() {
		ObjectNode root = objectMapper.createObjectNode();
		ChatSettings.ChatSection chat = bindYml("yuemo.chat", ChatSettings.ChatSection.class);
		if (chat != null) {
			root.set("chat", objectMapper.valueToTree(chat));
		}
		ChatSettings.ToolsSection tools = bindYml("yuemo.tools", ChatSettings.ToolsSection.class);
		if (tools != null) {
			root.set("tools", objectMapper.valueToTree(tools));
		}
		ChatSettings.McpSection mcp = bindYml("yuemo.mcp", ChatSettings.McpSection.class);
		if (mcp != null) {
			root.set("mcp", objectMapper.valueToTree(mcp));
		}
		ChatSettings.AgentsSection agents = bindYml("yuemo.agents", ChatSettings.AgentsSection.class);
		if (agents != null) {
			root.set("agents", objectMapper.valueToTree(agents));
		}
		ChatSettings.MemorySection memory = bindYml("yuemo.memory", ChatSettings.MemorySection.class);
		if (memory != null) {
			root.set("memory", objectMapper.valueToTree(memory));
		}
		this.ymlDefaults = root;
		// 启动一次性覆盖校验：触发 all() 让声明了 ymlRequired 的字段自检，缺失即启动失败并一次性指出所有缺 key
		verifyRequiredYml();
	}

	/** 通过 Spring Binder 从 Environment 读取指定前缀的 yml 配置段并绑定到目标 record */
	private <T> T bindYml(String prefix, Class<T> type) {
		return org.springframework.boot.context.properties.bind.Binder.get(environment).bind(prefix, type).orElse(null);
	}

	/** 返回全部业务配置字段元数据（顺序稳定，便于前端渲染） */
	public List<FieldMeta> all() {
		// ponytail: min/max/step/enumValues/desc/unit 为校验与渲染规则（稳定，硬编码合理）；
		// defaultValue 从 yml 取，保证与后端实际兜底一致。theme 无 yml 默认，用 system 兜底。
		return joinFields(List.of(// ===== appearance 组 =====
				FieldMeta.enumField("theme", "appearance", "主题", List.of("system", "light", "dark"),
						ymlDefault("theme", THEME_FALLBACK), "界面主题模式，system 跟随系统设置"),

				// ===== chat.ask =====
				FieldMeta
					.number("chat.ask.timeoutSeconds", "chat", "询问超时", 10, 3600, 1,
							ymlRequired("chat.ask.timeoutSeconds", 600L), "s", "阻塞等待用户回复的超时秒数（AskUserQuestion 等工具）")
					.withSubGroup("ask", "用户交互"),

				// ===== chat.compaction =====
				FieldMeta
					.number("chat.compaction.tailTurns", "chat", "保留近端 turn 数", 0, 20, 1,
							ymlRequired("chat.compaction.tailTurns", 2), "个",
							"select 保留的最近 user turn 数（对齐 opencode tail_turns）；0=全部进 head 摘要")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta.number("chat.compaction.preserveRecentTokens", "chat", "近端保留 token 预算", 0, 100000, 100,
						ymlDefault("chat.compaction.preserveRecentTokens", (Object) null), "token",
						"近端保留 token 预算；留空(null)则按 max(2000, min(8000, effectiveWindow*0.25)) 自适应；0=强制全部进 head 摘要")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta
					.number("chat.compaction.warningThresholdPct", "chat", "警告触发阈值", 0, 99, 0.01,
							ymlRequired("chat.compaction.warningThresholdPct", 0.70), "%",
							"占上下文窗口百分比，超此推送 CompactionWarning 提示前端（输入整数百分比，如 70 表示 70%）")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta.number("chat.compaction.autoCompactThresholdPct", "chat", "自动压缩触发阈值", 0, 99, 0.01,
						ymlRequired("chat.compaction.autoCompactThresholdPct", 0.85), "%",
						"占上下文窗口百分比，超此触发 Layer 2 LLM 摘要（输入整数百分比，如 85 表示 85%）")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta.number("chat.compaction.hardLimitThresholdPct", "chat", "硬上限触发阈值", 0, 99, 0.01,
						ymlRequired("chat.compaction.hardLimitThresholdPct", 0.95), "%",
						"占上下文窗口百分比，超此触发 Layer 3 强制全量摘要（输入整数百分比，如 95 表示 95%）")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta.number("chat.compaction.reservedTokens", "chat", "摘要预留 token", 1000, 100000, 1000,
						ymlRequired("chat.compaction.reservedTokens", 20000), "token",
						"为压缩摘要输出预留的 token 数，与模型 maxTokens 取较大值后从输入窗口扣除，再按百分比计算触发阈值")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta
					.number("chat.compaction.microcompactKeepRecent", "chat", "微压缩保留近端工具数", 0, 50, 1,
							ymlRequired("chat.compaction.microcompactKeepRecent", 5), "个",
							"Layer 1 规则裁剪保留的最近 tool 结果数，超出部分才进入裁剪候选")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta
					.list("chat.compaction.microcompactToolWhitelist", "chat", "微压缩工具白名单",
							List.of(ToolType.FILE_READ.toolName(), ToolType.FILE_WRITE.toolName(),
									ToolType.FILE_EDIT.toolName(), ToolType.GLOB.toolName(), ToolType.GREP.toolName(),
									ToolType.BASH.toolName(), ToolType.POWER_SHELL.toolName(),
									ToolType.WEB_SEARCH.toolName(), ToolType.WEB_FETCH.toolName()),
							"Layer 1 仅裁剪白名单内 tool 输出（逗号分隔），SKILL 永不裁剪")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta
					.bool("chat.compaction.pruneEnabled", "chat", "启用独立裁剪",
							ymlRequired("chat.compaction.pruneEnabled", true), "开启后异步修剪旧 tool 输出（prune 机制）")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta
					.number("chat.compaction.pruneProtectTokens", "chat", "裁剪保护阈值", 1000, 500000, 1000,
							ymlRequired("chat.compaction.pruneProtectTokens", 40000), "token",
							"累计 token 超此值才开始收集修剪候选（prune 保护）")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta
					.number("chat.compaction.pruneMinimumTokens", "chat", "裁剪最小触发量", 1000, 500000, 1000,
							ymlRequired("chat.compaction.pruneMinimumTokens", 20000), "token",
							"待修剪 tool 输出总 token 超此值才实际标记清理")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta.number("chat.compaction.perTurnBudgetTokens", "chat", "单轮聚合预算", 1000, 500000, 1000,
						ymlRequired("chat.compaction.perTurnBudgetTokens", 20000), "token",
						"Layer 0 同 turn 内 tool_result 聚合超此值时，选最大结果落盘+preview 替换")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta
					.number("chat.compaction.budgetPreviewChars", "chat", "落盘后预览长度", 100, 50000, 100,
							ymlRequired("chat.compaction.budgetPreviewChars", 2000), "字符",
							"Layer 0 落盘后的 preview 长度上限（head+tail 总和）")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta
					.number("chat.compaction.summaryToolOutputMaxChars", "chat", "摘要工具结果截断", 100, 50000, 100,
							ymlRequired("chat.compaction.summaryToolOutputMaxChars", 2000), "字符",
							"生成摘要前单条工具结果允许的最大字符数，超长截断避免完整工具 JSON 噪音污染摘要")
					.withSubGroup("compaction", "上下文压缩"),
				FieldMeta
					.number("chat.compaction.sessionInactiveArchiveDays", "chat", "不活跃会话自动归档", 0, 365, 1,
							ymlRequired("chat.compaction.sessionInactiveArchiveDays", 30), "天",
							"两阶段保留第一阶段：将最近 N 天内未活跃的会话自动归档（仅改状态，数据全保留，可手动恢复）。0=永不自动归档。建议 ≤ 删除天数")
					.withSubGroup("sessionRetention", "会话保留"),
				FieldMeta
					.number("chat.compaction.sessionInactiveDeleteDays", "chat", "不活跃会话物理删除", 0, 365, 1,
							ymlRequired("chat.compaction.sessionInactiveDeleteDays", 180), "天",
							"两阶段保留第二阶段：将最近 N 天内未活跃（含已归档）的会话连同全部数据（对话记录、快照、工具输出文件）彻底删除。0=永不删除。建议 ≥ 归档天数")
					.withSubGroup("sessionRetention", "会话保留"),

				// ===== chat.llmHttp =====
				FieldMeta
					.number("chat.llmHttp.callTimeoutSeconds", "chat", "LLM 调用超时", 60, 7200, 60,
							ymlRequired("chat.llmHttp.callTimeoutSeconds", 900L), "s",
							"LLM 整体调用超时（含连接+读取+写入+推理），覆盖 OkHttp 全部超时项")
					.withSubGroup("llmHttp", "LLM HTTP"),
				FieldMeta
					.number("chat.llmHttp.chunkTimeoutSeconds", "chat", "SSE chunk 间隔超时", 0, 600, 10,
							ymlRequired("chat.llmHttp.chunkTimeoutSeconds", 300L), "s", "SSE 流两个 chunk 之间的最大间隔，0=不超时")
					.withSubGroup("llmHttp", "LLM HTTP"),

				// ===== chat.retry =====
				FieldMeta
					.number("chat.retry.maxAttempts", "chat", "LLM 重试次数", 0, 10, 1,
							ymlRequired("chat.retry.maxAttempts", 3), "次", "LLM 流式调用失败（可重试错误）的最大重试次数")
					.withSubGroup("retry", "重试策略"),
				FieldMeta.number("chat.retry.backoffInitialMs", "chat", "重试初始退避", 100, 60000, 100,
						ymlRequired("chat.retry.backoffInitialMs", 1000L), "ms", "首次重试退避时长，指数退避（倍数 2）：1s, 2s, 4s...")
					.withSubGroup("retry", "重试策略"),
				FieldMeta
					.number("chat.retry.backoffMaxMs", "chat", "重试退避上限", 1000, 300000, 1000,
							ymlRequired("chat.retry.backoffMaxMs", 30_000L), "ms", "单次重试退避上限，避免单次等待过久")
					.withSubGroup("retry", "重试策略"),

				// ===== chat.turn =====
				FieldMeta
					.number("chat.turn.defaultLimit", "chat", "Turn 分页默认", 1, 200, 1,
							ymlRequired("chat.turn.defaultLimit", 20), "条", "会话 turn 列表默认每页返回数")
					.withSubGroup("turn", "Turn 分页"),
				FieldMeta
					.number("chat.turn.maxLimit", "chat", "Turn 分页上限", 1, 500, 1, ymlRequired("chat.turn.maxLimit", 50),
							"条", "允许的最大每页 turn 数上限")
					.withSubGroup("turn", "Turn 分页"),

				// ===== chat.todo =====
				FieldMeta
					.number("chat.todo.maxItems", "chat", "Todo 最大数量", 1, 100, 1, ymlRequired("chat.todo.maxItems", 20),
							"条", "单次会话 Todo 列表最大数量")
					.withSubGroup("todo", "Todo 列表"),

				// ===== chat.debug =====
				FieldMeta
					.bool("chat.debug.llmHttpEnabled", "chat", "LLM HTTP 流量审计（总开关）",
							ymlDefault("chat.debug.llmHttpEnabled", false), "开启后拦截请求/响应 body 写入 logs/llm-http/")
					.withSubGroup("debug", "调试"),
				FieldMeta
					.bool("chat.debug.llmHttpRequestEnabled", "chat", "记录 LLM 请求 body",
							ymlDefault("chat.debug.llmHttpRequestEnabled", true), "总开关开启后，是否记录 request body")
					.withSubGroup("debug", "调试"),
				FieldMeta
					.bool("chat.debug.llmHttpResponseEnabled", "chat", "记录 LLM 响应 body",
							ymlDefault("chat.debug.llmHttpResponseEnabled", true), "总开关开启后，是否记录 response body")
					.withSubGroup("debug", "调试"),

				// ===== chat.sse =====
				FieldMeta
					.number("chat.sse.heartbeatIntervalSeconds", "chat", "SSE 心跳间隔", 5, 300, 1,
							ymlRequired("chat.sse.heartbeatIntervalSeconds", 30L), "s", "SSE 心跳间隔秒数（chat 与 mcp 共用）")
					.withSubGroup("sse", "SSE 心跳"),

				// ===== chat.event =====
				FieldMeta.number("chat.event.sinkBufferSize", "chat", "事件缓冲容量", 0, 4096, 16,
						ymlDefault("chat.event.sinkBufferSize", (Object) null), "条", "配置 ≥0 的事件缓冲容量；留空或填 0 采用无界队列（不限制）")
					.withSubGroup("event", "事件缓冲"),

				// ===== chat.prompt =====
				FieldMeta
					.number("chat.prompt.gitRootMaxDepth", "chat", "Git 根目录搜索深度", 1, 50, 1,
							ymlRequired("chat.prompt.gitRootMaxDepth", 10), "层", "向上搜索 git 根目录的最大深度")
					.withSubGroup("prompt", "系统提示词"),
				FieldMeta
					.number("chat.prompt.bashDetectTimeoutMs", "chat", "Bash 探测超时", 500, 30000, 500,
							ymlRequired("chat.prompt.bashDetectTimeoutMs", 2000L), "ms", "系统提示词探测 bash 可用性的超时")
					.withSubGroup("prompt", "系统提示词"),

				// ===== chat.hiddenTools =====
				FieldMeta.enumField("chat.hiddenTools.mode", "chat", "工具管理模式", List.of("all", "hidden", "search"),
						ymlRequired("chat.hiddenTools.mode", "all"),
						"会话工具管理模式：all=全量注入所有允许工具 / hidden=非核心工具懒加载，经 SearchExtraTools 发现 + "
								+ "ExecuteExtraTool 中转调用 / search=仅核心工具进 tools 数组，SearchTools 发现后动态装载。作为 session 创建时 toolMode 初值")
					.withSubGroup("hiddenTools", "工具管理模式"),

				// ===== chat.permissionMode（新会话默认权限模式） =====
				FieldMeta.enumField("chat.permissionMode", "chat", "全局权限模式（新会话默认）",
						List.of("default", "accept_edits", "plan", "bypass_permissions"),
						ymlRequired("chat.permissionMode", "default"),
						"新会话默认权限模式：default=按规则评估 / accept_edits=自动编辑 / plan=计划模式 / bypass_permissions=完全访问。仅作为新草稿初始值，草稿内切换不影响全局")
					.withSubGroup("permissionMode", "权限模式"),

				// ===== chat.compatibility（三开关独立控制，可任意组合） =====
				FieldMeta
					.bool("chat.compatibility.trae", "chat", "兼容 Trae 配置",
							ymlRequired("chat.compatibility.trae", false),
							"开启后读取 workspace 内 Trae 的项目级配置（.trae/rules/ 限深 3、.trae/agents/、.trae/skills/）"
									+ "并注入规则体系；同名时 yuemo 自有配置优先。切换后立即生效，无需重启")
					.withSubGroup("compatibility", "外部配置兼容"),
				FieldMeta.bool("chat.compatibility.claudeCode", "chat", "兼容 Claude Code 配置",
						ymlRequired("chat.compatibility.claudeCode", false),
						"开启后读取 workspace 内 Claude Code 的项目级配置（.claude/rules/、.claude/agents/、.claude/skills/、CLAUDE.md）"
								+ "并注入规则体系；同名时 yuemo 自有配置优先。切换后立即生效，无需重启")
					.withSubGroup("compatibility", "外部配置兼容"),
				FieldMeta
					.bool("chat.compatibility.codex", "chat", "兼容 Codex 配置",
							ymlRequired("chat.compatibility.codex", false),
							"开启后读取 workspace 内 Codex 的项目级配置（AGENTS.md）" + "并注入规则体系；同名时 yuemo 自有配置优先。切换后立即生效，无需重启")
					.withSubGroup("compatibility", "外部配置兼容"),

				// ===== chat.contentSensing =====
				FieldMeta.bool("chat.contentSensing.dynamic", "chat", "内容动态感知",
						ymlRequired("chat.contentSensing.dynamic", false),
						"开启后每个 LLM 步骤前检测 skill/agent/rules/yuemo.md/mcp 磁盘文件变化并自动 reload + 重拼提示词；默认关闭（退回仅手动 reload + 配置事件）")
					.withSubGroup("contentSensing", "内容动态感知"),

				// ===== agents =====
				FieldMeta.number("agents.defaultMaxSteps", "agents", "Agent 默认最大步数", 1, 500, 1,
						ymlRequired("agents.defaultMaxSteps", 50), "步", "Agent 定义未配置 maxSteps 时的全局默认值"),

				// ===== memory =====
				FieldMeta.bool("memory.enabled", "memory", "记忆开关", ymlDefault("memory.enabled", false),
						"关闭时记忆工具不进白名单、不执行记忆召回；开启且 embedding 可达后记忆生效（下一轮对话自动识别，无需重启）"),
				// enumValues 从领域枚举派生（合法值单一事实来源：后端白名单 + 前端下拉同源）
				FieldMeta
					.enumField("memory.storageMode", "memory", "存储范式",
							Arrays.stream(MemoryStorageMode.values()).map(MemoryStorageMode::code).toList(),
							ymlDefault("memory.storageMode", "vector"),
							"document=文档型 markdown 存储（无需嵌入模型）；vector=向量化存储（file/chroma/milvus，需嵌入模型）")
					.withSubGroup("storage", "存储与提取"),
				FieldMeta
					.enumField("memory.documentStore.format", "memory", "文档格式",
							Arrays.stream(DocumentFormat.values()).map(DocumentFormat::code).toList(),
							ymlDefault("memory.documentStore.format", "markdown"), "文档型存储的格式，当前仅支持 markdown")
					.withSubGroup("storage", "存储与提取"),
				FieldMeta
					.pathField("memory.documentStore.storePath", "memory", "文档存储目录",
							ymlDefault("memory.documentStore.storePath", DocumentStore.defaultStorePath()),
							"文档型记忆一个 .md 一个文件所在目录（修改后重启生效）")
					.withSubGroup("storage", "存储与提取"),
				FieldMeta
					.number("memory.maxExtractLength", "memory", "自动提取长度上限", 50, 10000, 50,
							ymlDefault("memory.maxExtractLength", 500), "字符", "用户输入启发式提取的长度上限，超过则跳过提取避免噪声入库")
					.withSubGroup("storage", "存储与提取"),
				FieldMeta.number("memory.compactionSummaryMaxChars", "memory", "压缩摘要记忆长度上限", 100, 10000, 50,
						ymlDefault("memory.compactionSummaryMaxChars", 800), "字符",
						"压缩摘要记忆（SESSION_SUMMARY）的内容长度上限，超限截断并附截断标记，防止压缩摘要整段入库")
					.withSubGroup("storage", "存储与提取"),
				FieldMeta
					.number("memory.maxContentLength", "memory", "单条记忆长度上限", 10, 2000, 10,
							ymlDefault("memory.maxContentLength", 100), "字符",
							"单条记忆内容的全局长度上限，超限拒绝写入返回明确错误；仅约束注入上下文的 GLOBAL/PROJECT 记忆，压缩摘要等 SESSION 类走压缩摘要长度上限")
					.withSubGroup("storage", "存储与提取"),
				FieldMeta
					.number("memory.maxActiveMemories", "memory", "记忆条数上限", 10, 500, 5,
							ymlDefault("memory.maxActiveMemories", 50), "条",
							"ACTIVE 记忆条数维持上限：蒸馏收敛后仍超限按「低分 + 久未访问」归档压回；注入上下文 = 该上限，控制每轮记忆段 token 预算")
					.withSubGroup("storage", "存储与提取"),
				FieldMeta
					.number("memory.lifecycle.archiveScoreBelow", "memory", "归档评分阈值", 0, 1, 0.05,
							ymlDefault("memory.lifecycle.archiveScoreBelow", 0.2d), "", "保留评分低于此值且闲置超时自动归档")
					.withSubGroup("lifecycle", "生命周期"),
				FieldMeta
					.number("memory.lifecycle.archiveAfterDays", "memory", "归档闲置天数", 1, 365, 1,
							ymlDefault("memory.lifecycle.archiveAfterDays", 30), "天", "超过此天数未被访问且评分低于阈值时自动归档")
					.withSubGroup("lifecycle", "生命周期"),
				FieldMeta
					.number("memory.lifecycle.purgeDeletedAfterDays", "memory", "删除清理天数", 1, 365, 1,
							ymlDefault("memory.lifecycle.purgeDeletedAfterDays", 14), "天", "软删除状态超过此天数的记忆物理清理（不可恢复）")
					.withSubGroup("lifecycle", "生命周期"),
				FieldMeta
					.number("memory.lifecycle.minImportance", "memory", "重要性豁免阈值", 0, 1, 0.05,
							ymlDefault("memory.lifecycle.minImportance", 0.9d), "", "importance >= 此值的记忆（如用户画像）永不自动归档")
					.withSubGroup("lifecycle", "生命周期"),
				// enumValues 从领域枚举派生（合法值单一事实来源：后端白名单 + 前端下拉同源）
				FieldMeta
					.enumField("memory.vectorStore.engine", "memory", "向量引擎类型",
							Arrays.stream(VectorStoreEngine.values()).map(VectorStoreEngine::code).toList(),
							ymlDefault("memory.vectorStore.engine", "file"),
							"file=本地 JSON 文件（默认）；chroma/milvus 为向量数据库，需填下方对应连接参数。切换前先探活验证，失败保留旧引擎")
					.withSubGroup("storage", "存储与提取"),
				FieldMeta
					.pathField("memory.vectorStore.storePath", "memory", "向量库持久化目录",
							ymlDefault("memory.vectorStore.storePath", VectorStoreSection.defaultStorePath()),
							"vector-store.json 所在目录（修改后重启生效）")
					.withSubGroup("storage", "存储与提取")),
				engineParamFields(),

				List.of(// ===== tools.bash =====
						FieldMeta
							.number("tools.bash.defaultTimeout", "tools", "Bash 默认超时", 1000, 600000, 1000,
									ymlRequired("tools.bash.defaultTimeout", 120_000), "ms", "Bash/PowerShell 默认执行超时")
							.withSubGroup("bash", "Bash/PowerShell"),
						FieldMeta
							.number("tools.bash.maxTimeout", "tools", "Bash 最大超时", 1000, 3600000, 1000,
									ymlRequired("tools.bash.maxTimeout", 600_000), "ms", "Bash/PowerShell 允许的最大超时上限")
							.withSubGroup("bash", "Bash/PowerShell"),
						FieldMeta
							.number("tools.bash.maxOutputBytes", "tools", "Bash 输出字节上限", 1024, 10485760, 1024,
									ymlRequired("tools.bash.maxOutputBytes", 1_048_576), "bytes",
									"Bash/PowerShell 单流(stdout/stderr)输出捕获上限")
							.withSubGroup("bash", "Bash/PowerShell"),
						FieldMeta
							.number("tools.bash.powershell.maxCommandLength", "tools", "PowerShell 命令长度上限", 100000,
									5000000, 10000, ymlRequired("tools.bash.powershell.maxCommandLength", 1_000_000),
									"字符", "PowerShell -EncodedCommand 参数长度上限，超出预检拒绝")
							.withSubGroup("bash", "Bash/PowerShell"),
						FieldMeta
							.number("tools.bash.powershell.detectTimeoutMs", "tools", "pwsh 探测超时", 500, 30000, 500,
									ymlRequired("tools.bash.powershell.detectTimeoutMs", 3000L), "ms",
									"pwsh 可用性探测超时，超时回退 powershell")
							.withSubGroup("bash", "Bash/PowerShell"),

						// ===== tools.sandbox =====
						FieldMeta
							.bool("tools.sandbox.enabled", "tools", "沙箱执行开关",
									ymlRequired("tools.sandbox.enabled", false),
									"开启后 shell 类工具（Bash/PowerShell）在 Docker 容器内隔离执行，关闭走本地进程")
							.withSubGroup("sandbox", "沙箱"),
						FieldMeta
							.string("tools.sandbox.image", "tools", "沙箱镜像",
									ymlRequired("tools.sandbox.image", "ubuntu:22.04"),
									"沙箱容器镜像（如 ubuntu:22.04 / alpine:3.20），首次使用自动拉取")
							.withSubGroup("sandbox", "沙箱"),
						FieldMeta
							.string("tools.sandbox.workspaceRoot", "tools", "容器内工作区根目录",
									ymlRequired("tools.sandbox.workspaceRoot", "/workspace"),
									"宿主机 workspace cwd 整体挂载到容器内的根目录")
							.withSubGroup("sandbox", "沙箱"),

						// ===== tools.common =====
						FieldMeta
							.number("tools.common.maxOutputLength", "tools", "工具输出截断阈值", 1000, 100000, 500,
									ymlRequired("tools.common.maxOutputLength", 10_000), "字符",
									"所有 CodingTool 输出回传 LLM 前的最终截断阈值")
							.withSubGroup("common", "通用"),

						// ===== tools.read =====
						FieldMeta
							.number("tools.read.maxLines", "tools", "最大读取行数", 100, 100000, 100,
									ymlRequired("tools.read.maxLines", 2000), "行", "Read 工具单次最大读取行数")
							.withSubGroup("read", "文件读取"),
						FieldMeta
							.number("tools.read.pdf.maxPages", "tools", "PDF 最大页数", 1, 500, 1,
									ymlRequired("tools.read.pdf.maxPages", 20), "页", "Read 工具 PDF 读取最大页数")
							.withSubGroup("read", "文件读取"),
						FieldMeta
							.number("tools.read.pdf.maxSizeBytes", "tools", "PDF 最大字节", 1048576, 524288000, 1048576,
									ymlRequired("tools.read.pdf.maxSizeBytes", 52_428_800L), "bytes",
									"Read 工具 PDF 文件最大字节")
							.withSubGroup("read", "文件读取"),

						// ===== tools.subagent =====
						FieldMeta
							.number("tools.subagent.timeoutMinutes", "tools", "子 Agent 超时", 0, 480, 5,
									ymlRequired("tools.subagent.timeoutMinutes", 10), "分钟", "子 Agent 执行超时，0=不超时")
							.withSubGroup("subagent", "子 Agent"),
						FieldMeta
							.number("tools.subagent.maxDepth", "tools", "子 Agent 最大深度", 0, 10, 1,
									ymlRequired("tools.subagent.maxDepth", 1), "层", "子 Agent 嵌套调用最大深度（安全约束）")
							.withSubGroup("subagent", "子 Agent"),
						FieldMeta
							.number("tools.subagent.descriptionLogMaxLength", "tools", "子 Agent 描述日志长度", 10, 500, 10,
									ymlRequired("tools.subagent.descriptionLogMaxLength", 50), "字符",
									"InvokeAgentTool 日志中子 agent 描述截断长度")
							.withSubGroup("subagent", "子 Agent"),

						// ===== tools.fileEdit =====
						FieldMeta
							.number("tools.fileEdit.maxFileSizeBytes", "tools", "FileEdit 文件上限", 1024, 104857600, 1024,
									ymlRequired("tools.fileEdit.maxFileSizeBytes", 5_242_880L), "bytes",
									"FileEdit 工具可编辑文件的最大字节")
							.withSubGroup("fileEdit", "文件编辑"),

						// ===== tools.fileWrite =====
						FieldMeta
							.number("tools.fileWrite.maxSize", "tools", "FileWrite 字符上限", 1000, 100000000, 1000,
									ymlRequired("tools.fileWrite.maxSize", 10_000_000), "字符", "FileWrite 工具单次写入字符上限")
							.withSubGroup("fileWrite", "文件写入"),
						FieldMeta
							.number("tools.fileWrite.structuredContentLimit", "tools", "结构化内容字节上限", 1024, 10485760,
									1024, ymlRequired("tools.fileWrite.structuredContentLimit", 1_048_576), "bytes",
									"FileWrite structured content 序列化字节上限")
							.withSubGroup("fileWrite", "文件写入"),
						FieldMeta
							.number("tools.fileWrite.structuredContentLineLimit", "tools", "结构化内容行数上限", 100, 50000, 100,
									ymlRequired("tools.fileWrite.structuredContentLineLimit", 1000), "行",
									"FileWrite structured content 行数上限")
							.withSubGroup("fileWrite", "文件写入"),

						// ===== tools.workflow =====
						FieldMeta
							.number("tools.workflow.maxScriptLength", "tools", "Workflow 脚本上限", 1024, 10485760, 1024,
									ymlRequired("tools.workflow.maxScriptLength", 524_288), "bytes",
									"Workflow 工具接受的最大脚本字节")
							.withSubGroup("workflow", "Workflow"),

						// ===== tools.skill =====
						FieldMeta
							.number("tools.skill.timeoutSeconds", "tools", "Skill 脚本超时", 5, 300, 5,
									ymlRequired("tools.skill.timeoutSeconds", 30), "s", "skill 脚本执行超时，超时中断并返回错误")
							.withSubGroup("skill", "Skill"),
						FieldMeta
							.number("tools.skill.maxNameLength", "tools", "Skill 名称最大长度", 10, 200, 1,
									ymlRequired("tools.skill.maxNameLength", 64), "字符", "skill 名称最大长度，超出拒绝注册")
							.withSubGroup("skill", "Skill"),
						FieldMeta
							.number("tools.skill.maxDescriptionLength", "tools", "Skill 描述最大长度", 100, 10000, 100,
									ymlRequired("tools.skill.maxDescriptionLength", 1024), "字符", "skill 描述最大长度，超出截断")
							.withSubGroup("skill", "Skill"),
						FieldMeta.number("tools.skill.fileLimit", "tools", "Skill 采样文件数上限", 1, 100, 1,
								ymlRequired("tools.skill.fileLimit", 10), "个", "SkillTool 附属文件采样上限，执行时取前 N 个文件名（不读内容）")
							.withSubGroup("skill", "Skill"),
						FieldMeta
							.number("tools.skill.sampleDepth", "tools", "Skill 采样遍历深度", 1, 10, 1,
									ymlRequired("tools.skill.sampleDepth", 3), "层",
									"SkillTool 附属文件采样时 Files.walk 递归深度，避免深层嵌套（如 node_modules）耗时过长")
							.withSubGroup("skill", "Skill"),

						// ===== tools.report =====
						FieldMeta
							.number("tools.report.maxFindings", "tools", "Report 最大发现数", 1, 200, 1,
									ymlRequired("tools.report.maxFindings", 32), "条", "ReportFindingsTool 最大发现数，超出截断")
							.withSubGroup("report", "Report"),

						// ===== tools.web.search（WEB 段，独立 tab） =====
						FieldMeta
							.enumField("tools.web.search.provider", "web", "搜索 Provider",
									List.of("searxng", "bocha", "anysearch"),
									ymlRequired("tools.web.search.provider", "anysearch"),
									"Web 搜索 provider 单选，失败统一降级到 Mega")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.number("tools.web.search.timeoutMs", "web", "搜索 HTTP 超时", 3000, 60000, 1000,
									ymlRequired("tools.web.search.timeoutMs", 15000), "ms", "WebSearch HTTP 调用超时")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.number("tools.web.search.defaultCount", "web", "默认结果数", 1, 50, 1,
									ymlRequired("tools.web.search.defaultCount", 8), "条", "WebSearch 默认返回结果数")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.number("tools.web.search.connectTimeoutCapMs", "web", "搜索连接超时上限", 1000, 60000, 1000,
									ymlRequired("tools.web.search.connectTimeoutCapMs", 10_000), "ms", "搜索引擎连接阶段超时上限")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.string("tools.web.search.bocha.apiKey", "web", "博查 API Key",
									ymlDefault("tools.web.search.bocha.apiKey", (String) null),
									"博查搜索 API Key（留空走环境变量 BOCHA_API_KEY）")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.string("tools.web.search.bocha.baseUrl", "web", "博查 API 端点",
									ymlRequired("tools.web.search.bocha.baseUrl",
											"https://api.bochaai.com/v1/web-search"),
									"博查搜索 API 端点")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.string("tools.web.search.anysearch.apiKey", "web", "AnySearch API Key",
									ymlDefault("tools.web.search.anysearch.apiKey", (String) null),
									"AnySearch 统一搜索 API Key（留空走环境变量 ANYSEARCH_API_KEY 或匿名低配额）")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.string("tools.web.search.anysearch.baseUrl", "web", "AnySearch API 端点",
									ymlRequired("tools.web.search.anysearch.baseUrl",
											"https://api.anysearch.com/v1/search"),
									"AnySearch 统一搜索 API 端点")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.string("tools.web.search.searxng.baseUrl", "web", "SearXNG 实例地址",
									ymlDefault("tools.web.search.searxng.baseUrl", (String) null),
									"自部署 SearXNG 实例地址（如 http://localhost:8088），留空表示未启用")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.number("tools.web.search.mega.perEngineCount", "web", "单引擎结果数", 1, 50, 1,
									ymlRequired("tools.web.search.mega.perEngineCount", 10), "条",
									"Mega 聚合时每个引擎请求的结果数，聚类去重后再按 defaultCount 截断")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.number("tools.web.search.mega.aggregateTimeoutSeconds", "web", "Mega 聚合超时", 5, 120, 5,
									ymlRequired("tools.web.search.mega.aggregateTimeoutSeconds", 30L), "s",
									"Mega 多引擎并行聚合整体等待超时")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.number("tools.web.search.antiCrawl.delayMinMs", "web", "防反爬延迟下限", 0, 10000, 100,
									ymlRequired("tools.web.search.antiCrawl.delayMinMs", 0), "ms", "请求前随机延迟下限")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.number("tools.web.search.antiCrawl.delayMaxMs", "web", "防反爬延迟上限", 0, 10000, 100,
									ymlRequired("tools.web.search.antiCrawl.delayMaxMs", 0), "ms",
									"请求前随机延迟上限，0=禁用延迟（须 ≥ delayMinMs）")
							.withSubGroup("webSearch", "Web 搜索"),
						FieldMeta
							.number("tools.web.search.health.intervalMs", "web", "探针周期", 10000, 600000, 10000,
									ymlRequired("tools.web.search.health.intervalMs", 60_000L), "ms",
									"provider 健康探针周期（SearXNG/Bocha）")
							.withSubGroup("webSearch", "Web 搜索"),

						// ===== tools.web.fetch（WEB 段，独立 tab） =====
						FieldMeta
							.number("tools.web.fetch.timeoutMs", "web", "抓取 HTTP 超时", 5000, 120000, 1000,
									ymlRequired("tools.web.fetch.timeoutMs", 30000), "ms", "WebFetch HTTP 调用超时")
							.withSubGroup("webFetch", "Web 抓取"),
						FieldMeta.number("tools.web.fetch.maxBytes", "web", "抓取最大字节", 102400, 52428800, 102400,
								ymlRequired("tools.web.fetch.maxBytes", 5_242_880L), "bytes", "WebFetch 响应体最大字节数，超出截断")
							.withSubGroup("webFetch", "Web 抓取"),
						FieldMeta.number("tools.web.fetch.connectTimeoutCapMs", "web", "抓取连接超时上限", 1000, 60000, 1000,
								ymlRequired("tools.web.fetch.connectTimeoutCapMs", 10_000), "ms", "WebFetch 连接阶段超时上限")
							.withSubGroup("webFetch", "Web 抓取"),
						FieldMeta
							.enumField("tools.web.fetch.filter.defaultStrategy", "web", "默认过滤策略",
									List.of("none", "pruning", "bm25"),
									ymlRequired("tools.web.fetch.filter.defaultStrategy", "none"),
									"LLM 未显式传 filter 时的兜底策略：none 不过滤 / pruning 启发式剪枝 / bm25 相关性过滤")
							.withSubGroup("webFetchFilter", "内容过滤"),
						FieldMeta
							.number("tools.web.fetch.filter.pruning.threshold", "web", "剪枝评分阈值", 0, 5, 0.05,
									ymlRequired("tools.web.fetch.filter.pruning.threshold", 0.48), "分",
									"复合评分阈值（fixed 阈值下低于即删除），调低保留更多内容")
							.withSubGroup("webFetchFilter", "内容过滤"),
						FieldMeta
							.enumField("tools.web.fetch.filter.pruning.thresholdType", "web", "剪枝阈值类型",
									List.of("fixed", "dynamic"),
									ymlRequired("tools.web.fetch.filter.pruning.thresholdType", "fixed"),
									"fixed 用固定阈值；dynamic 按标签重要度/文本占比/链接占比动态调整")
							.withSubGroup("webFetchFilter", "内容过滤"),
						FieldMeta
							.number("tools.web.fetch.filter.pruning.minWordThreshold", "web", "剪枝最小词数", 0, 1000, 1,
									ymlRequired("tools.web.fetch.filter.pruning.minWordThreshold", 0), "词",
									"词数低于该值的节点直接删除，0=不启用")
							.withSubGroup("webFetchFilter", "内容过滤"),
						FieldMeta.number("tools.web.fetch.filter.bm25.threshold", "web", "BM25 相关度阈值", 0, 10, 0.1,
								ymlRequired("tools.web.fetch.filter.bm25.threshold", 1.0), "分", "BM25 相关度阈值，调高保留更相关的段落")
							.withSubGroup("webFetchFilter", "内容过滤"),
						FieldMeta
							.number("tools.web.fetch.filter.bm25.topK", "web", "BM25 保留分块数", 1, 100, 1,
									ymlRequired("tools.web.fetch.filter.bm25.topK", 10), "块", "BM25 最多保留的分块数，防合并后过大")
							.withSubGroup("webFetchFilter", "内容过滤"),
						FieldMeta.number("tools.web.fetch.filter.maxFitChars", "web", "fit 输出字符上限", 1000, 200000, 1000,
								ymlRequired("tools.web.fetch.filter.maxFitChars", 20_000), "字符", "过滤生效时输出字符上限，超出截断并标记")
							.withSubGroup("webFetchFilter", "内容过滤"),

						// ===== mcp 全局参数 =====
						FieldMeta.bool("mcp.enabled", "mcp", "MCP 总开关", ymlRequired("mcp.enabled", true),
								"false 时跳过 MCP 初始化"),
						FieldMeta.number("mcp.defaultTimeoutMs", "mcp", "MCP 请求超时", 1000, 300000, 1000,
								ymlRequired("mcp.defaultTimeoutMs", 30_000L), "ms", "MCP 客户端默认请求超时"),
						FieldMeta.number("mcp.defaultInitTimeoutMs", "mcp", "MCP 初始化超时", 5000, 120000, 1000,
								ymlRequired("mcp.defaultInitTimeoutMs", 20_000L), "ms", "MCP 客户端 initialize 超时"),
						FieldMeta
							.number("mcp.oauth.stateTtlMinutes", "mcp", "OAuth state 有效期", 1, 120, 1,
									ymlRequired("mcp.oauth.stateTtlMinutes", 10L), "分钟",
									"OAuth state 参数有效期，过期拒绝回调（CSRF 防护）")
							.withSubGroup("oauth", "OAuth"),
						FieldMeta
							.number("mcp.oauth.http.connectTimeoutSeconds", "mcp", "OAuth 连接超时", 1, 120, 1,
									ymlRequired("mcp.oauth.http.connectTimeoutSeconds", 15L), "s",
									"OAuth token 交换 WebClient 连接超时")
							.withSubGroup("oauth", "OAuth"),
						FieldMeta
							.number("mcp.oauth.http.readTimeoutSeconds", "mcp", "OAuth 读取超时", 5, 300, 5,
									ymlRequired("mcp.oauth.http.readTimeoutSeconds", 30L), "s",
									"OAuth token 交换 WebClient 读取超时")
							.withSubGroup("oauth", "OAuth")));
	}

	/** 引擎连接参数字段：由各引擎模块 paramSchema 数据驱动（新增引擎零 metadata 改动） */
	private List<FieldMeta> engineParamFields() {
		List<FieldMeta> fields = new ArrayList<>();
		for (MemoryStoreEngineModule module : engines.all()) {
			for (EngineParamMeta param : module.paramSchema()) {
				String path = "memory.vectorStore.engineParams." + module.engine().code() + "." + param.key();
				fields.add(FieldMeta
					.string(path, "memory", param.label(), ymlDefault(path, param.defaultValue()), param.desc())
					.withSubGroup("storage", "存储与提取"));
			}
		}
		return fields;
	}

	/** 按序拼接多段字段列表（List.of 字面量中间插入数据驱动段落用） */
	private static List<FieldMeta> joinFields(List<FieldMeta>... parts) {
		List<FieldMeta> all = new ArrayList<>();
		for (List<FieldMeta> part : parts) {
			all.addAll(part);
		}
		return List.copyOf(all);
	}

	/**
	 * 返回指定 group 的 FieldMeta（供按段 GET 接口返回该段元数据、按段 PATCH 校验过滤）。
	 * <p>
	 * group 为 null 或空字符串时返回空列表（model/workspaces 段无标量字段元数据）。
	 * </p>
	 * @param group FieldMeta 的 group 名（如 "chat"/"tools"/"mcp"/"agents"/"appearance"）
	 * @return 该 group 的 FieldMeta 列表（顺序与 {@link #all()} 一致）
	 */
	public List<FieldMeta> byGroup(String group) {
		if (group == null || group.isEmpty()) {
			return List.of();
		}
		return all().stream().filter(m -> group.equals(m.group())).toList();
	}

	/**
	 * 按 camelCase 点分路径从 yml 默认值 JSON 树取节点；找不到或节点为 null/missing 时返回 null。
	 * <p>
	 * 路径如 {@code chat.ask.timeoutSeconds}，逐段进入 JSON 对象取子节点。
	 * </p>
	 * @param path 字段路径（camelCase 点分，与 FieldMeta.path 一致）
	 * @return 对应 JsonNode；yml 缺失、路径不存在或值为 null 时返回 null
	 */
	private JsonNode findYmlDefault(String path) {
		JsonNode node = ymlDefaults;
		for (String segment : path.split("\\.")) {
			if (node == null || !node.isObject()) {
				return null;
			}
			node = node.get(segment);
		}
		return (node == null || node.isNull()) ? null : node;
	}

	/**
	 * yml 默认值取值（<b>可选</b>字段）：命中返回 yml 值，缺失回退 {@code fallback}。
	 * <p>
	 * 仅用于两类字段：真·可空字段（{@code fallback} 显式传 {@code null}，如
	 * preserveRecentTokens/apiKey/sinkBufferSize）与纯代码兜底段（theme、memory 段——记忆段 metadata 路径与
	 * yml 新结构不一致，不参与 fail-fast）。
	 * </p>
	 * @param path 字段路径（camelCase 点分，与 FieldMeta.path 一致）
	 * @param fallback yml 缺失时的兜底默认值（同时决定返回类型 T）
	 * @return yml 默认值或 fallback（按调用点期望的 T 推断）
	 */
	private <T> T ymlDefault(String path, T fallback) {
		JsonNode node = findYmlDefault(path);
		return node == null ? fallback : convert(node, fallback);
	}

	/**
	 * yml 默认值取值（<b>必填</b>字段）：命中返回 yml 值，缺失记录到 {@link #missingRequired}， 由
	 * {@link #verifyRequiredYml()} 启动时一次性抛出。
	 * <p>
	 * ponytail: {@code fallback} 仅用于编译期推断 T 与「必填」标记，其值不会被返回——已声明必填则默认值以 yml 为
	 * 单一来源，缺失直接启动失败，杜绝「同源默认写第二遍」导致的漂移。真可选字段请用 {@link #ymlDefault(String, Object)} 显式传
	 * {@code null}。
	 * </p>
	 * @param path 字段路径（camelCase 点分，与 FieldMeta.path 一致）
	 * @param fallback 仅作类型标记（不会被返回）
	 * @return yml 默认值（必填，缺失则计入启动失败列表）
	 */
	private <T> T ymlRequired(String path, T fallback) {
		JsonNode node = findYmlDefault(path);
		if (node == null) {
			missingRequired.add(path);
			return fallback;
		}
		return convert(node, fallback);
	}

	/** 把 JsonNode 转换为调用点期望的 Java 类型（布尔/整数/浮点/字符串/字符串列表） */
	@SuppressWarnings("unchecked")
	private <T> T convert(JsonNode node, T fallback) {
		if (node.isBoolean()) {
			return (T) (Boolean) node.asBoolean();
		}
		if (node.isIntegralNumber()) {
			return (T) (Long) node.asLong();
		}
		if (node.isNumber()) {
			return (T) (Double) node.asDouble();
		}
		if (node.isString()) {
			return (T) node.asString();
		}
		if (node.isArray()) {
			List<String> list = new ArrayList<>();
			for (JsonNode item : node) {
				if (item.isTextual()) {
					list.add(item.asText());
				}
			}
			return (T) list;
		}
		return fallback;
	}

	/**
	 * 启动时一次性覆盖校验：触发 {@link #all()} 使声明了 {@link #ymlRequired(String, Object)} 的字段自检，
	 * 缺失项汇总后一次性抛异常，便于一份启动日志看清全部缺 key。
	 * <p>
	 * 仅对「yml 路径对齐且必填」的字段生效；theme/memory 段与可空字段不参与，保持现状兜底。
	 * </p>
	 */
	private void verifyRequiredYml() {
		all();
		if (missingRequired.isEmpty()) {
			return;
		}
		throw new IllegalStateException("yml 配置错误：缺少必填默认字段 " + missingRequired
				+ "，请在 application.yml 的 yuemo.* 段配置（默认值以 yml 为单一来源，缺失启动即失败便于定位）");
	}

}
