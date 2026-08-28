// SessionEvent 33 种变体 -- 与后端 SessionEvent sealed interface 对齐。
//
// 事件是事实（fact），不可修改。Message 是事件的投影（projection）。
// 20 种 durable 事件持久化到 jsonl，13 种 live delta 仅 SSE 推送。
//
// turn=message 模型：一次用户输入 = 一个 turn = 一条 AssistantMessage。
// TurnStarted/TurnEnded/TurnFailed 标记 turn 边界；step 事件携带 turnId 归属到对应 turn。
// turn 内所有 step 的内容（文本/推理/工具）聚合到同一条 AssistantMessage。
//
// 事件分组：
//   - Session（2种，全 durable）
//   - Context（2种，全 live）-- ContextUpdated 高频轻量统计 + ContextChangedSignal 低频结构变更信号
//   - Step（4种，3 durable + 1 live）-- StepRetrying 为 live
//   - Turn（3种，全 durable）
//   - Text 流式（3种，2 durable + 1 live）
//   - Reasoning 流式（3种，2 durable + 1 live）
//   - Audio 流式（4种，全 live）-- TTS 文字转语音的流式音频事件，不投影为消息
//   - Tool（3种，全 durable）-- 拆分为 ToolStarted + ToolSuccess + ToolFailed
//   - Compaction（4种，3 durable + 1 live）
//   - Interaction（2种，全 live）-- UserQuestionAsked + PermissionAsked

import type {
  ErrorInfo,
  ModelSelector,
  ToolContent,
  FinishReason,
  Cost,
  TokenUsage
} from './session-message'

/**
 * 图片附件引用（与后端 com.yuemo.ai.chat.domain.model.chatcontext.MediaRef 对齐）。
 * 当前 type 固定为 "image_url"，url 为后端上传接口返回的公网直链。
 */
export interface MediaRef {
  type: string
  url: string
}

// ============ Session + Context（4种：2 durable Session + 2 live Context） ============

/** prompt 通过校验被接受入队 */
export interface PromptAdmittedData {
  sessionId: string
  promptMessageId: string
  prompt: string
  timestamp: string
}

/** 用户提交 prompt */
export interface PromptedData {
  sessionId: string
  /** 该事件所属 turn 的唯一标识 */
  turnId: string
  promptMessageId: string
  /** 用户输入文本（含 <skill name="xxx" /> 标记，前端解析标记渲染为 chip） */
  prompt: string
  /** 用户通过 / 引用的 skill 名称列表（前端显示时忽略此字段） */
  referencedSkills: string[]
  /** skill name -> description 映射（前端显示时忽略此字段，仅供后端 MessageStore 替换标记） */
  skillDescriptions: Record<string, string>
  /** 用户消息图片附件列表（与后端 List<MediaRef> 对齐），空数组表示无附件 */
  media: MediaRef[]
  timestamp: string
}

/** 上下文更新 */
export interface ContextUpdatedData {
  sessionId: string
  /** ChatContext 快照（含 token 数、阈值、消息条数、压缩状态） */
  snapshot: ChatContextSnapshot
  /**
   * 本次结构变化的模块标记集合（后端 ContextChangedSignal 已删除，职责并入本事件）。
   * 存在时前端据此按模块拉取最新详情；缺省/为空表示仅统计值变化、无结构变更，前端无需刷新详情。
   */
  changedSections?: ChangedSection[]
  timestamp: string
}

/**
 * 上下文变更分区标记（与后端 ChangedSection 枚举对齐）。
 *
 * 后端 ContextChangedSignal.changedSections 元素类型，标识 ChatContext 哪个分区发生了结构变化。
 * 前端据此决定拉取哪些分区的最新详情，或做 UI 局部刷新指示。
 */
export type ChangedSection = 'system' | 'messages' | 'tools'

