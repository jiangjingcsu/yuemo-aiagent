// SessionMessage tagged union —— 与后端 SessionMessage sealed interface 对齐的 3 种变体。
//
// 后端通过 Jackson 序列化 SessionMessage，type() 方法序列化为 "type" 字段（判别字段）。
// 前端用 discriminated union 还原类型安全。消息由事件流投影生成，不是直接持久化的。

// ============ 共享值对象 ============

import type { UsageSnapshot } from './session'

/**
 * 图片附件引用（与后端 MediaRef record 对齐）。
 *
 * - type=image_url（对象存储直链）：url 非空，mediaId 为 null
 * - type=image_base64（本地媒体文件）：url 为 null，mediaId 为 'media_xxx'，mimeType 为 'image/png'
 *   （通过 GET /api/sessions/{sid}/media/{mediaId} 读取图片字节）
 * - base64Data 为旧事件/乐观显示兼容字段（data URL 格式），历史数据可能携带
 */
export interface MediaRef {
  type: string
  url: string
  /** base64 编码的图片数据（data URL 格式），旧事件/乐观显示兼容，非必填 */
  base64Data?: string
  /** 本地媒体文件引用 ID（type=image_base64 时设置），经媒体读取端点拼接完整 URL 渲染 */
  mediaId?: string
  /** 媒体 MIME 类型（如 image/png），type=image_base64 时设置 */
  mimeType?: string
}

/** 模型标识（provider + model 组合） */
export interface ModelSelector {
  provider: string
  model: string
}

/** LLM 调用费用明细 */
export interface Cost {
  input: number | null
  output: number | null
  reasoning: number | null
  total: number | null
}

/** 缓存用量 */
export interface CacheUsage {
  read: number
  write: number
}

/** Token 用量明细 */
export interface TokenUsage {
  input: number
  output: number
  reasoning: number
  cache: CacheUsage | null
}

/**
 * 上下文信息（与后端 ContextInfoResponse 对齐，REST GET /api/session/:id/context 返回）。
 *
 * 携带 ChatContext 的结构化信息：统计快照（始终返回）+ 系统提示词分段元数据 + 消息摘要列表 + 工具白名单。
 * 供前端 ContextPanel 的"其他"tab 展示上下文组成。
 *
 * 按模块拉取：sections 参数指定时，未请求的模块字段为 null（统计快照始终非 null）。
 * 前端合并响应时保留旧 contextInfo 中对应字段的旧值，仅用非 null 字段替换。
 */
export interface ChatContextInfo {
  /** 当前估算 token 数（含 system 段） */
  estimatedTokens: number
  /** 压缩阈值 */
  tokenThreshold: number
  /** 模型最大上下文长度（有效窗口 + 预留输出 token，供进度条全长） */
  maxContextTokens: number
  /** 预留最大输出 token（有效窗口之外的预留段，供进度条预留段） */
  reservedOutputTokens: number
  /** 当前消息条数 */
  messageCount: number
  /** 最近一次压缩产出的消息 ID，null 表示从未压缩 */
  lastCompactionMessageId: string | null
  /** 最近一次压缩的时间戳 epoch millis，null 表示从未压缩 */
  lastCompactionAt: number | null
  /** 压缩进度百分比（0-100） */
  percent: number
  /** 系统提示词分段元数据列表，null 表示本次未请求该模块（按模块拉取时省略） */
  systemSections: ContextSectionInfo[] | null
  /** 项目规则（rules + Yuemo.md）user 消息分段列表，null 表示本次未请求该模块（key 为来源文件路径，content 为各文件内容） */
  ruleSections: ContextSectionInfo[] | null
  /** 消息摘要列表，null 表示本次未请求该模块（含 textPreview 预览和 fullText 全文，全文供前端悬停查看） */
  messages: ContextMessageSummary[] | null
  /** 工具白名单，null 表示本次未请求该模块（含工具名与描述，描述供前端悬停查看） */
  allowedTools: ContextToolInfo[] | null
  /** 已加载工具（固定注入 ∪ 搜索模式动态装载），null 表示本次未请求该模块（含工具名与描述，三模式下与白名单差异显著，SEARCH 模式随 turn 动态增长，由 ContextUpdated SSE 事件驱动增量刷新） */
  loadedTools: ContextToolInfo[] | null
  /** 真实 token 用量账本快照（与 GET /api/session/{id}/usage 同源，始终返回；null 表示无任何用量记录）。前端每次拉取 contextInfo 后据此同步刷新「用量」区块 */
  usage: UsageSnapshot | null
}

/** 系统提示词分段元数据 */
export interface ContextSectionInfo {
  /** 段落标识（如 IDENTITY/RULES/AGENTS 等） */
  key: string
  /** 段落文本长度 */
  textLength: number
  /** 段落完整文本内容（供前端悬停查看全文） */
  content: string
}

/** 消息摘要（含全文，供前端悬停查看） */
export interface ContextMessageSummary {
  /** 消息 ID */
  messageId: string
  /** 消息角色（USER/ASSISTANT/TOOL/SYSTEM/COMPACTION） */
  role: string
  /** 文本预览（截断前 100 字符，用于列表展示） */
  textPreview: string
  /** 完整消息文本（供前端悬停查看全文） */
  fullText: string
  /** 工具调用数量（assistant 消息携带） */
  toolCallsCount: number
  /** 工具响应数量（tool 消息携带） */
  toolResponsesCount: number
}

