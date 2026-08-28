// REST 请求 / 响应类型（与后端 interface/dto 下 record 对应）
//
// 重构后：会话相关类型迁移到 types/session.ts + types/session-message.ts + types/events.ts，
// 本文件仅保留 Workspace / Preferences / Health 等通用 REST 类型。

/** 工作区响应（GET/POST /workspaces、GET /workspaces/{id}） */
export interface WorkspaceResponse {
  id: string
  name: string
  cwd: string
  createdAt: string
  updatedAt: string
}

/** 创建工作区请求（POST /workspaces） */
export interface CreateWorkspaceRequest {
  name: string
  cwd: string
}

/** 工作区列表响应（GET /workspaces，直接返回数组） */
export type WorkspaceListResponse = WorkspaceResponse[]

/**
 * 工作区摘要响应（GET /workspaces/summary，含 session 计数）
 *
 * 与 WorkspaceResponse 的区别：path 即 cwd，额外携带 sessionCount；用于前端启动时一次性加载，
 * 避免为每个 workspace 单独调用 listSessions 端点。
 */
export interface WorkspaceSummary {
  /** 工作区 ID */
  id: string
  /** 工作区名 */
  name: string
  /** 主工作目录（对应 WorkspaceResponse.cwd） */
  path: string
  /** 主 session 数量（不含子 session） */
  sessionCount: number
}

/** 工作区摘要列表响应（GET /workspaces/summary，直接返回数组） */
export type WorkspaceSummaryListResponse = WorkspaceSummary[]

/** 健康检查响应（GET /health） */
export interface HealthResponse {
  status: string
}

/**
 * 运行时上下文响应（GET /api/context）
 *
 * 后端 context.json 仅保留运行时状态三字段（theme/trustedWorkspaces 已迁入 settings.json）。
 * 后端为 SSOT，所有字段均可为 null（用户未设置）。前端拿到 null 时使用各自默认值。
 */
export interface ContextResponse {
  lastCwd: string | null
  currentWorkspaceId: string | null
  currentSessionId: string | null
}

/** 更新运行时上下文请求（PATCH /api/context，部分更新）
 *
 * 未传字段（undefined）不更新；传 null 或具体值表示更新为该值。
 */
export interface UpdateContextRequest {
  lastCwd?: string | null
  currentWorkspaceId?: string | null
  currentSessionId?: string | null
}

/**
 * 资源来源层级（对应后端 ResourceScope 枚举的 code()）。
 *
 * 统一标识 Agent / Skill / Tool / Rule / YuemoMd 等资源的来源层级：
 * - `embedded` 内置（classpath 资源）
 * - `global` 全局级（~/.yuemoagent/）
 * - `project` 项目级（<cwd>/.yuemoagent/）
 */
export type ResourceScope = 'embedded' | 'global' | 'project'

/** Skill 来源标识（保留兼容旧引用，等同 ResourceScope） */
export type SkillSource = ResourceScope

/** Skill 信息（对应后端 SkillResponse.SkillInfo） */
export interface SkillInfo {
  name: string
  description: string
  /** 来源标识：embedded=内置 / global=全局级 / project=项目级 */
  source: SkillSource
  /** 命名参数列表（可空） */
  argumentNames: string[]
  /** 自动放行工具列表（可空） */
  allowedTools: string[]
}

/** Tool 详情（对应后端 ToolDetailResponse.ToolDetail，含描述） */
export interface ToolDetail {
  name: string
  description: string
  /** 资源来源层级 code（embedded/global/project），前端按此字段分组显示 */
  scope: ResourceScope
}

/** 沙箱可用性状态（对应后端 SandboxController GET /api/sandbox/status） */
export interface SandboxStatus {
  /** 沙箱总开关是否开启（后端实时读配置） */
  enabled: boolean
  /** Docker 守护进程是否可达（后端启动探测结果） */
  available: boolean
  /** 不可用时的失败原因；可用时为 undefined */
  message?: string
  /** 探测时间（ISO-8601）；未探测时为 undefined */
  checkedAt?: string
  /** Docker Desktop 是否已安装（探测失败时区分「未安装」与「未运行」） */
  installed?: boolean
  /** 是否正在自动拉起 Docker Desktop（探测失败后自动启动中） */
  starting?: boolean
}