/**
 * 上下文变更信号（live-only，携带分区标记）。
 *
 * 后端在 ChatContext 分区结构变化时推送（Prompted/工具结果/StepEnded/压缩完成/agent 切换/turn 终结），
 * 携带 changedSections 标识本次变化的分区。前端收到后主动调用 getContextInfo 拉取最新详情。
 * 与 ContextUpdatedData（轻量统计快照）不同——本事件仅作触发拉取的信号，不携带分区详情。
 */
export interface ContextChangedSignalData {
  sessionId: string
  timestamp: string
  /** 本次变化的分区标记集合（非空，至少包含一个元素） */
  changedSections: ChangedSection[]
}

/**
 * ChatContext 快照（与后端 ChatContextSnapshot record 对齐）。
 *
 * 用于 ContextUpdated SSE 事件和 REST 查询，携带 ChatContext 的核心统计字段。
 * percent 由前端派生计算（estimatedTokens / tokenThreshold * 100）。
 */
export interface ChatContextSnapshot {
  /** 当前估算 token 数（含 system 段） */
  estimatedTokens: number
  /** 压缩阈值（超过此值触发压缩） */
  tokenThreshold: number
  /** 模型最大上下文长度（有效窗口 + 预留输出 token） */
  maxContextTokens?: number
  /** 预留最大输出 token（有效窗口之外的预留段） */
  reservedOutputTokens?: number
  /** 当前消息条数 */
  messageCount: number
  /** 最近一次压缩产出的消息 ID，null 表示从未压缩 */
  lastCompactionMessageId: string | null
  /** 最近一次压缩的时间戳 epoch millis，null 表示从未压缩 */
  lastCompactionAt: number | null
}

// ============ 会话标题更新（1种，durable） ============

/**
 * 会话标题更新（durable，落盘 + SSE 推送）。
 *
 * 后端在 AI 回复完成后自动生成会话标题时推送。前端据此实时更新会话列表标题。
 */
export interface SessionTitleUpdatedData {
  sessionId: string
  /** 更新后的标题（保证非空非 blank） */
  title: string
  timestamp: string
}

// ============ Step（4种，3 durable + 1 live） ============

/** 推理 Step 开始 */
export interface StepStartedData {
  sessionId: string
  /** 该 step 所属 turn 的唯一标识（独立生成，与 messageId 解耦），用于把 step 内事件路由到对应 turn */
  turnId: string
  stepId: string
  agent: string | null
  model: ModelSelector | null
  timestamp: string
}

/** 推理 Step 结束 */
export interface StepEndedData {
  sessionId: string
  /** 该 step 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  finish: FinishReason
  cost: Cost | null
  tokens: TokenUsage | null
  files: string[] | null
  timestamp: string
}

/** 推理 Step 失败 */
export interface StepFailedData {
  sessionId: string
  /** 该 step 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  error: ErrorInfo
  timestamp: string
}

/**
 * 推理 Step 自动重试中（live-only，不持久化）
 *
 * LLM 流式响应失败后，advisor 在触发自动重试前推送本事件。
 * 前端收到后：1. 清空当前 step 已累积的 text/reasoning chunk；2. 显示"正在重试（第 N 次）"状态。
 */
export interface StepRetryingData {
  sessionId: string
  /** 该 step 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  /** 重试次数（1=首次重试，2=第二次重试，...） */
  attempt: number
  /** 触发重试的错误信息（已分类，retryable=true） */
  error: ErrorInfo
  timestamp: string
}

// ============ Turn（3种，全 durable） ============

/** subagent 父侧关系信息（main agent 场景为 undefined，subagent 场景非 null） */
export interface ParentInfoData {
  parentSessionId: string
  parentTurnId: string
  parentStepId: string
  agentName: string
  depth: number
  task: string
}

/** Turn 开始（一次 AI 回复的起点） */
export interface TurnStartedData {
  sessionId: string
  /** turn 唯一标识（独立生成，"turn_" 前缀，与 messageId 解耦） */
  turnId: string
  /** 触发该 turn 的用户消息 ID */
  userMessageId: string
  /** 该 turn 产出的 AI 回复消息 ID */
  assistantMessageId: string
  agent: string | null
  model: ModelSelector | null
  timestamp: string
  /** subagent 父侧关系信息，main agent 为 undefined（后端 NON_NULL 序列化省略） */
  parentInfo?: ParentInfoData
}

/** Turn 正常结束（一次 AI 回复完成） */
export interface TurnEndedData {
  sessionId: string
  turnId: string
  timestamp: string
  /** turn 终结原因 code（与后端 TurnEndReason.code() 对齐：normal/step_limit_reached/output_truncated/user_cancelled） */
  endReason: string
  /** subagent 父侧关系信息，main agent 为 undefined */
  parentInfo?: ParentInfoData
}

/** Turn 失败结束（一次 AI 回复以错误定稿） */
export interface TurnFailedData {
  sessionId: string
  turnId: string
  error: ErrorInfo
  timestamp: string
  /** subagent 父侧关系信息，main agent 为 undefined */
  parentInfo?: ParentInfoData
}

// ============ Text 流式（3种，2 durable + 1 live） ============

/** 文本流开始（durable） */
export interface TextStartedData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  textId: string
  timestamp: string
}

/** 文本流增量（live-only，不持久化） */
export interface TextDeltaData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  textId: string
  delta: string
  timestamp: string
}

