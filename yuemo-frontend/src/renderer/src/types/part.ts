// Part 模型 —— 对齐 opencode 的 Part 概念，用于 UI 渲染时按 Part 分组。
//
// 与后端 AssistantContent 的区别：
// - AssistantContent 是消息内的内容块（扁平列表），用于消息序列化
// - Part 是 UI 渲染单元，额外携带 messageId/sessionID/time 等渲染元信息，
//   支持按 PartGroup 折叠连续的 context 工具
//
// 当前只实现 6 种核心 Part 类型，覆盖后端事件支持的所有渲染场景。
// 设计文档：docs/plans/2026-07-17-event-display-align-opencode-design.md 第 5.2 节

import type { ErrorInfo, ToolContent } from './session-message'

// ============ Part 共享基础 ============

/** 所有 Part 的共享字段 */
export interface PartBase {
  /** Part 唯一 ID（textId / reasoningId / callId / stepId / messageId 等） */
  id: string
  /** 所属会话 ID */
  sessionID: string
  /** 所属 turn 的 ID（Part 按 turn 分组渲染，值为 turnId） */
  messageId: string
  /** Part 类型判别字段 */
  type: string
}

// ============ 6 种核心 Part ============

/** 文本 Part（流式累积，TextEnded 后定稿） */
export interface TextPart extends PartBase {
  type: 'text'
  text: string
  time?: { start: number; end?: number }
}

/** 推理 Part（流式累积，ReasoningEnded 后定稿） */
export interface ReasoningPart extends PartBase {
  type: 'reasoning'
  text: string
  time?: { start: number; end?: number }
}

/** 工具调用 Part（5 态状态机：pending → running → asking? → completed/error） */
export interface ToolPart extends PartBase {
  type: 'tool'
  /** 工具调用 ID（与后端 callId 对齐） */
  callId: string
  /** 工具名（PascalCase：Read/Glob/Grep/...） */
  tool: string
  /** 工具调用入参（来自 ToolCalled 事件，调用快照不随状态变化） */
  input: Record<string, unknown>
  state: ToolPartState
  time: { created: number; ran?: number; completed?: number }
}

/** Step 开始 Part（标记一个 step 的开始，UI 通常不渲染） */
export interface StepStartPart extends PartBase {
  type: 'step-start'
}

/** Step 结束 Part（标记一个 step 的结束，UI 通常不渲染） */
export interface StepFinishPart extends PartBase {
  type: 'step-finish'
  reason: string
  cost: number | null
  tokens: { input: number; output: number; reasoning: number } | null
}

/** 上下文压缩 Part（标记一次上下文压缩，UI 通常不渲染） */
export interface CompactionPart extends PartBase {
  type: 'compaction'
  reason: string
  summary: string
}

/**
 * Subagent 容器 Part（可折叠，内部包含子 Part 列表）。
 *
 * 对齐 TRAE Code 风格：subagent 作为主对话内的可折叠块显示，
 * 头部显示 agent 名 + 任务描述，展开后缩进显示内部的文本/推理/工具/嵌套 subagent。
 */
export interface SubagentPart extends PartBase {
  type: 'subagent'
  /** 子会话 ID（用于事件路由） */
  childSessionId: string
  /** Agent 名称（如 "Search Agent"） */
  agentName: string
  /** 任务描述（折叠状态下显示在标题行） */
  task: string
  /** 递归深度（主=0，每嵌套一层 +1） */
  depth: number
  /** 执行状态 */
  state: 'running' | 'completed' | 'error'
  /** 错误信息（state=error 时） */
  error?: ErrorInfo
  /** 子 Part 列表（嵌套的文本/推理/工具/嵌套 subagent） */
  children: Part[]
  /** 完成时间戳（state!=running 时） */
  time?: { start: number; end?: number }
}

/** Part tagged union */
export type Part =
  | TextPart
  | ReasoningPart
  | ToolPart
  | StepStartPart
  | StepFinishPart
  | CompactionPart
  | SubagentPart

