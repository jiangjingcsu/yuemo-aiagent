package com.yuemo.ai.chat.infrastructure.layout;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 工作区路径布局（集中管理所有系统级路径解析）。
 * <p>
 * 遵循 CLAUDE.md 第 7 条"路径解析集中管理"规则： 外部代码不得自行拼接路径字符串，必须通过此类的专用方法获取 Path。
 * </p>
 * <p>
 * 路径定位采用"双 key"策略，对齐 DDD "聚合根间只引用标识"原则：
 * </p>
 * <ul>
 * <li><b>运行时数据路径</b>（events.jsonl/meta.json/snapshots/todos 等）-- 以 workspace 的 cwd 为
 * key，经 {@link WorkspaceDirNaming#sanitize} 转义后放在
 * {@code ~/.yuemoagent/projects/<sanitize(cwd)>/} 下。 命名规则归属 workspace 聚合（domain
 * 层），本类仅负责拼接路径骨架。目录名可读且与 cwd 绑定。</li>
 * <li><b>项目级配置路径</b>（{@code <cwd>/.yuemoagent/agents|skills|rules} 等）-- 以 cwd 为 key，
 * 因为这些是用户在项目根目录下手动维护的配置文件，必须按 cwd 定位。</li>
 * </ul>
 * <p>
 * 路径结构：
 * </p>
 * <pre>
 * ~/.yuemoagent/                              全局基础目录（用户级）
 * ├── Yuemo.md                               全局根规则文件（独立于 rules，由 YuemoMdLoader 加载；
 * │                                          对所有 workspace 共享；与项目级 &lt;cwd&gt;/Yuemo.md 对称）
 * ├── settings.json                          用户级业务配置（provider/apiKey/models + 工具超时/压缩/MCP 全局参数等）
 * ├── context.json                           用户级运行时上下文（lastCwd/currentWorkspaceId/currentSessionId）
 * ├── workspaces.json                        用户级 workspace 列表（id/name/cwd/additionalDirs）
 * ├── mcp.json                               用户级 MCP server 配置（servers + security.checkCommand）
 * ├── mcp-auth.json                          用户级 MCP OAuth 凭证（tokens + clientInfo，阶段 5）
 * ├── agents/                                用户级全局 Agent 配置目录
 * ├── skills/                                用户级全局 Skill 配置目录
 * ├── rules/                                 用户级全局 Rule 配置目录（由 RuleFileLoader 加载，与 Yuemo.md 分离）
 * ├── workflows/                             用户级全局预定义工作流目录
 * └── projects/                              所有项目运行时数据
 *     └── &lt;sanitize(cwd)&gt;/                   项目目录（基于 workspace.cwd 转义命名，由 WorkspaceDirNaming 决定规则）
 *         ├── workflows/                     项目级工作流目录（脚本持久化 + 项目级预定义工作流）
 *         └── &lt;sessionId&gt;/                   会话独立目录（主/子 session 全部文件收敛于此，删除时递归删一个目录）
 *             ├── events.jsonl               会话事件文件（纯追加：durable SessionEvent 行）
 *             ├── audio.jsonl                会话音频事件文件（纯追加，独立回放）
 *             ├── meta.json                  会话元信息文件（覆盖式：title/status）
 *             ├── todos.json                 会话 todo 文件（LLM 通过 TodoWrite 工具维护）
 *             ├── tool-output/               工具大输出外置文件（按需创建）
 *             ├── snapshots/                 快照目录（Edit/Write 操作前的文件备份，按 session 物理隔离）
 *             ├── tts-audio/                 TTS 合成音频目录（按需创建）
 *             ├── media/                     会话媒体目录（本地图片字节文件，data URL 落盘）
 *             └── subagents/                 子 Agent 会话目录（结构同主 session，支持多级嵌套）
 *
 * &lt;cwd&gt;/.yuemoagent/                          项目级配置目录（与全局根目录名统一，仅放用户手动维护的配置）
 * ├── agents/                                项目级 Agent 配置
 * ├── skills/                                项目级 Skill 配置
 * ├── rules/                                 项目级规则文件（由 RuleFileLoader 加载，与 Yuemo.md 分离）
 * └── plans/                                 项目级计划文件
 *
 * &lt;cwd&gt;/Yuemo.md                              项目根规则文件（对齐 CLAUDE.md 的位置，放在项目根目录；
 *                                            独立于 .yuemoagent/rules/，由 YuemoMdLoader 加载）
 * </pre>
 *
 * <p>
 * classpath 内置资源（打包在 jar 内，由各 Loader 启动时一次性加载；不可运行时覆盖）：
 * </p>
 * <pre>
 * classpath:/agents/*.md                       内置 Agent 定义（AgentDefinitionLoader.loadBuiltin）
 *                                              对齐用户级 ~/.yuemoagent/agents/ 与项目级 &lt;cwd&gt;/.yuemoagent/agents/
 * classpath*:skills/{skill-name}/SKILL.md     内置 Skill 定义（SkillScanner.scanClasspath）
 *                                              对齐用户级 ~/.yuemoagent/skills/ 与项目级 &lt;cwd&gt;/.yuemoagent/skills/
 * classpath:tools/{ToolName}/description.md   工具描述（FileBasedToolRepository 启动时按工具名加载并缓存）
 * classpath:tools/{ToolName}/inputschema.json 工具输入 Schema（FileBasedToolRepository 启动时按工具名加载并缓存）
 * </pre>
 */
public final class WorkspaceLayout {

	/**
	 * 基础目录名（全局与项目级统一）
	 */
	private static final String BASE_DIR_NAME = ".yuemoagent";

	/**
	 * projects 目录名
	 */
	private static final String PROJECTS_DIR_NAME = "projects";

	/**
	 * agents 目录名（用户级全局 Agent 配置）
	 */
	private static final String AGENTS_DIR_NAME = "agents";

	/**
	 * skills 目录名（用户级全局 Skill 配置）
	 */
	private static final String SKILLS_DIR_NAME = "skills";

	/**
	 * rules 目录名（项目级规则文件）
	 */
	private static final String RULES_DIR_NAME = "rules";

	/**
	 * 规则文件扩展名（规则目录下加载 {@code *.md}，{@link RuleDefinition#name()} 仅含文件名不含扩展名， 拼装展示路径时需还原）
	 */
	private static final String RULE_FILE_EXT = ".md";

	/**
	 * settings.json 文件名（用户级聊天配置：provider/apiKey/models）
	 */
	private static final String SETTINGS_FILE_NAME = "settings.json";

	/**
	 * context.json 文件名（用户级运行时上下文：lastCwd/currentWorkspaceId/currentSessionId）
	 * <p>
	 * 原 preferences.json，因 theme/trustedWorkspaces 迁入 settings.json 后，
	 * 剩余字段均为运行时状态指针而非用户偏好，改名以贴合实际语义。
	 * </p>
	 */
	private static final String CONTEXT_FILE_NAME = "context.json";

	/**
	 * workspaces.json 文件名（用户级 workspace 列表）
	 */
	private static final String WORKSPACES_FILE_NAME = "workspaces.json";

	/**
	 * mcp.json 文件名（用户级 MCP server 配置：servers + security）
	 */
	private static final String MCP_CONFIG_FILE_NAME = "mcp.json";

	/**
	 * mcp-auth.json 文件名（用户级 MCP OAuth 凭证：tokens + clientInfo）
	 */
	private static final String MCP_AUTH_FILE_NAME = "mcp-auth.json";

	/**
	 * permissions.json 文件名（权限规则配置：allow/deny/ask 规则列表）
	 * <p>
	 * 用户级（~/.yuemoagent/permissions.json）与项目级（&lt;cwd&gt;/.yuemoagent/permissions.json）共用同名文件，
	 * 与 settings.json/mcp.json 平级。由 {@code PermissionConfigLoader} 加载。
	 * </p>
	 */
	private static final String PERMISSIONS_FILE_NAME = "permissions.json";

	/**
	 * 会话级 todo 文件名（LLM 通过 TodoWrite 工具维护的任务清单，按 session 隔离）
	 */
	private static final String TODOS_FILE_NAME = "todos.json";

	/**
	 * 子 Agent 事件目录名（对齐 Claude Code 的 subagents/ 子目录，挂在父会话目录下）
	 */
	private static final String SUBAGENTS_DIR_NAME = "subagents";

	/**
	 * 项目根规则文件名（对齐 CLAUDE.md 的位置，放在项目根目录）
	 */
	private static final String YUEMO_MD_NAME = "Yuemo.md";

	/**
	 * 会话事件文件名（纯追加：durable SessionEvent 行）
	 */
	private static final String EVENTS_FILE_NAME = "events.jsonl";

	/**
	 * 会话音频事件文件名（纯追加：durable 音频 SessionEvent 行，独立回放）
	 */
	private static final String AUDIO_FILE_NAME = "audio.jsonl";

	/**
	 * 会话元信息文件名（覆盖式：title/status）
	 */
	private static final String META_FILE_NAME = "meta.json";

	/**
	 * workflows 目录名（项目级 + 全局共用，对齐 5.0 WorkflowTool 协议）
	 */
	private static final String WORKFLOWS_DIR_NAME = "workflows";

	/**
	 * workflow 运行目录名（项目级 + 全局共用，存放 journal/state.json）
	 */
	private static final String WORKFLOW_RUNS_DIR_NAME = "workflow-runs";

	/**
	 * 工作流脚本文件扩展名（对齐 Claude Code Workflow 协议，脚本为 JavaScript）
	 */
	private static final String WORKFLOW_SCRIPT_EXT = ".js";

	/**
	 * 项目级 plans 目录名（plan agent 写入计划文件的目录）
	 */
	private static final String PLANS_DIR_NAME = "plans";

	/**
	 * 快照目录名（项目级，存放 Edit/Write 操作前的文件备份）
	 */
	private static final String SNAPSHOTS_DIR_NAME = "snapshots";

	/**
	 * 工具输出外置目录名（项目级，存放超阈值工具输出的完整内容文件）
	 */
	private static final String TOOL_OUTPUT_DIR_NAME = "tool-output";

	/**
	 * 全局日志目录名（调试/审计日志根目录，所有 workspace 共享）
	 */
	private static final String LOGS_DIR_NAME = "logs";

	/**
	 * LLM HTTP 流量日志子目录名（按 turn 聚合的请求/响应 body 审计）
	 */
	private static final String LLM_HTTP_LOGS_DIR_NAME = "llm-http";

	/**
	 * LLM HTTP 流量日志文件名前缀（日志按日期分文件：{@code llm-http-<yyyyMMdd>.log}）
	 */
	private static final String LLM_HTTP_LOG_FILE_PREFIX = "llm-http";

	/**
	 * 额外日志子目录名（用户自定义审计日志，与 llm-http 同级：{@code logs/extra-log/}）
	 */
	private static final String EXTRA_LOG_DIR_NAME = "extra-log";

	/**
	 * 额外日志文件名前缀（与 llm-http 各自独立子目录下按日期分文件：{@code extra-log/extra-<yyyyMMdd>.log}）
	 */
	private static final String EXTRA_LOG_FILE_PREFIX = "extra";

	/**
	 * 审计日志文件名扩展名
	 */
	private static final String LOG_FILE_EXT = ".log";

	/**
	 * 审计日志文件名日期格式（与项目事件目录 {@code yyyyMMdd} 风格一致）
	 */
	private static final DateTimeFormatter LOG_FILE_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd");

	/**
	 * 全局审计日志目标：子目录（可为 null 表示直接落在 {@code logs/} 根下）+ 文件名前缀。
	 * <p>
	 * 由 {@link #logFile(LogTarget, LocalDate)} 解析为实际文件路径，统一供异步日志执行器使用。
	 * </p>
	 */
	public record LogTarget(String subDir, String prefix) {

		/** 通用额外日志：{@code ~/.yuemoagent/logs/extra-log/extra-<日期>.log}（与 llm-http 同级目录） */
		public static final LogTarget EXTRA = new LogTarget(EXTRA_LOG_DIR_NAME, EXTRA_LOG_FILE_PREFIX);

		/** LLM HTTP 流量日志：{@code ~/.yuemoagent/logs/llm-http/llm-http-<日期>.log} */
		public static final LogTarget LLM_HTTP = new LogTarget(LLM_HTTP_LOGS_DIR_NAME, LLM_HTTP_LOG_FILE_PREFIX);

	}

	/**
	 * TTS 音频目录名（会话级，存放 TTS 等合成音频文件）
	 */
	private static final String TTS_AUDIO_DIR_NAME = "tts-audio";

	/**
	 * 会话媒体目录名（本地图片字节文件收敛于此，等价设计文档的 &lt;sid&gt;.media/）
	 */
	private static final String MEDIA_DIR_NAME = "media";

	/**
	 * Trae 配置目录名（外部工具配置兼容读取）
	 */
	private static final String TRAE_DIR_NAME = ".trae";

	/**
	 * Claude Code 配置目录名（外部工具配置兼容读取）
	 */
	private static final String CLAUDE_DIR_NAME = ".claude";

	/**
	 * Claude Code 根指令文件名（对齐 Yuemo.md 的位置，放在项目根目录）
	 */
	private static final String CLAUDE_MD_NAME = "CLAUDE.md";

	/**
	 * Codex 根指令文件名（对齐 Yuemo.md 的位置，放在项目根目录）
	 */
	private static final String AGENTS_MD_NAME = "AGENTS.md";

	/**
	 * 飞书绑定文件名（会话->项目目录绑定 + (会话,用户)->会话映射，见 {@code LarkBindingStore} JSON 实现）
	 */
	private static final String LARK_BINDINGS_FILE_NAME = "lark-bindings.json";

	private static Path BASE_DIR = resolveAndEnsureBaseDir();

	private WorkspaceLayout() {
		// 工具类，禁止实例化
	}

	/**
	 * 全局基础目录：~/.yuemoagent
	 */
	public static Path baseDir() {
		return BASE_DIR;
	}

	/**
	 * 仅供测试隔离使用：重置全局基础目录。
	 * <p>
	 * {@link #BASE_DIR} 与全局/项目级配置路径均在类加载期静态绑定。测试若只需设置 {@code yuemoagent.baseDir} 系统属性，一旦
	 * {@link WorkspaceLayout} 在同 JVM 中已被其它测试/代码 触发类加载，重定向即失效，测试数据会落盘到真实
	 * {@code ~/.yuemoagent}（曾污染真实 settings.json）。本方法让测试显式锚定基础目录，不依赖"类加载前设置属性"的脆弱时序。
	 * </p>
	 * <p>
	 * 生产代码禁止调用（生产环境 BASE_DIR 一经类加载即固定）。无并发保护，仅用于单线程测试场景。
	 * </p>
	 * @param baseDir 测试专用基础目录
	 */
	public static void resetBaseDirForTest(Path baseDir) {
		BASE_DIR = baseDir;
	}

	/**
	 * 所有项目运行时数据目录：~/.yuemoagent/projects
	 * <p>
	 * 每个子目录对应一个项目（目录名由 {@link WorkspaceDirNaming#sanitize} 转义 cwd 得到）， 含会话 jsonl、
	 * tool-output、snapshots 等。供 {@code ToolOutputCleanup} 等定时任务遍历所有项目做 retention 扫描。
	 * </p>
	 */
	public static Path projectsDir() {
		return BASE_DIR.resolve(PROJECTS_DIR_NAME);
	}

	/**
	 * 项目级基础目录：&lt;cwd&gt;/.yuemoagent
	 * <p>
	 * 与全局 {@link #baseDir()} 使用相同的目录名（.yuemoagent）， 支持同时加载全局（~ 下）和项目级（cwd 下）的
	 * agents/skills/rules 等配置。
	 * </p>
	 * @param cwd 工作目录路径
	 */
	public static Path projectBaseDir(Path cwd) {
		if (cwd == null) {
			throw new IllegalArgumentException("cwd 不能为空");
		}
		return cwd.resolve(BASE_DIR_NAME);
	}

	/**
	 * 全局 Agent 配置目录：~/.yuemoagent/agents
	 */
	public static Path agentsDir() {
		return baseDir().resolve(AGENTS_DIR_NAME);
	}

	/**
	 * 用户级 Skill 配置目录：~/.yuemoagent/skills
	 */
	public static Path userSkillsDir() {
		return baseDir().resolve(SKILLS_DIR_NAME);
	}

	/**
	 * 用户级 Rules 配置目录：~/.yuemoagent/rules
	 */
	public static Path rulesDir() {
		return baseDir().resolve(RULES_DIR_NAME);
	}

	/**
	 * 项目级 Agent 目录：&lt;cwd&gt;/.yuemoagent/agents
	 */
	public static Path projectAgentsDir(Path cwd) {
		return projectBaseDir(cwd).resolve(AGENTS_DIR_NAME);
	}

	/**
	 * 项目级 Skill 目录：&lt;cwd&gt;/.yuemoagent/skills
	 */
	public static Path projectSkillsDir(Path cwd) {
		return projectBaseDir(cwd).resolve(SKILLS_DIR_NAME);
	}

	/**
	 * 项目级 rules 目录：&lt;cwd&gt;/.yuemoagent/rules
	 */
	public static Path projectRulesDir(Path cwd) {
		return projectBaseDir(cwd).resolve(RULES_DIR_NAME);
	}

	/**
	 * 全局级规则文件路径：{@code ~/.yuemoagent/rules/<name>.md}。
	 * <p>
	 * 仅供展示路径用（如提示词「文件位置指示」），实际 IO 由 {@code RuleFileLoader} 用 DirectoryStream 完成。
	 * </p>
	 * @param name 规则文件名（不含扩展名，对应 {@code RuleDefinition.name()}）
	 * @return 规则文件绝对路径
	 */
	public static Path globalRuleFile(String name) {
		return rulesDir().resolve(name + RULE_FILE_EXT);
	}

	/**
	 * 项目级规则文件路径：{@code <cwd>/.yuemoagent/rules/<name>.md}。
	 * <p>
	 * 仅供展示路径用（如提示词「文件位置指示」），实际 IO 由 {@code RuleFileLoader} 用 DirectoryStream 完成。
	 * </p>
	 * @param cwd 项目工作目录
	 * @param name 规则文件名（不含扩展名，对应 {@code RuleDefinition.name()}）
	 * @return 规则文件绝对路径
	 */
	public static Path projectRuleFile(Path cwd, String name) {
		return projectRulesDir(cwd).resolve(name + RULE_FILE_EXT);
	}

	/**
	 * 用户级聊天配置文件：~/.yuemoagent/settings.json
	 */
	public static Path settingsFile() {
		return baseDir().resolve(SETTINGS_FILE_NAME);
	}

	/**
	 * 用户级运行时上下文文件：~/.yuemoagent/context.json
	 * <p>
	 * 存储应用运行时状态指针（lastCwd/currentWorkspaceId/currentSessionId）， 由软件自动写入，用户不主动编辑；与
	 * settings.json（用户主动配置）分文件存储。
	 * </p>
	 */
	public static Path contextFile() {
		return baseDir().resolve(CONTEXT_FILE_NAME);
	}

	/**
	 * 用户级 workspace 列表文件：~/.yuemoagent/workspaces.json
	 */
	public static Path workspacesFile() {
		return baseDir().resolve(WORKSPACES_FILE_NAME);
	}

	/**
	 * 用户级 MCP server 配置文件：~/.yuemoagent/mcp.json
	 * <p>
	 * 存储所有 MCP server 配置（local/remote）与安全开关（security.checkCommand）。 所有 workspace 共享， 与
	 * settings.json/context.json/workspaces.json 平级。由 {@code McpConfigLoader} 加载/保存。
	 * </p>
	 */
	public static Path mcpConfigFile() {
		return baseDir().resolve(MCP_CONFIG_FILE_NAME);
	}

	/**
	 * 用户级 MCP OAuth 凭证文件：~/.yuemoagent/mcp-auth.json
	 * <p>
	 * 存储远程 MCP server 的 OAuth token（access_token/refresh_token/expires_at）与 动态注册的
	 * clientInfo（clientId/clientSecret）。由 {@code McpAuthFileStore}（阶段 5）加载/保存。
	 * </p>
	 */
	public static Path mcpAuthFile() {
		return baseDir().resolve(MCP_AUTH_FILE_NAME);
	}

	/**
	 * 用户级权限规则配置文件：~/.yuemoagent/permissions.json
	 * <p>
	 * 存储用户级全局权限规则（allow/deny/ask），所有 workspace 共享。 与 settings.json/mcp.json 平级。由
	 * {@code PermissionConfigLoader} 加载。
	 * </p>
	 */
	public static Path permissionsFile() {
		return baseDir().resolve(PERMISSIONS_FILE_NAME);
	}

	/**
	 * 项目级权限规则配置文件：&lt;cwd&gt;/.yuemoagent/permissions.json
	 * <p>
	 * 存储项目级权限规则，与用户级叠加保留（不覆盖）。 项目级规则在用户级之后评估，findLast 语义下优先级更高。
	 * </p>
	 * @param cwd 项目工作目录
	 */
	public static Path projectPermissionsFile(Path cwd) {
		if (cwd == null) {
			throw new IllegalArgumentException("cwd 不能为空");
		}
		return projectBaseDir(cwd).resolve(PERMISSIONS_FILE_NAME);
	}

	/**
	 * 项目目录：~/.yuemoagent/projects/&lt;sanitize(cwd)&gt;
	 * <p>
	 * 以 workspace 的 cwd 为 key，经 {@link WorkspaceDirNaming#sanitize} 转义后作为目录名。 命名规则归属
	 * workspace 聚合（domain 层），本类仅负责拼接路径骨架。
	 * </p>
	 * @param cwd 工作区主工作目录
	 */
	public static Path resolveProjectDir(Path cwd) {
		if (cwd == null) {
			throw new IllegalArgumentException("cwd 不能为空");
		}
		return baseDir().resolve(PROJECTS_DIR_NAME).resolve(WorkspaceDirNaming.sanitize(cwd));
	}

	/**
	 * 会话独立目录（主/子 session 统一入口）： <pre>
	 * 主 session：~/.yuemoagent/projects/&lt;sanitize(cwd)&gt;/&lt;sessionId&gt;/
	 * 子 session：~/.yuemoagent/projects/&lt;sanitize(cwd)&gt;/&lt;parentSessionId&gt;/subagents/&lt;sessionId&gt;/
	 * </pre>
	 * <p>
	 * 该目录收敛该 session
	 * 的全部文件（events/audio/meta/todos/tool-output/snapshots/tts-audio/subagents）， 删除
	 * session 时递归删此目录即可，零孤儿风险。子目录按需创建（写入文件时由调用方
	 * {@code Files.createDirectories}），此处仅负责路径拼接。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @param sessionId 会话 ID
	 * @param parentSessionId 父会话 ID（主 session 传 null）
	 */
	public static Path resolveSessionDir(Path cwd, SessionId sessionId, SessionId parentSessionId) {
		if (sessionId == null) {
			throw new IllegalArgumentException("会话 ID 不能为空");
		}
		if (parentSessionId != null) {
			return resolveSessionDir(cwd, parentSessionId, null).resolve(SUBAGENTS_DIR_NAME).resolve(sessionId.value());
		}
		return resolveProjectDir(cwd).resolve(sessionId.value());
	}

	/**
	 * 会话事件文件：&lt;sessionDir&gt;/events.jsonl
	 * <p>
	 * 纯追加写入 durable SessionEvent 行（每行一个 JSON 对象），不支持修改已写入的行。 live-only
	 * 事件（text.delta/reasoning.delta/tool.input.delta）不持久化。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @param sessionId 会话 ID
	 * @param parentSessionId 父会话 ID（主 session 传 null）
	 */
	public static Path resolveEventsFile(Path cwd, SessionId sessionId, SessionId parentSessionId) {
		return resolveSessionDir(cwd, sessionId, parentSessionId).resolve(EVENTS_FILE_NAME);
	}

	/**
	 * 会话元信息文件：&lt;sessionDir&gt;/meta.json
	 * <p>
	 * 存储会话元信息（id/title/status/timestamps/workspaceId），覆盖式写入（小文件，性能 OK）。与
	 * {@link #resolveEventsFile} 配合使用：meta 文件存元信息，jsonl 文件纯追加消息和辅助行。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @param sessionId 会话 ID
	 * @param parentSessionId 父会话 ID（主 session 传 null）
	 */
	public static Path resolveMetaFile(Path cwd, SessionId sessionId, SessionId parentSessionId) {
		return resolveSessionDir(cwd, sessionId, parentSessionId).resolve(META_FILE_NAME);
	}

	/**
	 * 会话音频事件文件：&lt;sessionDir&gt;/audio.jsonl
	 * <p>
	 * 与主事件文件（events.jsonl）同目录，纯追加写入 durable 音频 SessionEvent
	 * （AudioStarted/AudioEnded/AudioFailed）。音频事件独立成流、独立回放，与主对话事件流解耦。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @param sessionId 会话 ID
	 * @param parentSessionId 父会话 ID（主 session 传 null）
	 */
	public static Path resolveAudioFile(Path cwd, SessionId sessionId, SessionId parentSessionId) {
		return resolveSessionDir(cwd, sessionId, parentSessionId).resolve(AUDIO_FILE_NAME);
	}

	/**
	 * 会话级 todo 文件：&lt;sessionDir&gt;/todos.json
	 * <p>
	 * LLM 通过 TodoWrite 工具维护的任务清单，按 session 隔离，覆盖式原子写入。 每个 turn 开始时由编排器清空， 确保只反映当前 turn
	 * 的任务清单。与 events.jsonl / meta.json 同目录。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @param sessionId 会话 ID
	 * @param parentSessionId 父会话 ID（主 session 传 null）
	 */
	public static Path resolveTodoFile(Path cwd, SessionId sessionId, SessionId parentSessionId) {
		return resolveSessionDir(cwd, sessionId, parentSessionId).resolve(TODOS_FILE_NAME);
	}

	/**
	 * 判断指定路径是否为会话元信息文件（文件名等于 meta.json）。
	 * <p>
	 * 供外部组件（如 YuemoJsonlSessionRepository 遍历项目目录）使用，避免外部硬编码文件名。
	 * </p>
	 * @param file 待判断的文件路径
	 */
	public static boolean isMetaFile(Path file) {
		return file != null && META_FILE_NAME.equals(file.getFileName().toString());
	}

	/**
	 * 判断指定路径是否为会话事件文件（文件名等于 events.jsonl）。
	 * <p>
	 * 供外部组件遍历 subagents/ 目录时过滤事件文件使用，避免外部硬编码文件名。
	 * </p>
	 * @param file 待判断的文件路径
	 */
	public static boolean isEventsFile(Path file) {
		return file != null && EVENTS_FILE_NAME.equals(file.getFileName().toString());
	}

	/**
	 * 判断指定路径是否为会话音频事件文件（文件名等于 audio.jsonl）。
	 * <p>
	 * 供外部组件遍历 subagents/ 目录时过滤音频事件文件使用，避免外部硬编码文件名。
	 * </p>
	 * @param file 待判断的文件路径
	 */
	public static boolean isAudioEventsFile(Path file) {
		return file != null && AUDIO_FILE_NAME.equals(file.getFileName().toString());
	}

	/**
	 * 从会话目录名中提取 session ID（目录名即 sessionId.value()）。
	 * <p>
	 * 供外部组件（如 YuemoJsonlSessionRepository 遍历项目目录时识别会话目录）使用。
	 * </p>
	 * @param sessionDir 会话目录路径
	 * @return session ID
	 */
	public static String extractSessionIdFromDir(Path sessionDir) {
		return sessionDir.getFileName().toString();
	}

	/**
	 * 全局根规则文件路径：~/.yuemoagent/Yuemo.md
	 */
	public static Path globalYuemoMd() {
		return baseDir().resolve(YUEMO_MD_NAME);
	}

	/**
	 * 项目根规则文件路径：&lt;cwd&gt;/Yuemo.md
	 */
	public static Path projectYuemoMd(Path cwd) {
		return cwd.resolve(YUEMO_MD_NAME);
	}

	/**
	 * 飞书绑定文件路径：~/.yuemoagent/lark-bindings.json
	 * <p>
	 * 存放飞书接入的运行时绑定（会话->项目目录、{@code (会话,用户)->会话}），存储内容见 {@code LarkBindingStore} JSON 实现。
	 * 与 workspaces.json/context.json 平级的用户级运行时文件，由软件自动写入、随飞书通道首次交互创建。
	 * </p>
	 */
	public static Path larkBindingsFile() {
		return baseDir().resolve(LARK_BINDINGS_FILE_NAME);
	}

	// ==================== 外部工具配置兼容读取路径（仅项目级，受 chat.compatibility.trae/claudeCode/codex
	// 三开关独立控制）
	// ====================

	/**
	 * Claude Code 根指令文件路径：&lt;cwd&gt;/CLAUDE.md
	 * <p>
	 * ponytail: 仅读项目根，不做父目录向上查找与 CLAUDE.local.md（越出 workspace 安全边界）。升级路径：如需支持， 在
	 * YuemoMdLoader 中沿 cwd 父链逐级探测并受 workspace 边界约束。
	 * </p>
	 */
	public static Path projectClaudeMd(Path cwd) {
		return cwd.resolve(CLAUDE_MD_NAME);
	}

	/**
	 * Codex 根指令文件路径：&lt;cwd&gt;/AGENTS.md
	 * <p>
	 * ponytail: 仅读项目根，不做 git root→cwd 逐级链、AGENTS.override.md 与 fallback 文件名（codex 专属语义）。
	 * </p>
	 */
	public static Path projectAgentsMd(Path cwd) {
		return cwd.resolve(AGENTS_MD_NAME);
	}

	/**
	 * Trae 项目规则目录：&lt;cwd&gt;/.trae/rules（官方支持最多 3 层子目录嵌套递归）
	 */
	public static Path projectTraeRulesDir(Path cwd) {
		return cwd.resolve(TRAE_DIR_NAME).resolve(RULES_DIR_NAME);
	}

	/**
	 * Claude Code 项目规则目录：&lt;cwd&gt;/.claude/rules（平铺，不递归）
	 */
	public static Path projectClaudeRulesDir(Path cwd) {
		return cwd.resolve(CLAUDE_DIR_NAME).resolve(RULES_DIR_NAME);
	}

	/**
	 * Trae 项目 Agent 目录：&lt;cwd&gt;/.trae/agents
	 */
	public static Path projectTraeAgentsDir(Path cwd) {
		return cwd.resolve(TRAE_DIR_NAME).resolve(AGENTS_DIR_NAME);
	}

	/**
	 * Claude Code 项目 Agent 目录：&lt;cwd&gt;/.claude/agents
	 */
	public static Path projectClaudeAgentsDir(Path cwd) {
		return cwd.resolve(CLAUDE_DIR_NAME).resolve(AGENTS_DIR_NAME);
	}

	/**
	 * Trae 项目 Skill 目录：&lt;cwd&gt;/.trae/skills
	 */
	public static Path projectTraeSkillsDir(Path cwd) {
		return cwd.resolve(TRAE_DIR_NAME).resolve(SKILLS_DIR_NAME);
	}

	/**
	 * Claude Code 项目 Skill 目录：&lt;cwd&gt;/.claude/skills
	 */
	public static Path projectClaudeSkillsDir(Path cwd) {
		return cwd.resolve(CLAUDE_DIR_NAME).resolve(SKILLS_DIR_NAME);
	}

	/**
	 * 项目级 workflows 目录：~/.yuemoagent/projects/&lt;sanitize(cwd)&gt;/workflows
	 * <p>
	 * 存放工作流脚本持久化文件（{runId}.js）和项目级预定义工作流。 供 WorkflowTool 使用。
	 * </p>
	 * @param cwd 工作区主工作目录
	 */
	public static Path projectWorkflowsDir(Path cwd) {
		return resolveProjectDir(cwd).resolve(WORKFLOWS_DIR_NAME);
	}

	/**
	 * 全局 workflows 目录：~/.yuemoagent/workflows
	 * <p>
	 * 存放用户级全局预定义工作流脚本，供 WorkflowTool 按 name 查找。 项目级优先于全局。
	 * </p>
	 */
	public static Path globalWorkflowsDir() {
		return baseDir().resolve(WORKFLOWS_DIR_NAME);
	}

	/**
	 * 工作流脚本持久化文件：.../workflows/{runId}.js
	 * <p>
	 * WorkflowTool 每次调用都将最终脚本内容持久化到此文件，返回 scriptPath 供后续迭代复用。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @param runId 工作流运行 ID（格式 wf_xxxxxxxx）
	 */
	public static Path resolveWorkflowScriptFile(Path cwd, String runId) {
		if (runId == null || runId.isBlank()) {
			throw new IllegalArgumentException("runId 不能为空");
		}
		return projectWorkflowsDir(cwd).resolve(runId + WORKFLOW_SCRIPT_EXT);
	}

	/**
	 * 预定义工作流文件：{workflowsDir}/{name}.js
	 * <p>
	 * 在指定 workflows 目录（项目级或全局）下查找名为 {name}.js 的脚本文件。 name 已经过合法性校验（仅字母数字下划线连字符），
	 * 此方法仅做路径拼接，不做存在性检查。
	 * </p>
	 * @param workflowsDir workflows 目录（由 {@link #projectWorkflowsDir} 或
	 * {@link #globalWorkflowsDir} 获取）
	 * @param name 工作流名称（仅含字母数字下划线连字符）
	 */
	public static Path resolvePredefinedWorkflowFile(Path workflowsDir, String name) {
		return workflowsDir.resolve(name + WORKFLOW_SCRIPT_EXT);
	}

	/**
	 * workflow 运行数据目录：~/.yuemoagent/projects/&lt;sanitize(cwd)&gt;/workflow-runs
	 * <p>
	 * 存放每个 run 的 journal.jsonl 与 state.json（按 runId 独立子目录）。
	 * </p>
	 * @param cwd 工作区主工作目录
	 */
	public static Path workflowRunsDir(Path cwd) {
		return resolveProjectDir(cwd).resolve(WORKFLOW_RUNS_DIR_NAME);
	}

	/**
	 * 项目级 plans 目录：{@code <cwd>/.yuemoagent/plans}
	 * <p>
	 * ExitPlanMode 工具写入计划文件到此目录，退出后 coder agent 通过 Read 工具读取执行。
	 * </p>
	 * @param cwd 工作目录路径
	 */
	public static Path projectPlansDir(Path cwd) {
		return projectBaseDir(cwd).resolve(PLANS_DIR_NAME);
	}

	/**
	 * 项目快照目录（按 session 物理隔离）：&lt;sessionDir&gt;/snapshots
	 * <p>
	 * Edit/Write 工具在修改文件前将原内容备份到此目录，支持回滚。 快照文件以 UUID 命名（{@code {uuid}.json}）， 内容为 JSON（含
	 * originalPath/timestamp/content）。
	 * </p>
	 * <p>
	 * 快照收敛到 session 目录下，使其生命周期与 session 一致——删除 session 时随目录一并清理， 无需再全目录扫描匹配 sessionId。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @param sessionId 会话 ID
	 * @param parentSessionId 父会话 ID（主 session 传 null）
	 */
	public static Path snapshotsDir(Path cwd, SessionId sessionId, SessionId parentSessionId) {
		return resolveSessionDir(cwd, sessionId, parentSessionId).resolve(SNAPSHOTS_DIR_NAME);
	}

	/**
	 * 判断指定路径是否为会话快照目录（目录名等于 snapshots）。
	 * <p>
	 * 供外部组件递归遍历项目目录、定位所有 session 的快照目录使用，避免外部硬编码目录名。
	 * </p>
	 * @param dir 待判断的目录路径
	 */
	public static boolean isSnapshotsDir(Path dir) {
		return dir != null && SNAPSHOTS_DIR_NAME.equals(dir.getFileName().toString());
	}

	/**
	 * 工具输出外置目录（按 session 物理隔离）：&lt;sessionDir&gt;/tool-output
	 * <p>
	 * 当工具输出文本超过 {@code tools.common.maxOutputLength} 阈值时，由 {@code ToolOutputStore}
	 * 把完整内容写到该目录下的独立文件（{@code tool_<id>}），jsonl 事件流中只保留预览 + marker（指向外置文件路径）。 对齐 opencode
	 * tool-output-store.ts 的设计：避免大文本撑爆 jsonl，同时保留可恢复的完整内容。
	 * </p>
	 * <p>
	 * 外置文件收敛到 session 目录下，使外置文件的生命周期与 session 一致——session 删除/不活跃清理时，
	 * 连同该目录一并清理，避免出现「只有指针没有文件」的悬空引用。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @param sessionId 会话 ID
	 * @param parentSessionId 父会话 ID（主 session 传 null）
	 */
	public static Path toolOutputDir(Path cwd, SessionId sessionId, SessionId parentSessionId) {
		return resolveSessionDir(cwd, sessionId, parentSessionId).resolve(TOOL_OUTPUT_DIR_NAME);
	}

	/**
	 * 全局 LLM HTTP 流量日志目录：{@code ~/.yuemoagent/logs/llm-http}
	 * <p>
	 * 按日期聚合的 LLM 请求/响应 body 审计日志，由 {@code LlmHttpTrafficLogger} 写入。 所有 workspace 共享
	 * 落在用户级基础目录（{@link #baseDir()}）的 {@code logs/} 下，便于集中排查。子目录由
	 * {@code LlmHttpTrafficLogger} 写入时按需创建。
	 * </p>
	 */
	public static Path llmHttpLogsDir() {
		return baseDir().resolve(LOGS_DIR_NAME).resolve(LLM_HTTP_LOGS_DIR_NAME);
	}

	/**
	 * 全局审计日志文件：{@code ~/.yuemoagent/logs/[<subDir>/]<prefix>-<date>.log}，按目标与日期定位。
	 * <p>
	 * 统一供异步日志执行器（{@code ExtraLogExecutor}）写入：按日期命名，日期变化时自然生成新文件，无需手动重建。
	 * </p>
	 * @param target 日志目标（子目录 + 文件名前缀）
	 * @param date 日志归属日期
	 */
	public static Path logFile(LogTarget target, LocalDate date) {
		if (target == null || date == null) {
			throw new IllegalArgumentException("target/date 不能为空");
		}
		Path dir = baseDir().resolve(LOGS_DIR_NAME);
		if (target.subDir() != null && !target.subDir().isBlank()) {
			dir = dir.resolve(target.subDir());
		}
		return dir.resolve(target.prefix() + "-" + LOG_FILE_DATE_FORMAT.format(date) + LOG_FILE_EXT);
	}

	/**
	 * 全局 LLM HTTP 流量日志文件：{@code ~/.yuemoagent/logs/llm-http/llm-http-<date>.log}
	 * @param date 日志归属日期
	 */
	public static Path llmHttpLogFile(LocalDate date) {
		return logFile(LogTarget.LLM_HTTP, date);
	}

	/**
	 * 全局额外日志文件：{@code ~/.yuemoagent/logs/extra-log/extra-<date>.log}（与 llm-http 同级目录）
	 * @param date 日志归属日期
	 */
	public static Path extraLogFile(LocalDate date) {
		return logFile(LogTarget.EXTRA, date);
	}

	/**
	 * 会话级 TTS 音频目录：&lt;sessionDir&gt;/tts-audio
	 * <p>
	 * 存放该会话所有 TTS 合成的音频文件，子目录结构为 {@code {turnId}/{stepId}/seg_{segmentId}.{format}} （由
	 * {@code ProviderBackedTtsRequester.writeAudioFile} 写入）。 删除 session 时随目录一并清理。
	 * </p>
	 * <p>
	 * 主 session 与子 session（subagent）各自拥有独立的 TTS 音频目录（按 sessionId 隔离）， 删除时按各自 sessionId
	 * 分别清理。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @param sessionId 会话 ID
	 * @param parentSessionId 父会话 ID（主 session 传 null）
	 */
	public static Path ttsAudioDir(Path cwd, SessionId sessionId, SessionId parentSessionId) {
		return resolveSessionDir(cwd, sessionId, parentSessionId).resolve(TTS_AUDIO_DIR_NAME);
	}

	/**
	 * 会话媒体目录：&lt;sessionDir&gt;/media
	 * <p>
	 * 存放该会话的本地图片媒体字节文件（data URL 落盘，文件名 {@code media_&lt;id&gt;.&lt;ext&gt;}）， jsonl 事件流只存
	 * {@code mediaId} 引用。目录布局：
	 * <ul>
	 * <li>主会话：{@code &lt;projectDir&gt;/&lt;sid&gt;/media/}</li>
	 * <li>子会话：{@code &lt;projectDir&gt;/&lt;parentSid&gt;/subagents/&lt;childSid&gt;/media/}</li>
	 * </ul>
	 * 随 {@link #resolveSessionDir} 收敛到会话目录下，生命周期与 session 一致——删除/清理 session 时随目录一并递归删除。
	 * </p>
	 * @param cwd 工作区主工作目录
	 * @param sessionId 会话 ID
	 * @param parentSessionId 父会话 ID（主 session 传 null）
	 */
	public static Path mediaDir(Path cwd, SessionId sessionId, SessionId parentSessionId) {
		return resolveSessionDir(cwd, sessionId, parentSessionId).resolve(MEDIA_DIR_NAME);
	}

	/**
	 * 判断指定路径是否为会话媒体目录（目录名等于 media）。
	 * <p>
	 * 供外部组件递归遍历/清理时识别媒体目录，避免外部硬编码目录名。
	 * </p>
	 * @param dir 待判断的目录路径
	 */
	public static boolean isMediaDir(Path dir) {
		return dir != null && MEDIA_DIR_NAME.equals(dir.getFileName().toString());
	}

	/**
	 * 判断指定路径是否为会话媒体文件（父目录为媒体目录）。
	 * <p>
	 * 供外部组件遍历/清理媒体文件时识别，避免外部硬编码目录名。
	 * </p>
	 * @param file 待判断的文件路径
	 */
	public static boolean isMediaFile(Path file) {
		return file != null && file.getParent() != null
				&& MEDIA_DIR_NAME.equals(file.getParent().getFileName().toString());
	}

	/**
	 * 确保目录存在:不存在则递归创建;已存在但非目录则抛异常。
	 * <p>
	 * 仅在本类内部使用: {@link #resolveAndEnsureBaseDir()} 类加载时 ensure BASE_DIR 自身。
	 * </p>
	 * <p>
	 * 外部 Loader/Repository (AgentDefinitionLoader/RuleFileLoader/SkillScanner 等) 不再调用此方法:
	 * rules/agents/skills 等子目录不存在时,各 Loader 自行打印日志并返回空列表,不主动创建目录 (用户手动维护的配置目录,空目录无意义)。
	 * </p>
	 * <p>
	 * ponytail: {@link Files#createDirectories} 对已存在目录是 no-op,重复调用无副作用。
	 * </p>
	 * @param dir 待创建的目录路径
	 */
	private static Path ensureDir(Path dir) {
		try {
			if (Files.exists(dir)) {
				if (!Files.isDirectory(dir)) {
					throw new IllegalStateException("路径已存在但非目录,可能存在同名文件冲突: " + dir);
				}
				return dir;
			}
			else {
				return Files.createDirectories(dir);
			}
		}
		catch (IOException e) {
			throw new IllegalStateException("创建目录失败: " + dir, e);
		}
	}

	/**
	 * 解析并确保全局基础目录存在（类加载时执行一次）。
	 * <p>
	 * 解析路径:默认 {@code ~/.yuemoagent};支持通过系统属性 {@code yuemoagent.baseDir} 重定向
	 * (用于自检/测试隔离,生产环境不设置)。解析后立即 {@link Files#createDirectories},确保后续所有 路径方法
	 * (baseDir/agentsDir/rulesDir 等) 被调用时 BASE_DIR 一定已存在。
	 * </p>
	 * <p>
	 * ponytail: 把 BASE_DIR 创建内聚到此处,替代原 ChatApplication.main 中的 ensureGlobalDirectories
	 * 调用,让 WorkspaceLayout 自管自己的核心状态;且天然支持系统属性重定向场景 (无论重定向到哪个路径, 类加载时都会被自动创建)。子目录
	 * (agents/rules/skills 等) 由各 Loader 在读盘前自行调用 {@link #ensureDir(Path)} 确保,不再由统一入口批量建。
	 * </p>
	 */
	private static Path resolveAndEnsureBaseDir() {
		String override = System.getProperty("yuemoagent.baseDir");
		Path base = (override != null && !override.isBlank()) ? Path.of(override)
				: Path.of(System.getProperty("user.home")).resolve(BASE_DIR_NAME);
		ensureDir(base);
		return base;
	}

}