/** 文本流结束，携带完整文本（durable） */
export interface TextEndedData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  textId: string
  text: string
  timestamp: string
}

// ============ Reasoning 流式（3种，2 durable + 1 live） ============

/** 推理流开始（durable） */
export interface ReasoningStartedData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  reasoningId: string
  timestamp: string
}

/** 推理流增量（live-only） */
export interface ReasoningDeltaData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  reasoningId: string
  delta: string
  timestamp: string
}

/** 推理流结束，携带完整推理文本（durable） */
export interface ReasoningEndedData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  reasoningId: string
  /** 本推理段对应的 metadata key（与解析 key 一致，供全链路以同一 key 回传给 LLM）；老数据可能缺失 */
  reasoningKey?: string
  text: string
  timestamp: string
}

// ============ Audio 流式（4种）—— TTS 文字转语音的流式音频事件 ============
// 设计：音频事件与 turn/step/session 生命周期解耦，AudioStarted/AudioEnded/AudioFailed 持久化到
// 独立音频事件文件（<sessionId>.audio.jsonl），AudioDelta 为 live-only（transient，不落盘）。
// 前端按 audioId（per-step 独立 ID）聚合，step 内多分段（segmentId）顺序播放。

/**
 * 音频流开始（音频流 durable + SSE）。
 *
 * 后端在 TTS 触发策略命中时推送，携带关联的 audioId 与分段文本。
 * 前端据此创建播放器准备接收 AudioDelta；分段文本供历史回放时展示归属。
 */
export interface AudioStartedData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  /** 音频流 ID（per-step 独立生成，前端播放聚合键，与 stepId 解耦） */
  audioId: string
  /** TTS 分段序号（int，audioId 内从 0 起连续递增，前端据此顺序播放） */
  segmentId: number
  /** 本分段待合成的文本 */
  text: string
  /** 本段合成产出的音频格式（扩展名无前缀，如 "mp3"/"wav"/"aiff"，后端下发，前端据此确定 MIME）；
   * 兼容旧持久化事件可能缺失（前端回退到字节前缀嗅探） */
  format?: string
  timestamp: string
}

/**
 * 音频流增量（live-only，不持久化）。
 *
 * TTS 合成的音频块字节（后端 byte[] 序列化为 base64 字符串），前端按 audioId 聚合解码后顺序播放。
 */
export interface AudioDeltaData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  /** 音频流 ID */
  audioId: string
  /** TTS 分段序号 */
  segmentId: number
  /** base64 编码的音频块数据（后端 byte[] audioChunk 序列化所得） */
  audioChunk: string
  timestamp: string
}