/** reload 操作响应（对应后端 ReloadResponse） */
export interface ReloadResponse {
  success: boolean
  /** 刷新的资源类型（models/agents/skills/tools/rules/yuemo-md） */
  resource: string
  message: string
  /** ISO-8601 时间戳字符串 */
  timestamp: string
}

/** reload 资源类型标识（与后端 ReloadController 端点路径对齐） */
export type ReloadResource = 'models' | 'agents' | 'skills' | 'tools' | 'rules' | 'yuemo-md'

// ============ ChatSettings（GET /api/settings、PATCH /api/settings） ============

/**
 * 单个模型定义（对应后端 ChatSettingsResponse.ModelDefinition）。
 * 与后端 domain ChatSettings.ModelDefinition 字段完全对称。
 */
export interface ChatSettingsModel {
  /** 模型标识（如 agnes-2.0-flash、qwen2.5:7b） */
  model: string
  /** 展示名（永不为空，回退到 model） */
  displayName: string
  /** 采样温度（可为 null，使用模型默认值） */
  temperature: number | null
  /** 是否支持多模态（图片输入等）。为 false 时前端聊天框不显示图片按钮 */
  multimodal: boolean
  /** 最大输出 token 数。留空保存时前端自动填入默认值 32000（对所有 provider 协议一致）。下限 4096，
   *  低于此值后端构造器会拒绝。用户可在添加/编辑模型弹窗中显式设置 */
  maxTokens: number | null
  /** 输入最大 token 数 / 上下文窗口大小。留空保存时前端自动填入默认值 128000。
   *  压缩阈值按此值 × 百分比动态计算（warning/autoCompact/hardLimit 三档）。用户可在添加/编辑模型弹窗中显式设置 */
  inputMaxTokens: number | null
  /** 推理等级（low/medium/high/max/xhigh，可为 null）。仅对 OpenAI 推理系列模型生效；不设置（null）表示不发送该参数，
   *  普通聊天模型不识别 reasoningEffort，发送可能导致服务端报错或忽略。仅对 apiFormat=openai 生效 */
  reasoningEffort?: string | null
  /** 是否把本模型上一轮产生的推理内容（reasoning_content）回传给 LLM（仅对 apiFormat=openai 生效）。
   *  工具调用轮次按模型要求回传，用于 DeepSeek/Kimi 等思考模式下开启推理时必须回传 reasoning_content
   *  （否则报 400）的协议要求；而对 OpenAI/Qwen 等模型回传属噪音（污染下一轮、白花 input token），应保持关闭。
   *  null/false 均表示关闭（默认关闭），由配置显式开启；前端下拉为「关闭/开启」两态 */
  pushReasoningToLlm?: boolean | null
  /** OpenAI 兼容 provider 的请求体扩展参数（可为 null）。仅对 apiFormat=openai 生效，
   *  用于传递 provider 专属扩展能力（如 Agnes 的 chat_template_kwargs.enable_thinking） */
  extraBody?: Record<string, unknown> | null
  /** 图片投递方式（{ mode, provider }，对应后端 Delivery record）。
   *  mode：url=对象存储上传 / base64=直接编码；provider：对象存储 provider key（仅 mode=url 时有意义）。
   *  仅 multimodal=true 时有意义；未设置时后端按 { mode: 'url', provider: null } 处理 */
  delivery?: { mode: string; provider: string | null } | null
}

/**
 * 单个提供商定义（对应后端 ChatSettingsResponse.ProviderDefinition）。
 */
export interface ChatSettingsProvider {
  /** API 基础地址 */
  baseUrl: string
  /** API Key（Ollama 可为 null/空） */
  apiKey: string | null
  /** API 协议格式（openai/ollama/anthropic），与后端 ProviderDefinition.apiFormat 对齐 */
  apiFormat: string
  /** 模型列表 */
  models: ChatSettingsModel[]
}