/** 工具信息（含描述，供前端悬停查看） */
export interface ContextToolInfo {
  /** 工具名 */
  name: string
  /** 工具描述 */
  description: string
}

/** LLM 完成原因（与后端 FinishReason.code() 对齐） */
export type FinishReason = 'stop' | 'length' | 'tool_calls' | 'content_filter' | 'stop_sequence' | 'refusal' | 'pause_turn' | 'error'

/** 错误信息 */
export interface ErrorInfo {
  message: string
  code: string | null
  details: Record<string, unknown> | null
}

// ============ 工具内容块（2 种变体） ============

export interface ToolTextContent {
  type: 'text'
  text: string
}

export interface ToolFileContent {
  type: 'file'
  name: string
  source: string
}

/** 工具内容块 tagged union */
export type ToolContent = ToolTextContent | ToolFileContent

// ============ 工具调用状态（4 种变体） ============

export interface ToolStatePending {
  status: 'pending'
  input: string
}

export interface ToolStateRunning {
  status: 'running'
  structured: unknown
  content: ToolContent[]
}

export interface ToolStateCompleted {
  status: 'completed'
  content: ToolContent[]
  outputPaths: string[] | null
  structured: unknown
}

export interface ToolStateError {
  status: 'error'
  content: ToolContent[]
  structured: unknown
  error: ErrorInfo
}

/** 工具调用状态 tagged union */
export type ToolState = ToolStatePending | ToolStateRunning | ToolStateCompleted | ToolStateError

// ============ Assistant 消息内容块（3 种变体） ============

export interface AssistantText {
  type: 'text'
  id: string
  text: string
}

export interface AssistantReasoning {
  type: 'reasoning'
  id: string
  text: string
  /** 推理开始时间戳（ISO 字符串，来自 ReasoningStarted 事件），用于历史回放计算推理耗时 */
  startedAt?: string
  /** 推理结束时间戳（ISO 字符串，来自 ReasoningEnded 事件），用于历史回放计算推理耗时 */
  endedAt?: string
}

export interface AssistantTool {
  type: 'tool'
  id: string
  name: string
  provider: string | null
  /** 工具调用入参（来自 ToolCalled 事件，调用快照不随状态变化） */
  input: Record<string, unknown>
  state: ToolState
  createdAt: string
  ranAt: string | null
  completedAt: string | null
  prunedAt: string | null
}

/** Assistant 消息内容块 tagged union */
export type AssistantContent = AssistantText | AssistantReasoning | AssistantTool

// ============ SessionMessage 3 种变体 ============

/** 用户消息 */
export interface UserMessage {
  type: 'user'
  id: string
  /** 该用户消息触发的 turn 的唯一标识 */
  turnId: string
  createdAt: string
  /** 事件元数据（如 childSessionId 等转发信息），普通消息为 null */
  metadata: Record<string, unknown> | null
  text: string
  files: string[] | null
  agents: string[] | null
  /** 用户消息携带的图片附件列表，空数组表示无附件 */
  media: MediaRef[]
}

/** AI 回复消息（含多块内容） */
export interface AssistantMessage {
  type: 'assistant'
  id: string
  /** 该 assistant 消息归属的 turn 的唯一标识（与触发它的 UserMessage.turnId 一致） */
  turnId: string
  createdAt: string
  /** 事件元数据（如 childSessionId 等转发信息），普通消息为 null */
  metadata: Record<string, unknown> | null
  completedAt: string | null
  agent: string | null
  model: ModelSelector | null
  content: AssistantContent[]
  finish: FinishReason | null
  /** turn 终结原因 code（与后端 TurnEndReason.code() 对齐），null 表示 turn 未终结/失败无终结原因 */
  endReason: string | null
  cost: Cost | null
  tokens: TokenUsage | null
  error: ErrorInfo | null
}

/** 上下文压缩消息 */
export interface CompactionMessage {
  type: 'compaction'
  id: string
  createdAt: string
  /** 事件元数据（如 childSessionId 等转发信息），普通消息为 null */
  metadata: Record<string, unknown> | null
  reason: string
  summary: string
  /** 近端消息段第一条消息的源事件 seq，null 表示 recent 为空（与后端 CompactionMessage.tailStartSeq 对齐） */
  tailStartSeq: number | null
  /** 归属的 turn ID（自动压缩=触发压缩的当前 turn 的 turnId；手动压缩=CompactionMessage.id 自身） */
  turnId: string
}

/** SessionMessage tagged union -- 3 种变体 */
export type SessionMessage = UserMessage | AssistantMessage | CompactionMessage

/** 所有消息类型 code（与后端 type() 返回值对齐） */
export const MESSAGE_TYPE = {
  USER: 'user',
  ASSISTANT: 'assistant',
  COMPACTION: 'compaction'
} as const

/** 类型守卫：是否为 AssistantMessage */
export function isAssistantMessage(msg: SessionMessage): msg is AssistantMessage {
  return msg.type === MESSAGE_TYPE.ASSISTANT
}

/** 类型守卫：是否为 UserMessage */
export function isUserMessage(msg: SessionMessage): msg is UserMessage {
  return msg.type === MESSAGE_TYPE.USER
}

/** 类型守卫：是否为 AssistantContent 的 AssistantTool */
export function isAssistantTool(c: AssistantContent): c is AssistantTool {
  return c.type === 'tool'
}