/** TTS 分段合成结果元信息（与后端 TtsSegmentMeta 对齐） */
export interface TtsSegmentMeta {
  segmentId: number
  /** 本分段合成的文本 */
  text: string
  /** 音频文件引用（相对工作区音频根目录的相对路径，历史回放按此拉取字节） */
  audioRef: string
  /** 音频时长（毫秒） */
  durationMs: number
}

/**
 * 音频流结束（音频流 durable + SSE）。
 *
 * TTS 合成完成时推送，携带分段元信息（含 audioRef，指向已持久化音频文件，历史回放据此拉取字节）。
 * 音频事件与 turn/step/session 生命周期解耦，turn 结束后落盘与播放在仍正常进行。
 */
export interface AudioEndedData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  /** 音频流 ID */
  audioId: string
  /** TTS 分段序号 */
  segmentId: number
  /** 分段合成元信息（含 audioRef/durationMs） */
  meta: TtsSegmentMeta
  timestamp: string
}

/**
 * 音频流失败（音频流 durable + SSE）。
 *
 * TTS 合成失败时推送，前端据此停止播放并显示错误状态（配合 AudioStarted.text 提供分段文本）。
 */
export interface AudioFailedData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  stepId: string
  /** 音频流 ID */
  audioId: string
  /** TTS 分段序号 */
  segmentId: number
  /** 错误信息 */
  error: { message: string; code: string; details: Record<string, unknown> | null; retryable: boolean | null }
  timestamp: string
}

// ============ Tool（3种，全 durable）—— 拆分为 ToolStarted + ToolSuccess + ToolFailed ============

/**
 * 工具执行成功 payload（ToolSuccess.result 字段类型）。
 *
 * 与后端 com.yuemo.ai.chat.domain.model.session.event.ToolResult 对齐。
 * 封装工具成功时的三类输出：structured 给前端、content 给 LLM/前端、outputPaths 外置文件路径。
 */
export interface ToolResult {
  /** 给前端展示的结构化数据（如搜索结果数组），可 null */
  structured: unknown
  /** 给 LLM 的可读内容块列表，可能含 ToolOutputStore 外置后的预览 + marker */
  content: ToolContent[]
  /** 外置文件路径列表（content 超阈值时由 ToolOutputStore 写入），空列表表示未外置 */
  outputPaths: string[]
}

/**
 * 工具开始事件。
 *
 * 由后端 SessionEventToolListener.onToolStart 在工具调用发起时发布。
 * type: session.next.tool.started, durable: true。
 */
export interface ToolStartedData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  /** 所属 step 的标识 */
  stepId: string
  /** 工具调用 ID（与 LLM tool_call.id 一致） */
  callId: string
  /** 工具名称 */
  tool: string
  /** 工具输入参数（解析后的 Map 形式） */
  input: Record<string, unknown>
  /** 提供商标识，可 null */
  provider: string | null
  timestamp: string
}

/**
 * 工具成功事件（成功分支，携带 ToolResult）。
 *
 * 由后端 SessionEventToolListener.onToolSuccess 在工具执行成功结束时发布。
 * type: session.next.tool.success, durable: true。
 *
 * 拆分理由：成功与失败的消息结构差别大（result vs error），合并到一个 record 会导致字段冗余
 * （每次必有一个为 null），故按结构差异拆分。
 */
export interface ToolSuccessData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  /** 所属 step 的标识 */
  stepId: string
  /** 工具调用 ID（与 LLM tool_call.id 一致） */
  callId: string
  /** 工具名称 */
  tool: string
  /** 成功 payload（structured + content + outputPaths） */
  result: ToolResult
  /** 提供商标识，可 null */
  provider: string | null
  timestamp: string
}