/**
 * 默认模型选择器（对应后端 ChatSettingsResponse.ModelSelectorDto）。
 * 用作 ChatSettingsData.defaultModel 字段，前端选择模型时通过 PATCH /api/settings 持久化到此字段。
 */
export interface ChatSettingsDefaultModel {
  /** 提供商标识 */
  provider: string
  /** 模型标识 */
  model: string
}

/**
 * ChatSettings 完整数据（GET /api/settings 返回的 values 部分，PATCH /api/settings 合并后的返回值）。
 *
 * 9 字段：
 *   - chatModels：模型配置三件套（defaultModel / defaultAgent / providers）
 *   - theme / trustedWorkspaces：从 preferences.json 迁入的 UI 状态
 *   - chat / tools / mcp：业务配置（嵌套对象，前端通过 metadata 驱动表单渲染，不强类型化每个嵌套字段）
 *   - ttsModels：TTS 语音合成配置（defaultModel/providers/bufferSizeChars，可为 null）
 *   - asrModels：ASR 语音识别配置（defaultModel/providers，可为 null）
 *
 * ponytail: chat/tools/mcp 用 `Record<string, any> | null` 表示嵌套对象，避免为每个嵌套字段建强类型；
 * 字段约束（min/max/enum 等）由 metadata 提供运行时元信息，表单据此动态渲染。
 * ttsModels/asrModels/embeddingModels 段无 yml 默认值、无标量字段元数据
 * （providers 为整体替换的复杂对象），故强类型化为对应 SegmentValue 便于设置页对应 tab 编辑。
 */
export interface ChatSettingsData {
  /** 模型配置三件套（defaultModel / defaultAgent / providers），可为 null */
  chatModels: ModelSegmentValue | null
  /** 主题模式（system/light/dark，可为 null 表示未设置） */
  theme: string | null
  /** 已信任的工作目录路径列表（从 preferences 迁入） */
  trustedWorkspaces: string[]
  /** Chat 业务配置（ask/compaction/llmHttp/debug 等嵌套对象，可为 null） */
  chat: Record<string, any> | null
  /** Tools 业务配置（bash/read/subagent/web 等嵌套对象，可为 null） */
  tools: Record<string, any> | null
  /** MCP 业务配置（enabled/defaultTimeoutMs 等，可为 null） */
  mcp: Record<string, any> | null
  /** TTS 语音合成配置（defaultModel/providers/bufferSizeChars，可为 null） */
  ttsModels: TtsSegmentValue | null
  /** ASR 语音识别配置（defaultModel/providers，可为 null） */
  asrModels: AsrSegmentValue | null
  /** Embedding 向量化配置（providers，可为 null；无全局 enabled 与默认模型，选择由 memory.embeddingModel 承担） */
  embeddingModels: EmbeddingSegmentValue | null
  /** 记忆模块配置（enabled/embeddingModel/storePath/maxExtractLength/lifecycle 嵌套对象，可为 null） */
  memory: Record<string, any> | null
}

/** 配置字段类型（对应后端 FieldMeta.type 枚举） */
export type ConfigFieldType = 'NUMBER' | 'BOOLEAN' | 'STRING' | 'ENUM' | 'LIST' | 'PATH'

/**
 * 字段元数据（对应后端 FieldMeta record）。
 *
 * 描述 ChatSettings 中可被表单编辑的字段约束，由 GET /api/settings 的 metadata 部分返回。
 * 前端据此动态渲染表单控件（NUMBER→数字输入、BOOLEAN→开关、ENUM→下拉、STRING→文本、PATH→只读路径+目录选择）。
 */