// ============ Todo（TodoWrite 工具的结构化结果，前端右侧栏渲染用） ============

/**
 * Todo 任务状态（与后端 com.yuemo.ai.chat.domain.enums.TodoStatus 的 @JsonValue code 对齐）。
 */
export type TodoStatus = 'pending' | 'in_progress' | 'completed' | 'cancelled'

/**
 * Todo 任务优先级（与后端 com.yuemo.ai.chat.domain.enums.TodoPriority 的 @JsonValue code 对齐）。
 */
export type TodoPriority = 'high' | 'medium' | 'low'

/**
 * Todo 任务项（与后端 com.yuemo.ai.chat.domain.model.todo.TodoItem record 对齐）。
 *
 * 数据来源：TodoWriteToolExecutor 通过 ToolExecutionResult.structured 返回 TodoOutput，
 * 经 SSE 推送到前端。session-projector 在 onToolSuccess 中提取并维护，TodoPanel 渲染。
 */
export interface TodoItem {
  content: string
  status: TodoStatus
  priority?: TodoPriority | null
}

// ============ ToolPart 状态机（5 态，与 session-message.ts 的 ToolState 对齐） ============

/** 用户问题询问的单题结构（从 UserQuestionAskedData.questions 提取） */
export interface UserQuestionItem {
  /** 问题文本 */
  question: string
  /** 问题标题（短标签） */
  header: string
  /** 是否多选 */
  multiSelect: boolean
  /** 选项列表 */
  options: Array<{ label: string; description: string }>
}

export interface ToolPartStatePending {
  status: 'pending'
  /** 流式累积中的输入字符串 */
  input: string
}

export interface ToolPartStateRunning {
  status: 'running'
  structured: unknown
  content: ToolContent[]
}

/**
 * 工具询问用户中（权限询问 / 用户问题询问，阻塞等待用户回复）。
 *
 * 状态机位置：running → asking → completed/error（询问被 resolve 后转回运行态或终态）。
 * - askKind='permission'：权限询问，使用 inputJson 渲染工具入参
 * - askKind='user_question'：用户问题询问，使用 questions 渲染问题列表
 */
export interface ToolPartStateAsking {
  status: 'asking'
  /** 询问类型：权限询问 / 用户问题询问 */
  askKind: 'permission' | 'user_question'
  /** 询问唯一 id（关联 resolve 请求） */
  askId: string
  /** 工具调用 id（与 ToolPart.callId 一致，冗余存储便于 resolve 时取出） */
  callId: string
  /** 子 session id（subagent 场景，main agent 为 null） */
  childSessionId: string | null
  /** 工具名 */
  toolName: string
  /** 输入参数 JSON 原文（权限询问用） */
  inputJson?: string
  /** 用户问题列表（用户问题询问用） */
  questions?: UserQuestionItem[]
  /** 创建时间 */
  createdAt: string
}

export interface ToolPartStateCompleted {
  status: 'completed'
  content: ToolContent[]
  outputPaths: string[] | null
  structured: unknown
}

export interface ToolPartStateError {
  status: 'error'
  content: ToolContent[]
  structured: unknown
  error: ErrorInfo
}

export type ToolPartState =
  | ToolPartStatePending
  | ToolPartStateRunning
  | ToolPartStateAsking
  | ToolPartStateCompleted
  | ToolPartStateError

// ============ PartGroup + PartRef（用于 groupParts 折叠） ============

/** Part 引用（避免在 group 结构中重复拷贝整个 Part 对象） */
export interface PartRef {
  messageId: string
  partID: string
}

/**
 * Part 分组。
 * - `part`：单个 Part（普通渲染单元，如文本/推理/工具）
 * - `context`：连续的 context 类工具组（Read/Glob/Grep），折叠为单个 UI 单元
 * - `subagent`：subagent 容器块（可折叠，内部包含子 Part 列表）
 */
export type PartGroup =
  | { key: string; type: 'part'; ref: PartRef }
  | { key: string; type: 'context'; refs: PartRef[] }
  | { key: string; type: 'subagent'; ref: PartRef }