/**
 * 工具失败事件（失败分支，携带 ErrorInfo，错误码通过 error.code 携带）。
 *
 * 由后端 SessionEventToolListener.onToolFailed 在工具执行失败结束时发布。
 * type: session.next.tool.failed, durable: true。
 *
 * 失败原因通过 error.code 字段携带（与后端 ToolResultCode 对齐），无需独立 code 字段。
 */
export interface ToolFailedData {
  sessionId: string
  /** 所属 turn 的唯一标识 */
  turnId: string
  /** 所属 step 的标识 */
  stepId: string
  /** 工具调用 ID（与 LLM tool_call.id 一致） */
  callId: string
  /** 工具名称 */
  tool: string
  /** 失败 payload（含 errorCode + message + retryable） */
  error: ErrorInfo
  /** 提供商标识，可 null */
  provider: string | null
  timestamp: string
}

/** 工具调用被截断（LLM 因 max_tokens 截断，tool call 的 arguments 不完整）。
 *  落盘但不进入 ChatContext（不作为 assistant tool_call 追加到 LLM 上下文），
 *  仅作为前端展示和审计用。与 ToolFailed 的区别：ToolFailed 是工具执行失败，
 *  TruncatedToolCall 是工具调用本身被 LLM 截断、从未执行。 */
export interface ToolTruncatedData {
  sessionId: string
  /** 该 turn 的唯一标识 */
  turnId: string
  /** 该 step 的标识 */
  stepId: string
  /** 被截断的 tool call ID（LLM 返回的 call_id） */
  callId: string
  /** 被截断的工具名 */
  toolName: string
  /** 被截断的原始 arguments（通常是空串或不完整的 JSON 片段） */
  arguments: string
  /** 触发截断的 finish_reason（length / pause_turn 等） */
  finishReason: string
  /** 面向用户的中文描述（后端 FinishReason.desc()，前端直接展示） */
  reasonDesc: string
  timestamp: string
}

// ============ Compaction（4种，3 durable + 1 live） ============

/** 上下文压缩开始（durable） */
export interface CompactionStartedData {
  sessionId: string
  /** 所属 turn 的 ID（自动压缩=当前 turn 的 turnId；手动压缩=CompactionMessage.id） */
  turnId: string
  compactionId: string
  reason: string
  timestamp: string
}

/** 上下文压缩结束（durable） */
export interface CompactionEndedData {
  sessionId: string
  /** 所属 turn 的 ID（自动压缩=当前 turn 的 turnId；手动压缩=CompactionMessage.id） */
  turnId: string
  /** 触发压缩的 step 的 ID（自动压缩=携带，供前端把压缩条嵌入该 step 内容之前；手动压缩=null） */
  stepId: string | null
  compactionId: string
  reason: string
  text: string
  /** 近端消息段第一条消息的源事件 seq，null 表示 recent 为空（与后端 CompactionEnded.tailStartSeq 对齐） */
  tailStartSeq: number | null
  timestamp: string
}

/**
 * 上下文压缩失败（durable）。
 *
 * 与 {@link CompactionStartedData} 配对使用，闭合压缩事件语义（避免事件流中残留孤立的
 * CompactionStarted）。与 {@link CompactionEndedData} 互斥（成功走 Ended，失败走 Failed）。
 *
 * 触发场景：
 *   - 手动压缩时无内容可压缩（summary 为空，对话过短）—— ErrorCode.COMPACT_SKIPPED
 *   - 压缩执行抛异常 —— ErrorCode.COMPACT_FAILED
 *
 * 前端收到后：1. 关闭"压缩中"加载状态；2. 根据 error.code 显示差异化失败提示。
 */
export interface CompactionFailedData {
  sessionId: string
  /** 所属 turn 的 ID（手动压缩=独立生成的 turnId，与 CompactionStarted 携带的 turnId 一致） */
  turnId: string
  compactionId: string
  reason: string
  error: ErrorInfo
  timestamp: string
}