export interface FieldMeta {
  /** 字段路径（点分表示嵌套，如 "chat.ask.timeoutSeconds" 或 "theme"） */
  path: string
  /** 分组（appearance/chat/tools/mcp 等，用于表单分区展示） */
  group: string
  /** 字段标签（中文展示名） */
  label: string
  /** 字段类型 */
  type: ConfigFieldType
  /** 数值类型最小值（仅 NUMBER 有效，可为 null） */
  min: number | null
  /** 数值类型最大值（仅 NUMBER 有效，可为 null） */
  max: number | null
  /** 数值类型步长（仅 NUMBER 有效，可为 null） */
  step: number | null
  /** 枚举可选值（仅 ENUM 有效，可为 null） */
  enumValues: string[] | null
  /** 默认值（类型与字段 type 对应，可为 null） */
  defaultValue: unknown
  /** 单位（如 "s"、"ms"，用于表单展示，可为 null） */
  unit: string | null
  /** 字段描述（中文说明，可为 null） */
  desc: string | null
  /** 子分组标识（如 "bash"/"compaction"，用于同 group 内按功能子模块二次分组展示，null 表示无子分组） */
  subGroup: string | null
  /** 子分组中文标签（如 "Bash/PowerShell"/"上下文压缩"，null 表示无子分组） */
  subGroupLabel: string | null
}

/**
 * ChatSettings 包装响应（GET /api/settings 完整返回结构）。
 *
 * - values：完整 ChatSettingsData（8 字段）
 * - metadata：可编辑字段元数据列表，驱动前端表单动态渲染
 */
export interface ChatSettingsBundle {
  values: ChatSettingsData
  metadata: FieldMeta[]
}

/**
 * 段级配置 GET 响应包装（对应后端 SegmentResponse<T>）。
 *
 * 各段 Controller 的 GET /api/config/{segment} 统一返回本类型：
 * - values：该段当前生效值（类型按段不同，详见段级 API 函数定义）
 * - metadata：该段字段元数据（按段 group 过滤），workspaces/model 段为空数组
 */
export interface SegmentResponse<T> {
  values: T
  metadata: FieldMeta[]
}

/**
 * 配置段标识（对应后端 ConfigSegment.segmentPath()）。
 *
 * 各段与后端 *ConfigController 一一对应，前端 store 按段懒加载 + 按段路由 PATCH。
 */
export type ConfigSegment = 'appearance' | 'workspaces' | 'model' | 'chat' | 'web' | 'tools' | 'mcp' | 'agents' | 'tts' | 'asr' | 'embedding' | 'memory'

/**
 * model 段配置值（对应后端 ModelSegmentValue record）。
 *
 * model 段是 ChatSettings 中无 yml 默认值的顶层段，由 providers + defaultModel +
 * defaultAgent 三字段组成。GET /api/config/model 与 PATCH /api/config/model 的
 * values 部分均使用本类型。
 */
export interface ModelSegmentValue {
  /** 默认模型（可为 null） */
  defaultModel: ChatSettingsDefaultModel | null
  /** 默认主 Agent 名（可为 null） */
  defaultAgent: string | null
  /** 提供商映射（key 为提商标识，空时为 {}） */
  providers: Record<string, ChatSettingsProvider>
}

/**
 * 单个 TTS 模型定义（对应后端 TtsModelDefinition record）。
 *
 * 一个 provider 支持多个模型，每个模型独立配置合成参数（params Map）。
 * params 的 key 由 provider type 决定：
 * - dashscope: model/voice/format/sampleRate
 * - baidu: per/spd/pit/vol/aue/audioCtrl/textCtrl
 *
 * 选用 Map 而非强类型的原因：不同 provider type 参数集合差异大，Map + 前端字段 schema
 * 驱动渲染更简洁，新增 provider type 只需追加前端 schema + 后端 factory case。
 */
export interface TtsModelDefinition {
  /** 模型展示名（如「度小美（女声）」），用于设置页卡片展示与下拉选择 */
  displayName: string
  /** 模型参数（key 为参数名，value 为参数值），空对象表示使用全部默认值 */
  params: Record<string, unknown>
  /** 投递方式（"url" 或 "base64"），缺省/空白时默认 "url"。base64 表示音频不经对象存储直接编码推送 */
  delivery?: string | null
}

/**
 * TTS 默认模型选择器（对应后端 TtsDefaultModel record）。
 *
 * 对齐 ChatSettingsDefaultModel 的设计：TTS 启用后，通过 provider + model 组合
 * 定位到具体的 TtsProvider 实例与 TtsModelDefinition 参数。
 */
export interface TtsDefaultModel {
  /** provider 标识（匹配 providers Map 的 key） */
  provider: string
  /** 模型标识（匹配 provider.models Map 的 key） */
  model: string
}

