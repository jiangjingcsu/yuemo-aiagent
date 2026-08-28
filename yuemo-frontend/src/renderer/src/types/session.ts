// 会话域模型 TS 类型 —— 与后端 SessionInfoResponse / AgentResponse / ModelResponse 对齐。
//
// 对齐 opencode 的 Session 概念。
// 消息类型见 session-message.ts，事件类型见 events.ts + event-envelope.ts。

import type { Cost, TokenUsage, UserMessage, AssistantMessage, CompactionMessage } from './session-message'
import type { ResourceScope } from './api'

/** 会话状态（与后端 SessionStatus.code() 对齐） */
export type SessionStatus = 'active' | 'archived' | 'deleted'

/**
 * 权限模式（与后端 PermissionMode.code() 对齐，控制工具执行时的权限检查行为）。
 *
 * - default：默认模式，按规则评估
 * - accept_edits：自动接受文件编辑
 * - plan：计划模式，仅只读
 * - bypass_permissions：跳过权限提示（危险）
 */
export type PermissionMode = 'default' | 'accept_edits' | 'plan' | 'bypass_permissions'

/** 权限模式选项（用于下拉菜单渲染） */
export interface PermissionModeOption {
  code: PermissionMode
  /** 短名（聊天框按钮展示，与工具模式一致只显示前 4 个字） */
  label: string
  /** 完整说明（下拉展开、按钮 tooltip 展示全量语义） */
  desc: string
}

/** 工具管理模式（与后端 ToolMode 对齐，控制工具暴露给 LLM 的策略） */
export type ToolMode = 'all' | 'hidden' | 'search'

/** 工具管理模式选项（用于下拉菜单渲染） */
export interface ToolModeOption {
  code: ToolMode
  /** 短名（聊天框按钮 / 下拉项简洁展示） */
  label: string
  /** 完整说明（下拉展开、按钮 tooltip 展示全量语义） */
  desc: string
}

/** 后端支持的 3 种工具管理模式（顺序即下拉展示顺序） */
export const TOOL_MODES: ToolModeOption[] = [
  { code: 'all', label: '全量模式', desc: '全量模式：所有工具直接注入 tools 数组，随时可调' },
  { code: 'hidden', label: '隐藏模式', desc: '隐藏模式：非核心工具懒加载，经元工具两步调用，tools 数组固定保持 KV 缓存稳定' },
  { code: 'search', label: '搜索模式', desc: '搜索模式：发现工具后动态加入 tools 数组，工具集变化致 KV 缓存失效' }
]

/** 后端支持的 4 种权限模式（顺序即下拉展示顺序） */
export const PERMISSION_MODES: PermissionModeOption[] = [
  { code: 'default', label: '默认模式', desc: '默认模式：按规则评估' },
  { code: 'accept_edits', label: '自动编辑', desc: '自动编辑：自动接受文件编辑' },
  { code: 'plan', label: '计划模式', desc: '计划模式：仅只读' },
  { code: 'bypass_permissions', label: '完全访问', desc: '完全访问：跳过权限提示（危险）' }
]

/**
 * 会话信息（对应后端 SessionInfoResponse）。
 *
 * 不含消息列表——消息通过 /api/session/:id/event SSE 事件流
 * 由前端 SessionProjector 实时投影（SSE-only 策略，不使用 REST /message 端点）。
 */
export interface SessionInfo {
  id: string
  title: string | null
  status: SessionStatus
  /** 工作区 ID（前端调用其他端点用） */
  workspaceId: string
  /** 工作目录路径（前端显示用） */
  directory: string
  /** 当前 agent 名称，可 null */
  agent: string | null
  /** 模型提供商，可 null */
  provider: string | null
  /** 模型名称，可 null */
  model: string | null
  /** 当前权限模式 code（default/accept_edits/plan/bypass_permissions） */
  permissionMode: PermissionMode
  /** 会话级 TTS 播报开关（per-session，新建会话默认 false） */
  ttsEnabled: boolean
  /** 工具管理模式（all/hidden/search，创建后不可变，前端只读显示） */
  toolMode: ToolMode
  /** 累计成本 */
  cost: number | null
  /** 累计 token 用量，可 null */
  tokens: TokenUsage | null
  createdAt: string
  updatedAt: string
}