/**
 * 上下文压缩警告（live-only，不持久化）。
 *
 * 当 token 累积超过 warningThreshold（窗口 × 0.70）时推送，提示用户即将触发自动压缩。
 * 前端收到后可显示压缩进度警告，不投影为消息。
 */
export interface CompactionWarningData {
  sessionId: string
  /** 当前累积 token 数 */
  accumulatedTokens: number
  /** 警告阈值（超过此值推送警告） */
  warningThreshold: number
  timestamp: string
}

// ============ 用户问题询问（1种，live-only，AskUserQuestion 工具触发） ============

/**
 * AskUserQuestion 工具向用户发起询问（live-only，仅 SSE 推送）。
 *
 * 后端 AskUserQuestionTool 调用 UserQuestionAskPort.ask 时发布此事件。前端 SSE 订阅端
 * 收到后展示多问题选择对话框，用户回复后调用 POST /api/session/{id}/questions/{askId}/resolve 提交答案。
 *
 * questionsJson 为问题列表 JSON 原文，前端按 AskUserQuestion inputschema 解析渲染。
 */
export interface UserQuestionAskedData {
  sessionId: string
  /** 子 session id（subagent 场景，main agent 为 null） */
  childSessionId: string | null
  /** 所属 turn 的唯一标识 */
  turnId: string
  /** 所属 step 的标识 */
  stepId: string
  /** 询问唯一 id（前端用它关联 resolve 请求） */
  askId: string
  /** 问题列表 JSON 原文（AskUserQuestion 工具的 questions 参数） */
  questionsJson: string
  timestamp: string
}

// ============ 权限询问（1种，live-only，PlanEnter/PlanExit/Ask 权限决策触发） ============

/**
 * 权限询问事件数据（live-only，仅 SSE 推送）。
 *
 * 后端 YuemoPermissionAskCoordinator 调用 PermissionAskPort.ask 时发布此事件。前端 SSE 订阅端
 * 收到后展示权限确认对话框，用户回复后调用 POST /api/session/{id}/permission/{askId}/resolve 提交决策。
 *
 * inputJson 为工具输入参数 JSON 原文，前端按工具 schema 自行格式化渲染。
 */
export interface PermissionAskedData {
  sessionId: string
  /** 子 session id（subagent 场景，main agent 为 null） */
  childSessionId: string | null
  /** 所属 turn 的唯一标识 */
  turnId: string
  /** 所属 step 的标识 */
  stepId: string
  /** 询问唯一 id（前端用它关联 resolve 请求） */
  askId: string
  /** 工具调用 id（前端关联工具调用上下文） */
  callId: string
  /** 工具名称（如 "Bash"、"PlanEnter"） */
  toolName: string
  /** 工具输入参数 JSON 原文（前端按 schema 渲染展示） */
  inputJson: string
  timestamp: string
}

// ============ 询问超时（1种，live-only，AskUserQuestion / 权限询问共用） ============

/**
 * 询问超时事件数据（live-only，仅 SSE 推送）。
 *
 * 后端 AskUserQuestion / 权限询问在 ask.timeoutSeconds 内未收到用户回复时发布本事件。
 * askId 全局唯一，前端收到后同时在用户问题队列与权限询问队列中按 askId 移除对应弹框
 * （无需调 resolve 提交，askId 已被后端移除）。
 */
export interface AskTimedOutData {
  sessionId: string
  /** 超时的询问唯一 id（前端据此关闭对应弹框） */
  askId: string
  timestamp: string
}

// ============ 记忆召回可见性（1种，live-only） ============

/**
 * 记忆召回可见性指示（live-only，仅 SSE 推送）。
 *
 * 后端在 turn 启动调用记忆两级召回后推送，携带本次注入记忆条数。
 * 前端收到后展示「已召回 N 条记忆」的轻量提示，让用户感知记忆系统是否在生效
 * （对齐 hermes {@code describe_recall} 的确定性召回指示，不依赖模型是否提及）。
 */