/**
 * 单个 TTS 提供商定义（对应后端 TtsProviderDefinition record）。
 *
 * type 驱动后端 TtsProviderFactory 创建对应的 provider 实例（如 "dashscope"/"baidu"）。
 * 新增 provider 类型只需后端 factory 加 case + 实现类，不改配置结构。
 *
 * <b>结构对齐 model 页面</b>：一个 provider 支持多个模型（models），每个模型独立配置合成参数。
 * provider 级别仅保留共享字段（baseUrl/apiKey）+ provider 专属扩展参数（extra，如百度 secretKey）。
 * 原有的 model/voice/format/sampleRate 等单模型字段已下沉到 TtsModelDefinition.params。
 */
export interface TtsProviderDefinition {
  /** provider 类型（如 "dashscope"、"baidu"），驱动后端 factory 创建 */
  type: string
  /** API 基础地址（本地部署时指向本地服务，可为 null 使用默认值） */
  baseUrl: string | null
  /** API Key（本地部署时可为 null） */
  apiKey: string | null
  /** 每秒 TTS 合成请求上限（QPS 限速，per-provider 可配）。null 或 ≤0 使用默认值 3。
   *  后端令牌桶限速，避免请求突发触发服务端 429（如阿里云百炼 RPS=3） */
  rateLimit?: number | null
  /** provider 专属扩展参数（可为 null/空对象）。各 provider 自行约定 key 含义，
   *  如百度 TTS 用 extra.secretKey 存 Secret Key（与 apiKey 一起换 access_token） */
  extra?: Record<string, unknown> | null
  /** 模型映射（key 为模型标识，value 为模型定义），空对象表示无模型 */
  models: Record<string, TtsModelDefinition>
}

/**
 * TTS 段配置值（对应后端 TtsSegmentValue record）。
 *
 * tts 段是 ChatSettings 中无 yml 默认值的顶层段（与 model 段同级），由 defaultModel、
 * providers、bufferSizeChars、triggerPolicy、maxConcurrentSynthesis 五字段组成。GET /api/config/tts 与
 * PATCH /api/config/tts 的 values 部分均使用本类型。
 *
 * TTS 开关已 per-session 化，本段不再含全局 enabled 字段——是否合成播放由每个 session 的
 * ttsEnabled 属性决定。PATCH 后通过 TtsConfigChangedEvent 触发 TtsProviderRegistry.reload
 * 重建所有 TtsProvider 实例。
 */
export interface TtsSegmentValue {
  /** 默认模型选择器（provider + model 组合），可为 null */
  defaultModel: TtsDefaultModel | null
  /** TTS 提供商映射（key 为提供商标识，空时为 {}） */
  providers: Record<string, TtsProviderDefinition>
  /** 流式切句的缓冲区大小（字符数，超此长度强制切分合成），可为 null 使用默认值 50 */
  bufferSizeChars: number | null
  /** TTS 分段策略标识（"STREAMING" 流式边说边播 / "FULL_TEXT" 全量收齐后播），可为 null 视为 "STREAMING" */
  triggerPolicy: string | null
  /** 并发合成上限（同一时刻最多同时进行的 TTS 合成数），可为 null 使用后端默认值 100 */
  maxConcurrentSynthesis: number | null
}

/**
 * TTS provider 环境自检结果（对应后端 TtsProviderSupport record）。
 *
 * 由 GET /api/config/tts/status 返回的 Map<providerKey, TtsProviderSupport> 提供。
 * supported=true 表示当前环境支持该 provider；否则携带 reason（原因）与 guidance（给用户的安装引导）。
 */
export interface TtsProviderSupport {
  /** 当前环境是否支持本 provider */
  supported: boolean
  /** 不支持的原因（supported=true 时为 null） */
  reason: string | null
  /** 给用户的解决/安装引导（supported=true 时为 null） */
  guidance: string | null
}

// ============ ASR（GET/PATCH /api/config/asr） ============

/**
 * ASR 默认模型选择器（对应后端 AsrDefaultModel record）。
 *
 * 对齐 TtsDefaultModel 的设计：ASR 启用后，通过 provider + model 组合
 * 定位到具体的 AsrProvider 实例与模型参数。
 */