/** 会话摘要（用于列表展示，结构与 SessionInfo 相同） */
export type SessionSummary = SessionInfo

/** Agent 信息（对应后端 AgentResponse.AgentInfo） */
export interface Agent {
  /** Agent 内部名称（注册 key） */
  name: string
  /** UI 显示名称 */
  displayName: string
  /** 头像 emoji（可空） */
  avatar: string | null
  description: string
  modelProvider: string | null
  modelName: string | null
  /** 是否隐藏（hidden=true 的 Agent 不出现在用户主列表，但仍可在设置页查看并打"隐藏"标签） */
  hidden: boolean
  tools: string[]
  /** 资源来源层级 code（embedded/global/project），前端按此字段分组显示 */
  scope: ResourceScope
}

/**
 * 模型信息（前端拍平后的结构）。
 *
 * 后端 /models 返回 {providers: [{provider, providerName, models: [{model, displayName}]}]} 分组结构，
 * 前端 api 层拍平为该结构，每个模型附带其所属 provider 信息。
 */
export interface ModelInfo {
  /** 模型标识（对应后端 ModelInfo.model） */
  model: string
  /** 显示名称（对应后端 ModelInfo.displayName） */
  displayName: string
  /** 提供商标识（来自 ProviderModels.provider） */
  provider: string
  /** 提供商显示名称（来自 ProviderModels.providerName） */
  providerName: string
  /** 是否支持多模态（图片输入等），控制聊天框图片按钮的显示 */
  multimodal: boolean
  /** 图片投递方式（{ mode, provider }），控制 InputBar 图片处理链路。
   *  mode：url=对象存储上传 / base64=直接编码；provider：对象存储 provider key（仅 mode=url 时有意义）。
   *  未设置时视为 { mode: 'url', provider: null }；仅 multimodal=true 时有意义 */
  delivery?: ModelDelivery
}

// ============ 图片投递方式（delivery） ============

/**
 * 图片投递方式（对应后端 Delivery record）。
 *
 * @param mode 投递模式（url=对象存储上传 / base64=直接 base64 编码）
 * @param provider 对象存储 provider key（仅 mode=url 时有意义，null 时后端回退第一个已配置 provider）
 */
export interface ModelDelivery {
  mode: 'url' | 'base64'
  provider: string | null
}

/** 默认投递方式（模型未配置 delivery 时使用）：Base64（无需对象存储即可投递多模态/音频） */
export const DEFAULT_DELIVERY: ModelDelivery = { mode: 'base64', provider: null }

/** 模型未配置 maxTokens 时的默认最大输出 token（与后端 ContextWindowRules/ChatModelRegistry 对齐，统一 32000） */
export const DEFAULT_MAX_TOKENS = 32000

/** 模型未配置 inputMaxTokens 时的默认最大上下文窗口（与后端 ContextWindowRules 对齐，保持 128000） */
export const DEFAULT_INPUT_MAX_TOKENS = 128000

/** delivery 模式下拉选项（AddModelDialog / EditModelDialog 共用） */
export const DELIVERY_OPTIONS = [
  { label: 'URL（对象存储上传）', value: 'url' as const },
  { label: 'Base64（直接编码）', value: 'base64' as const }
]

// ============ Turn 聚合（与后端 TurnDTO / TurnListResponse 对齐） ============

/**
 * Turn 聚合视图（对应后端 TurnDTO record）。
 *
 * turn=message 模型：一个 turn = 同 turnId 的所有 SessionMessage 聚合。
 * 前端按 turn 渲染对话流，一个 turn 内的 user/assistant/compaction 一起显示。
 */