export interface MemoryRecalledData {
  sessionId: string
  /** 本次注入到上下文的记忆总条数（轻量索引 + 向量详情） */
  recalledCount: number
  timestamp: string
}

// ============ Workflow 工作流（4种，全 live-only，仅 SSE 推送） ============

/** 工作流启动事件 data。后台 run 开始时推送。 */
export interface WorkflowStartedData {
  sessionId: string
  /** 工作流运行 ID */
  runId: string
  /** 工作流名称（meta.name 或 fallback） */
  workflowName: string
  timestamp: string
}

/** 工作流子代理进度事件 data。agent started/done/progress 时推送。 */
export interface WorkflowAgentProgressData {
  sessionId: string
  runId: string
  /** 引擎分配的 agent 序号（started/done/progress 关联键） */
  agentId: number
  label: string | null
  phase: string | null
  /** 状态：running / done */
  status: string
  /** 结果类型（done 时）：ok / skipped / dead */
  resultKind: string | null
  tokenCount: number
  toolCount: number
  timestamp: string
}

/** 工作流阶段切换事件 data。phase started/done 时推送。 */
export interface WorkflowPhaseChangedData {
  sessionId: string
  runId: string
  phase: string
  /** 是否已结束（false = started，true = done） */
  done: boolean
  timestamp: string
}

/** 工作流终结事件 data。run 完成/失败/取消时推送。 */
export interface WorkflowEndedData {
  sessionId: string
  runId: string
  /** 终态：completed / failed / killed */
  status: string
  returnValue: unknown
  error: string | null
  timestamp: string
}

// ============ 事件类型字符串常量 ============

/** 所有事件类型 code（与后端 SessionEvent.type() 对齐） */
export const EventType = {
  // Session 生命周期
  PROMPT_ADMITTED: 'session.next.prompt.admitted',
  PROMPTED: 'session.next.prompted',
  CONTEXT_UPDATED: 'session.next.context.updated',
  // Step
  STEP_STARTED: 'session.next.step.started',
  STEP_ENDED: 'session.next.step.ended',
  STEP_FAILED: 'session.next.step.failed',
  STEP_RETRYING: 'session.next.step.retrying',
  // Turn
  TURN_STARTED: 'session.next.turn.started',
  TURN_ENDED: 'session.next.turn.ended',
  TURN_FAILED: 'session.next.turn.failed',
  // Text 流式
  TEXT_STARTED: 'session.next.text.started',
  TEXT_DELTA: 'session.next.text.delta',
  TEXT_ENDED: 'session.next.text.ended',
  // Reasoning 流式
  REASONING_STARTED: 'session.next.reasoning.started',
  REASONING_DELTA: 'session.next.reasoning.delta',
  REASONING_ENDED: 'session.next.reasoning.ended',
  // Audio 流式（4种，全 live-only）—— TTS 文字转语音的流式音频事件，不持久化
  AUDIO_STARTED: 'session.next.audio.started',
  AUDIO_DELTA: 'session.next.audio.delta',
  AUDIO_ENDED: 'session.next.audio.ended',
  AUDIO_FAILED: 'session.next.audio.failed',
  // Tool（3种，全 durable）—— 拆分为 ToolStarted + ToolSuccess + ToolFailed
  // 成功与失败的消息结构差别大（result vs error），合并到一个 record 会导致字段冗余（每次必有一个为
  // null），故按结构差异拆分。对齐 opencode Tool.Success + Tool.Failed。
  TOOL_STARTED: 'session.next.tool.started',
  TOOL_SUCCESS: 'session.next.tool.success',
  TOOL_FAILED: 'session.next.tool.failed',
  TOOL_TRUNCATED: 'session.next.tool.truncated',
  // Compaction
  COMPACTION_STARTED: 'session.next.compaction.started',
  COMPACTION_ENDED: 'session.next.compaction.ended',
  COMPACTION_FAILED: 'session.next.compaction.failed',
  COMPACTION_WARNING: 'session.next.compaction.warning',
  // 用户问题询问
  USER_QUESTION_ASKED: 'session.next.user_question.asked',
  // 权限询问（live-only，PlanEnter/PlanExit/Ask 权限决策触发）
  PERMISSION_ASKED: 'session.next.permission.asked',
  // 询问超时（live-only，AskUserQuestion / 权限询问共用）
  ASK_TIMED_OUT: 'session.next.ask.timed_out',
  // 上下文变更信号（live-only，触发前端拉取最新 contextInfo）
  CONTEXT_CHANGED_SIGNAL: 'session.next.context.changed.signal',
  // 会话标题更新
  SESSION_TITLE_UPDATED: 'session.next.title.updated',
  // 记忆召回可见性（live-only，每轮记忆召回后推送）
  MEMORY_RECALLED: 'session.next.memory.recalled',
  // Workflow 工作流（4种，全 live-only，后台运行实时进度推送）
  WORKFLOW_STARTED: 'session.next.workflow.started',
  WORKFLOW_AGENT_PROGRESS: 'session.next.workflow.agent_progress',
  WORKFLOW_PHASE_CHANGED: 'session.next.workflow.phase',
  WORKFLOW_ENDED: 'session.next.workflow.ended'
} as const