export interface AsrDefaultModel {
  /** provider 标识（匹配 providers Map 的 key） */
  provider: string
  /** 模型标识（匹配 provider.models Map 的 key） */
  model: string
}

/**
 * 单个 ASR 提供商定义（对应后端 AsrProviderDefinition record）。
 *
 * type 驱动后端 AsrProviderFactory 创建对应的 provider 实例（如 "dashscope"）。
 * 新增 provider 类型只需后端 factory 加 case + 实现类，不改配置结构。
 *
 * 结构对齐 TtsProviderDefinition：一个 provider 支持多个模型（models），
 * provider 级别仅保留共享字段（baseUrl/apiKey）+ provider 专属扩展参数（extra）。
 */
export interface AsrProviderDefinition {
  /** provider 类型（如 "dashscope"），驱动后端 factory 创建 */
  type: string
  /** API 基础地址（本地部署时指向本地服务，可为 null 使用默认值） */
  baseUrl: string | null
  /** API Key（本地部署时可为 null） */
  apiKey: string | null
  /** provider 专属扩展参数（可为 null/空对象） */
  extra?: Record<string, unknown> | null
  /** 模型映射（key 为模型标识，value 为模型定义），空对象表示无模型 */
  models: Record<string, TtsModelDefinition>
}

/**
 * ASR 段配置值（对应后端 AsrSegmentValue record）。
 *
 * asr 段是 settings.json 中无 yml 默认值的顶层段，由 defaultModel、
 * providers 两字段组成。GET /api/config/asr 与
 * PATCH /api/config/asr 的 values 部分均使用本类型。
 *
 * ASR 无全局 enabled 开关，是否启用由前端按麦克风进入语音模式时触发。
 */
export interface AsrSegmentValue {
  /** 默认模型选择器（provider + model 组合），可为 null */
  defaultModel: AsrDefaultModel | null
  /** ASR 提供商映射（key 为提供商标识，空时为 {}） */
  providers: Record<string, AsrProviderDefinition>
}

// ============ Embedding（GET/PATCH /api/config/embedding） ============

/**
 * 模型选择器（对应后端 ModelSelector record，provider + model 组合）。
 *
 * 用作 memory.embeddingModel（记忆向量化使用的嵌入模型选择），由用户在记忆配置中选择；
 * provider 匹配 embeddingModels.providers 的 key，model 匹配对应 provider.models 的 key。
 */
export interface ModelSelector {
  /** 提供商标识 */
  provider: string
  /** 模型标识 */
  model: string
}

/**
 * 单个 Embedding 模型定义（对应后端 EmbeddingModelDefinition record）。
 *
 * params 的 key 由 provider type 决定：
 * - openai（OpenAI 兼容，可指向火山方舟/阿里百炼/OpenAI 官方等）: model/dimensions
 * - ollama（本地）: model/dimensions
 *
 * 选用 Map 而非强类型的原因：不同 provider type 参数集合差异不大（主要是 model + 可选 dimensions），
 * Map + 前端字段 schema 驱动渲染更简洁，新增 provider type 只需追加前端 schema + 后端 factory case。
 */
export interface EmbeddingModelDefinition {
  /** 模型展示名（如「文本嵌入 3 small」），用于设置页卡片展示与下拉选择 */
  displayName: string
  /** 模型参数（key 为参数名，value 为参数值），空对象表示使用全部默认值 */
  params: Record<string, unknown>
}

/**
 * 单个 Embedding 提供商定义（对应后端 EmbeddingProviderDefinition record）。
 *
 * type 驱动后端 EmbeddingProviderFactory 创建对应的 EmbeddingModel 实例（如 "openai"/"ollama"）。
 * 新增 provider 类型只需后端 factory 加 case + 实现类，不改配置结构。
 *
 * 结构对齐 TtsProviderDefinition：一个 provider 支持多个模型（models），
 * provider 级别仅保留共享字段（baseUrl/apiKey/timeoutSeconds）+ provider 专属扩展参数（extra）。
 */