export interface TurnDTO {
  /** turn 唯一标识（独立生成，"turn_" 前缀；同 turnId 的所有消息归为一个 turn） */
  turnId: string
  /** 触发该 turn 的用户消息，可 null（手动压缩 turn 无用户输入） */
  user: UserMessage | null
  /** 该 turn 的 AI 回复消息，可 null（手动压缩 turn 无 AI 回复；turn 进行中尚无） */
  assistant: AssistantMessage | null
  /** 该 turn 内的压缩消息列表（自动压缩 0~N 条；手动压缩 1 条），不可为 null */
  compaction: CompactionMessage[]
  /** 该 turn 最后一条消息的 durable seq，前端据此与 SSE 增量衔接 */
  lastSeq: number
}

/**
 * Turn 列表响应（对应后端 TurnListResponse record）。
 *
 * GET /api/session/:id/turn 返回类型，按 lastSeq 升序排列。
 */
export interface TurnListResponse {
  /** turn 列表（按 lastSeq 升序） */
  turns: TurnDTO[]
  /** 下一页游标（当前页首条 turn 的 turnId），null 表示已到最早 */
  nextCursor: string | null
  /** 会话内 turn 总数（不受游标/分页影响，供左侧导航栏填充骨架） */
  totalTurns: number
}

/**
 * Turn 变更响应（对应后端 TurnMutationResponse record）。
 *
 * DELETE /api/session/:id/turn/:turnId 与 POST /api/session/:id/turn/:turnId/rollback 的返回类型。
 * 后端在事件流物理变更后返回权威剩余 turn 数，前端据此判断会话是否已清空（remainingTurns === 0 时
 * 应级联删除整个会话），避免前端用「已加载的分页消息子集」推断导致误删整个会话。
 */
export interface TurnMutationResponse {
  /** 实际删除的事件行数（0 表示目标 turn 不存在或事件流为空） */
  deleted: number
  /** 变更后会话内剩余 turn 总数（权威值，不受前端分页影响） */
  remainingTurns: number
}

// ============ Token 用量账本（与后端 UsageSnapshot / UsageTotals 对齐） ============

/**
 * 单次/累计 token 用量合计（对应后端 UsageTotals record）。
 *
 * 由 LLM 返回的 usage 累计而成，是真实 token 消耗（非字符估算）。
 * cacheRead 为缓存命中读取 token，cacheWrite 为缓存写入 token。
 */
export interface UsageTotals {
  input: number
  output: number
  reasoning: number
  cacheRead: number
  cacheWrite: number
  cost: Cost | null
}

/** Step 维度用量快照（对应后端 UsageSnapshot.StepUsageSnapshot record） */
export interface StepUsageSnapshot {
  stepId: string
  /** 该 step 内 LLM 自己的调用用量 */
  ownUsage: UsageTotals
}

/** Turn 维度用量快照（对应后端 UsageSnapshot.TurnUsageSnapshot record） */
export interface TurnUsageSnapshot {
  turnId: string
  /** turn 级总用量（所有 step 累计） */
  turnTotals: UsageTotals
  /** turn 完成时间戳 ISO 字符串，null 表示 turn 进行中 */
  finishedAt: string | null
  /** 该 turn 内所有 step 的账本快照，key=stepId */
  steps: Record<string, StepUsageSnapshot>
}

/**
 * Session 完整用量快照（对应后端 UsageSnapshot record）。
 *
 * 三层嵌套：session 级累计 + turn 级明细（含 step 可下钻）。
 * 由 REST GET /api/session/{id}/usage 返回；turn 执行中该快照含实时累计的 step 明细。
 */
export interface UsageSnapshot {
  sessionId: string
  /** session 级累计用量 */
  sessionTotals: UsageTotals
  /** 所有 turn 的账本快照，key=turnId */
  turns: Record<string, TurnUsageSnapshot>
}