/** 事件类型字符串 */
export type SessionEventType = (typeof EventType)[keyof typeof EventType]

/** 14 种 live 事件类型（不持久化）：与后端 @SessionEventType(durable=false) 集合手动对齐 */
export const LIVE_EVENT_TYPES: readonly SessionEventType[] = [
  EventType.STEP_RETRYING,
  EventType.TEXT_DELTA,
  EventType.REASONING_DELTA,
  EventType.AUDIO_STARTED,
  EventType.AUDIO_DELTA,
  EventType.AUDIO_ENDED,
  EventType.AUDIO_FAILED,
  EventType.COMPACTION_WARNING,
  EventType.USER_QUESTION_ASKED,
  EventType.PERMISSION_ASKED,
  EventType.ASK_TIMED_OUT,
  EventType.CONTEXT_UPDATED,
  EventType.CONTEXT_CHANGED_SIGNAL,
  EventType.MEMORY_RECALLED,
  EventType.WORKFLOW_STARTED,
  EventType.WORKFLOW_AGENT_PROGRESS,
  EventType.WORKFLOW_PHASE_CHANGED,
  EventType.WORKFLOW_ENDED
]

/** 判断事件类型是否为 live delta（不持久化） */
export function isLiveEventType(type: string): boolean {
  return LIVE_EVENT_TYPES.includes(type as SessionEventType)
}

// ============ 事件 data 联合类型 ============

/** 所有事件 data 的联合类型 */
export type SessionEventData =
  | PromptAdmittedData
  | PromptedData
  | ContextUpdatedData
  | StepStartedData
  | StepEndedData
  | StepFailedData
  | StepRetryingData
  | TurnStartedData
  | TurnEndedData
  | TurnFailedData
  | TextStartedData
  | TextDeltaData
  | TextEndedData
  | ReasoningStartedData
  | ReasoningDeltaData
  | ReasoningEndedData
  | AudioStartedData
  | AudioDeltaData
  | AudioEndedData
  | AudioFailedData
  | ToolStartedData
  | ToolSuccessData
  | ToolFailedData
  | ToolTruncatedData
  | CompactionStartedData
  | CompactionEndedData
  | CompactionFailedData
  | CompactionWarningData
  | UserQuestionAskedData
  | PermissionAskedData
  | AskTimedOutData
  | ContextChangedSignalData
  | SessionTitleUpdatedData
  | MemoryRecalledData
  | WorkflowStartedData
  | WorkflowAgentProgressData
  | WorkflowPhaseChangedData
  | WorkflowEndedData