export interface EmbeddingProviderDefinition {
  /** provider 类型（如 "openai"、"ollama"），驱动后端 factory 创建 */
  type: string
  /** API 基础地址（如 "https://dashscope.aliyuncs.com/compatible-mode/v1" 或 "http://localhost:11434"） */
  baseUrl: string | null
  /** API Key（OpenAI 兼容 provider 必填；Ollama 本地可为 null） */
  apiKey: string | null
  /** 连接/读取超时秒数（null 或 ≤0 使用后端默认值 30） */
  timeoutSeconds?: number | null
  /** provider 专属扩展参数（可为 null/空对象），JSON 对象透传，provider 内部解析 */
  extra?: Record<string, unknown> | null
  /** 模型映射（key 为模型标识，value 为模型定义），空对象表示无模型 */
  models: Record<string, EmbeddingModelDefinition>
}

/**
 * Embedding 段配置值（对应后端 EmbeddingSegmentValue record）。
 *
 * embedding 段是 settings.json 中无 yml 默认值的顶层段（与 tts/asr 段同级），仅由 providers
 * 字段组成。GET /api/config/embedding 与 PATCH /api/config/embedding 的 values 部分
 * 均使用本类型。无全局 enabled 开关、无默认模型——记忆向量化使用哪个 provider+model 组合由
 * memory.embeddingModel（记忆配置）选择决定。
 */
export interface EmbeddingSegmentValue {
  /** Embedding 提供商映射（key 为提供商标识，空时为 {}） */
  providers: Record<string, EmbeddingProviderDefinition>
}

/**
 * Embedding 测试结果（对应后端 EmbeddingTestResult record）。
 *
 * POST /api/config/embedding/test 对测试文本 embed 一次后返回：
 * 向量维度 + 前 SAMPLE_SIZE（10）维分量 + 耗时。用于设置页"测试"按钮展示。
 */
export interface EmbeddingTestResult {
  /** 向量维度（如 1024） */
  dimensions: number
  /** 前 10 维分量（浮点数组，用于直观展示向量是否正常生成） */
  sample: number[]
  /** 本次 embed 耗时（毫秒） */
  costMs: number
}


// ============ 飞书通道（网关 tab 连接器，GET/PATCH /api/config/lark） ============

/**
 * 飞书通道配置（对应后端 LarkConfig record）。
 *
 * 独立于通用段体系，GET /api/config/lark 直接返回本类型（无 SegmentResponse 包装，
 * metadata 恒为空）。PATCH 的 body 为相对段根路径 Map（如 { enabled: true, appId: 'cli_xxx' }），
 * 返回新配置快照。后端保存后发布 LarkConfigChangedEvent 触发通道热生效。
 *
 * allowedUserIds/allowedChatIds 空数组表示不限制（安全边界）。
 */
export interface LarkConfigValue {
  /** 是否启用飞书通道（false 时不建立连接） */
  enabled: boolean
  /** 飞书自建应用 App ID（形如 cli_xxx） */
  appId: string
  /** 飞书自建应用 App Secret */
  appSecret: string
  /** 允许触发的飞书用户 open_id 白名单，空表示不限制 */
  allowedUserIds: string[]
  /** 允许触发的飞书会话 chat_id 白名单，空表示不限制 */
  allowedChatIds: string[]
  /** 卡片 patch 节流间隔（毫秒） */
  patchThrottleMillis: number
  /** 私聊默认项目目录，空表示不支持私聊 */
  defaultPrivateChatDirectory: string
}

// ============ Rules / Yuemo.md（GET /api/rules、GET /api/yuemo-md） ============

/**
 * 单个规则文件信息（对应后端 RuleResponse.RuleInfo）。
 */
export interface RuleInfo {
  /** 来源层级（global 全局级 / project 项目级） */
  scope: ResourceScope
  /** 规则名称（文件名不含扩展名） */
  name: string
  /** 规则文件完整内容（Markdown 文本） */
  content: string
}

/** Rules 响应原始包装结构（GET /api/rules） */
export interface RuleResponse {
  rules: RuleInfo[]
}

/** Yuemo.md 来源层级（与后端 ResourceScope 对齐，YuemoMd 仅 global/project 两种） */
export type YuemoMdScope = ResourceScope

/**
 * 单个 Yuemo.md 文件信息（对应后端 YuemoMdResponse.YuemoMdInfo）。
 */
export interface YuemoMdInfo {
  /** 来源层级（global 全局级 / project 项目级） */
  scope: YuemoMdScope
  /** 文件完整内容（Markdown 文本） */
  content: string
}

/** YuemoMd 响应原始包装结构（GET /api/yuemo-md） */
export interface YuemoMdResponse {
  yuemoMd: YuemoMdInfo[]
}

// ============ Command（GET /api/commands） ============

/**
 * 单个命令信息（对应后端 CommandResponse.CommandInfo）。
 *
 * 命令为内置枚举（CommandType），source 固定为 embedded。
 * 前端 slash 菜单的「命令」分组数据源。
 */
export interface CommandInfo {
  /** 命令名称（如 help） */
  name: string
  /** 命令描述 */
  description: string
  /** 来源标识（固定 embedded） */
  source: ResourceScope
}

/** Command 列表响应（GET /api/commands） */
export interface CommandResponse {
  commands: CommandInfo[]
}

// ============ MessagePart（用户输入结构化 parts） ============

/**
 * 用户输入消息的组成部分（对应后端 MessagePart sealed interface）。
 *
 * 前端 contenteditable 输入框序列化用户输入为 parts 数组发送到后端。
 * 每条消息由若干 part 组成，按顺序拼接为最终 prompt 文本。
 */
export type MessagePart = TextMessagePart | SkillMessagePart | CommandMessagePart | FileMessagePart

/** 文本片段 */
export interface TextMessagePart {
  type: 'text'
  content: string
}

/** 技能 chip */
export interface SkillMessagePart {
  type: 'skill'
  name: string
  source: ResourceScope
}

/** 命令 chip */
export interface CommandMessagePart {
  type: 'command'
  name: string
}

/** 文件/目录引用 chip */
export interface FileMessagePart {
  type: 'file'
  kind: 'file' | 'directory'
  /** 绝对路径（ground truth） */
  path: string
  /** 相对 cwd 路径（显示与乐观标记用） */
  rel: string
}

// ============ 对象存储配置（GET/PATCH /api/config/storage） ============

/**
 * 对象存储 bucket 配置（按用途区分，对应后端 StorageBuckets record）。
 *
 * 不同用途的文件上传到不同 bucket，便于权限隔离与生命周期管理。
 */
export interface StorageBuckets {
  /** 图片 bucket 名 */
  image: string
  /** 音频 bucket 名 */
  audio: string
}

/**
 * 单个对象存储 provider 定义（对应后端 StorageProviderDefinition record）。
 *
 * type 驱动后端 StorageProviderFactory 创建对应的 provider 实例（如 "minio"、"oss"）。
 * 新增 provider 类型只需后端 factory 加 case + 实现类，不改配置结构。
 */
export interface StorageProviderDefinition {
  /** provider 类型（如 "minio"、"oss"），驱动后端 factory 创建 */
  type: string
  /** 端点地址（如 http://127.0.0.1:9000） */
  endpoint: string
  /** 访问密钥 */
  accessKey: string
  /** 秘密密钥 */
  secretKey: string
  /** 各用途 bucket 映射 */
  buckets: StorageBuckets
  /** 公网访问基础 URL（拼接 object key 生成直链） */
  publicBaseUrl: string
  /** 请求超时（毫秒） */
  timeoutMs: number
  /** 单文件最大字节数 */
  maxBytes: number
}

/**
 * 对象存储配置（对应后端 ObjectStorageSettings record）。
 *
 * GET /api/config/storage 返回本类型（非 SegmentResponse 包装，直接返回 record）。
 * PATCH /api/config/storage body 为 { providers: {...} }，返回更新后的完整配置。
 * 启用的 provider 由各模型通过 delivery.provider 指定，不再存在全局"当前 provider"概念。
 */
export interface ObjectStorageSettings {
  /** provider 映射（key 为 provider 标识，如 "minio"） */
  providers: Record<string, StorageProviderDefinition>
}
