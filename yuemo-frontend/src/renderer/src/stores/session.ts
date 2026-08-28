// Session store：会话列表 / 当前会话 / SSE 事件流投影 / prompt admit 模式
//
// 核心职责：
//   1. 会话列表 CRUD（GET/POST/DELETE /api/session）
//   2. 当前会话详情 + 全局 SSE 事件流订阅
//   3. 草稿会话机制：点击 + 只创建本地草稿，首条消息发送时才调用后端 createSession
//   4. 全局 SSE 架构：1 条全局 SSE 连接承载所有 workspace、所有 session 的 durable + live 事件，
//      subagent 子 session 事件按 parentInfo.parentSessionId 路由到父 session 视图，
//      主 session 事件按 data.sessionId 路由到对应 session 视图。
//      应用启动即订阅，切换 session/workspace 不断开 SSE。
//      durable 历史通过 REST 端点 GET /api/session/:id/events 按需拉取（与 SSE 缝隙对齐去重）。
//   5. prompt admit 模式：POST /prompt 同步返回 Admitted，事件通过 SSE 推送
//   6. SessionProjector 从事件流投影 SessionMessage 列表（含 live delta 实时更新）
//
// 事件模型：
//   - durable/live 二元划分：durable 事件持久化可 REST 拉取，live delta 仅 SSE 推送
//   - seq 仅用于与 HTTP 快照对齐去重，不用于续传（1 条连接，断线重连后对当前 session 补一次 HTTP）
//   - 历史回放与实时事件统一处理：后端已删除 isReplay 标记，前端通过 streamStatus 状态机
//     兜底（仅在 streaming 状态下触发完成/失败通知，防御重连后 durable 事件重放导致重复通知）
import { defineStore } from 'pinia'
import { ref, computed, reactive, watch } from 'vue'
import {
  createSession as apiCreateSession,
  deleteSession as apiDeleteSession,
  getSession as apiGetSession,
  listSessions as apiListSessions,
  listTurns as apiListTurns,
  admitPrompt as apiAdmitPrompt,
  interruptPrompt as apiInterruptPrompt,
  archiveSession as apiArchiveSession,
  unarchiveSession as apiUnarchiveSession,
  deleteTurn as apiDeleteTurn,
  rollbackToTurn as apiRollbackToTurn,
  getContextInfo as apiGetContextInfo,
  getSessionUsage as apiGetSessionUsage,
  switchPermissionMode as apiSwitchPermissionMode,
  switchToolMode as apiSwitchToolMode,
  switchModel as apiSwitchModel,
  switchTtsEnabled as apiSwitchTtsEnabled,
  fetchSessionEvents as apiFetchSessionEvents,
  fetchSessionAudioEvents as apiFetchSessionAudioEvents,
  fetchAudioFileBytes as apiFetchAudioFileBytes
} from '@renderer/api/session'
import { listAgents } from '@renderer/api/agents'
import { subscribeGlobalEvents, type SseSubscription } from '@renderer/api/event'
import { SessionProjector } from './session-projector'
import { EventType, type SessionEventType } from '@renderer/types/events'
import type {
  ChangedSection,
  AskTimedOutData,
  ChatContextSnapshot,
  CompactionFailedData,
  ContextChangedSignalData,
  ContextUpdatedData,
  PermissionAskedData,
  SessionTitleUpdatedData,
  MemoryRecalledData,
  StepEndedData,
  StepFailedData,
  UserQuestionAskedData,
  AudioStartedData,
  AudioDeltaData,
  AudioEndedData,
  AudioFailedData,
  WorkflowStartedData,
  WorkflowAgentProgressData,
  WorkflowPhaseChangedData,
  WorkflowEndedData
} from '@renderer/types/events'
import type { EventEnvelope } from '@renderer/types/event-envelope'
import type { SessionInfo, SessionSummary, Agent, PermissionMode, ToolMode, TurnDTO, ModelInfo, UsageSnapshot, UsageTotals } from '@renderer/types/session'
import { PERMISSION_MODES } from '@renderer/types/session'
import type { Part, TodoItem } from '@renderer/types/part'
import type { MediaRef, SessionMessage, ChatContextInfo, Cost } from '@renderer/types/session-message'
import { useNotificationStore } from './notification'
import { useWorkspaceStore } from './workspace'
import { useContextStore } from './context'
import { useSettingsStore } from './settings'
import { useSettingsConfigStore } from './settings-config'
import { useModelStore } from './model'
import { useUserQuestion } from '@renderer/composables/useUserQuestion'
import { usePermission } from '@renderer/composables/usePermission'
import { useTtsStore } from './tts'
import { toastWarning, showSandboxError } from '@renderer/utils/message'
import { ApiError } from '@renderer/api/client'

/** 流式状态 */
export type StreamStatus = 'idle' | 'streaming' | 'completed' | 'error'

/**
 * 单个音频分段（对应一条 AudioStarted + 一条 AudioEnded/AudioFailed）。
 *
 * 从独立音频事件流（{@code <sessionId>.audio.jsonl}）重建，供历史回放使用。
 * - text：AudioStarted.text（分段待合成文本）
 * - audioRef：AudioEnded.meta.audioRef（已持久化音频文件相对路径，null 表示无音频）
 * - error：AudioFailed.error.message（合成失败时非空）
 */
export interface AudioHistorySegment {
  segmentId: number
  text: string
  audioRef: string | null
  durationMs: number
  error: string | null
}

/**
 * 一个 step（audioId）的音频播放条目。
 *
 * 一个 step 对应唯一一个 audioId（per-step 独立生成），step 内多个分段（segmentId）共享该 audioId，
 * 视为同一播放流，按分段顺序 FIFO 播放。历史回放按 audioId 聚合拉取字节。
 */
export interface AudioHistoryStep {
  audioId: string
  stepId: string
  turnId: string
  segments: AudioHistorySegment[]
}

/** 生成唯一本地 id（无 crypto.randomUUID 时回退） */
function genLocalId(prefix: string): string {
  if (typeof crypto !== 'undefined' && 'randomUUID' in crypto) {
    return `${prefix}-${crypto.randomUUID()}`
  }
  return `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
}

/** 判断是否为草稿会话 id */
function isDraftId(id: string): boolean {
  return id.startsWith('draft-')
}

/** 输入内容缓存的 localStorage 键（沿用项目 yuemo.* 命名风格） */
const STORAGE_KEY_DRAFT_INPUT = 'yuemo.draftInput'
/** 按 sessionId 隔离的输入缓存键（JSON 结构：Record<sessionId, text>） */
const STORAGE_KEY_SHARED_INPUTS = 'yuemo.sharedInputs'

/**
 * LRU 缓存上限：最多缓存 40 个活跃 session（对齐 opencode 缓存模型）。
 *
 * 超过上限时按"最久未访问"淘汰非受保护 session（streaming 中/加载中/当前激活的豁免），
 * 被淘汰的 session 切回时由 initializeFromRest 从 REST 重新拉取最近 1 个 turn + 增量事件。
 */
const SESSION_CACHE_LIMIT = 40

/** 读取输入内容缓存（读取失败或不存在时返回空串） */
function readDraftCache(key: string): string {
  try {
    return localStorage.getItem(key) ?? ''
  } catch {
    return ''
  }
}

/** 写入输入内容缓存（空串时移除键，写入失败静默忽略） */
function writeDraftCache(key: string, value: string): void {
  try {
    if (value) {
      localStorage.setItem(key, value)
    } else {
      localStorage.removeItem(key)
    }
  } catch {
    // 忽略存储失败（如 quota 超限），不影响输入体验
  }
}

/** 读取按 sessionId 隔离的输入缓存（JSON 反序列化，失败返回空对象） */
function readSharedInputsCache(): Record<string, string> {
  try {
    const raw = localStorage.getItem(STORAGE_KEY_SHARED_INPUTS)
    return raw ? (JSON.parse(raw) as Record<string, string>) : {}
  } catch {
    return {}
  }
}

/** 写入按 sessionId 隔离的输入缓存（空 Map 时移除键，写入失败静默忽略） */
function writeSharedInputsCache(map: Record<string, string>): void {
  try {
    const hasData = Object.keys(map).some((k) => map[k])
    if (hasData) {
      // 只持久化非空值，避免存入空串垃圾
      const filtered: Record<string, string> = {}
      for (const k of Object.keys(map)) {
        if (map[k]) filtered[k] = map[k]
      }
      localStorage.setItem(STORAGE_KEY_SHARED_INPUTS, JSON.stringify(filtered))
    } else {
      localStorage.removeItem(STORAGE_KEY_SHARED_INPUTS)
    }
  } catch {
    // 忽略存储失败（如 quota 超限），不影响输入体验
  }
}

/**
 * 从消息列表末尾倒序查找最后一条 UserMessage 的 text 内容。
 * 用于 StepFailed 时记录"最近一次失败的用户输入"，供 banner 的"重试"按钮回填。
 * @returns 最后一条 UserMessage 的 text，找不到返回 null
 */
function findLastUserPrompt(messages: SessionMessage[]): string | null {
  for (let i = messages.length - 1; i >= 0; i--) {
    const m = messages[i]
    if (m.type === 'user' && typeof (m as { text?: string }).text === 'string') {
      return (m as { text: string }).text
    }
  }
  return null
}

/**
 * 从音频事件信封列表重建按 turnId 分组的音频历史。
 *
 * 输入：打开会话时拉取的独立音频事件流（AudioStarted/AudioEnded/AudioFailed）。
 * 输出：turnId -> AudioHistoryStep[]。每个 step（audioId）含其分段列表：
 * - AudioStarted 创建 step + 登记分段（text）
 * - AudioEnded 为该分段补 audioRef/durationMs（合成成功）
 * - AudioFailed 为该分段补 error（合成失败）
 *
 * 一个 turn 可能含多个 step（多步执行），每个 step 独立占据一条音频流（audioId）。
 */
function buildAudioHistory(envelopes: EventEnvelope[]): Record<string, AudioHistoryStep[]> {
  // key: `${turnId}::${audioId}` -> step；定位 step 内分段用 `${audioId}::${segmentId}`
  const steps = new Map<string, AudioHistoryStep>()
  const segmentMap = new Map<string, AudioHistorySegment>()

  for (const env of envelopes) {
    const data = env.data as {
      turnId: string
      stepId: string
      audioId: string
      segmentId: number
      text?: string
      meta?: { audioRef: string; durationMs: number }
      error?: { message: string }
    }
    if (!data || !data.audioId) continue
    const stepKey = `${data.turnId}::${data.audioId}`
    const segKey = `${data.audioId}::${data.segmentId}`

    if (env.type === EventType.AUDIO_STARTED) {
      let step = steps.get(stepKey)
      if (!step) {
        step = { audioId: data.audioId, stepId: data.stepId, turnId: data.turnId, segments: [] }
        steps.set(stepKey, step)
      }
      const seg: AudioHistorySegment = {
        segmentId: data.segmentId,
        text: data.text ?? '',
        audioRef: null,
        durationMs: 0,
        error: null
      }
      segmentMap.set(segKey, seg)
      step.segments.push(seg)
    } else if (env.type === EventType.AUDIO_ENDED) {
      const seg = segmentMap.get(segKey)
      if (seg) {
        seg.audioRef = data.meta?.audioRef ?? null
        seg.durationMs = data.meta?.durationMs ?? 0
      }
    } else if (env.type === EventType.AUDIO_FAILED) {
      const seg = segmentMap.get(segKey)
      if (seg) {
        seg.error = data.error?.message ?? '音频合成失败'
      }
    }
  }

  const result: Record<string, AudioHistoryStep[]> = {}
  for (const step of steps.values()) {
    ;(result[step.turnId] ??= []).push(step)
  }
  return result
}

/**
 * 增量更新音频历史（live SSE 音频事件到达时调用）。
 *
 * 与 {@link buildAudioHistory} 的批量重建逻辑一致，但针对单个事件就地更新已有的 audioHistory，
 * 使 turn 完成后播放按钮立即可用，无需等待重新打开会话时 loadAudioHistory 拉取。
 */
function updateAudioHistoryLive(
  audioHistory: Record<string, AudioHistoryStep[]>,
  type: SessionEventType,
  data: { turnId: string; stepId: string; audioId: string; segmentId: number; text?: string; meta?: { audioRef: string; durationMs: number }; error?: { message: string } }
): void {
  if (!data.audioId) return
  if (!audioHistory[data.turnId]) {
    audioHistory[data.turnId] = []
  }
  const steps = audioHistory[data.turnId]
  let step = steps.find((s) => s.audioId === data.audioId)
  if (!step) {
    step = { audioId: data.audioId, stepId: data.stepId, turnId: data.turnId, segments: [] }
    steps.push(step)
  }
  let seg = step.segments.find((s) => s.segmentId === data.segmentId)
  if (!seg) {
    seg = { segmentId: data.segmentId, text: data.text ?? '', audioRef: null, durationMs: 0, error: null }
    step.segments.push(seg)
  }
  if (type === EventType.AUDIO_STARTED) {
    seg.text = data.text ?? ''
  } else if (type === EventType.AUDIO_ENDED) {
    seg.audioRef = data.meta?.audioRef ?? null
    seg.durationMs = data.meta?.durationMs ?? 0
  } else if (type === EventType.AUDIO_FAILED) {
    seg.error = data.error?.message ?? '音频合成失败'
  }
}

/**
 * 单个会话的运行时状态（响应式）。
 *
 * 每个会话（包括草稿）独立维护自己的消息列表、流式状态等。
 * 多个会话可以同时处于 streaming 状态，后台会话的 SSE 事件继续更新其运行时。
 */
interface SessionRuntime {
  /** 后端返回的会话详情（草稿时为 null） */
  session: SessionInfo | null
  /** 工作区 ID（后端按 workspaceId 定位会话文件） */
  workspaceId: string
  /** 是否为草稿会话（尚未调用后端创建） */
  isDraft: boolean
  /** 消息列表（从投影器获取，响应式） */
  messages: SessionMessage[]
  /** 消息历史加载中（SSE 连接建立前为 true） */
  messagesLoading: boolean
  /** 流式状态 */
  streamStatus: StreamStatus
  /** 最近错误信息 */
  lastError: string | null
  /**
   * 最近一次失败的用户输入内容（用于"重试"按钮回填输入框）。
   *
   * 仅在 StepFailed 事件触发时记录（从 messages 末尾倒序找到最后一条 UserMessage）。
   * retryLastFailed 会直接用它调用 sendMessage 发送，随后清空。
   * 切换会话 / 发送新消息时会一并清空。
   */
  lastFailedPrompt: string | null
  /**
   * 当前 todo 列表（从投影器同步，响应式）。
   *
   * 来源：TodoWrite 工具的 ToolSuccess.structured。每次 LLM 调用 TodoWrite 时整体替换。
   * 草稿会话无 TodoWrite 调用，始终为空数组。
   */
  todos: TodoItem[]
  /**
   * 工具权威源路径集合（当前会话工具真实产出/返回的本地路径，归一化或原样）。
   *
   * 来源：从投影器同步（projector 在 ToolSuccess 时收集 outputPaths + structured.files）。
   * 供 MarkdownView 正文转超链接时「权威源优先匹配」：命中权威源的路径直接转链接（免二次 stat）。
   */
  toolOutputPaths: Set<string>
  /**
   * 当前上下文快照（从 SSE ContextUpdated 事件更新，响应式）。
   *
   * 来源：后端 CompactingToolCallingAdvisor.doBeforeStream 每轮推送的 ContextUpdated 事件。
   * null 表示尚未收到过 ContextUpdated（会话刚创建或从未发起过 turn）。
   * 供 ContextPanel 进度条实时更新（percent = estimatedTokens / tokenThreshold * 100）。
   */
  contextSnapshot: ChatContextSnapshot | null
  /**
   * 上下文详情（REST 查询，含 systemSections + messages 摘要 + 工具白名单）。
   *
   * 来源：refreshContextInfo 拉取（会话切换 / 收到 ContextChangedSignal）。
   * null 表示尚未拉取过或会话为草稿态。供 ContextPanel "其他"tab 展示。
   */
  contextInfo: ChatContextInfo | null
  /**
   * 上下文详情拉取失败标记。
   *
   * true 表示最近一次 refreshContextInfo 失败，当前 contextInfo 是旧数据。 供 ContextPanel 在"上下文"标题旁显示"旧"小标签提示用户。
   * 下次拉取成功时重置为 false。
   */
  contextInfoError: boolean
  /**
   * 当前会话的 token 用量账本（session/turn/step 三级真实 token 消耗）。
   *
   * 来源：会话打开/切换时 REST GET /usage 拉取持久化基线；turn 执行中由 SSE
   * STEP_ENDED 事件按 stepId 去重增量累加（实时）。null 表示尚未拉取过（草稿或会话未初始化）。
   * 供 ContextPanel 用量区块展示真实 token（非字符估算）。
   */
  sessionUsage: UsageSnapshot | null
  /**
   * 当前正在重试的 step 状态（从投影器同步，响应式）。
   *
   * 来源：StepRetrying 事件（后端 advisor 自动重试前推送）。
   * null 表示当前无重试。 重试成功（step 终结）或失败后清空。
   * 供 UI 在对应 AssistantMessage 内顶部显示"正在重试（第 N 次）..."提示。
   */
  currentRetrying: { turnId: string; attempt: number; message: string } | null
  /**
   * 最近一次记忆召回可见性指示（从 SSE MemoryRecalled 事件更新，响应式）。
   *
   * 来源：后端 turn 启动记忆两级召回后推送（live-only）。null 表示本轮未召回记忆
   * （无记忆/无嵌入模型降级/无活跃记忆）。供消息区展示「已召回 N 条记忆」轻量提示。
   */
  lastMemoryRecall: { count: number; timestamp: number } | null
  /**
   * 音频历史（按 turnId 分组，响应式）。
   *
   * 来源：打开会话时拉取独立音频事件流（{@code fetchSessionAudioEvents}）重建，
   * 与主对话事件流解耦（见设计文档 七）。key 为 turnId，value 为该 turn 下各 step 的音频条目。
   * 供 AssistantMessage 上的历史音频播放按钮使用；回放完全基于音频事件流，不依赖主对话消息投影。
   */
  audioHistory: Record<string, AudioHistoryStep[]>
  /**
   * 会话内 turn 总数（后端 listTurns 返回，响应式）。
   *
   * 懒加载骨架：初始化时只加载最近 1 个 turn，但通过本字段记录全量 turn 数，
   * 供左侧导航栏渲染未加载的占位点。上滚加载更早 turn 时同步刷新。
   * 流式期间新 turn 由投影器追加到 messages，导航栏以 max(totalTurns, 已加载 turn 数) 兜底。
   */
  totalTurns: number
  /**
   * 本会话后台工作流运行进度（按 runId，响应式）。
   *
   * 来源：SSE WorkflowStarted/AgentProgress/PhaseChanged/Ended 事件（live-only）。
   * 供 ToolWorkflowBlock 叠加展示运行中的 phases/agents 进度与终态。
   */
  workflowRuns: Record<string, WorkflowRunProgress>
}

/** 单次后台工作流运行的进度（前端展示，对齐后端 WorkflowRunSnapshot）。 */
export interface WorkflowRunProgress {
  runId: string
  workflowName: string
  status: 'running' | 'completed' | 'failed' | 'killed'
  /** 已进入的阶段（按出现顺序，done 标记是否结束） */
  phases: { title: string; done: boolean }[]
  currentPhase: string | null
  /** 子代理进度（按 agentId） */
  agents: {
    agentId: number
    label: string | null
    phase: string | null
    status: 'running' | 'done'
    resultKind: 'ok' | 'skipped' | 'dead' | null
    tokenCount: number
    toolCount: number
  }[]
  returnValue?: unknown
  error?: string | null
  startedAt: number
  updatedAt: number
}

/**
 * 单个会话的内部簿记状态（非响应式）。
 *
 * 投影器实例 + durable 游标 + 惰性初始化簿记，不需要 UI 追踪。
 * 全局 SSE 架构：SSE 订阅是全局单例，per-session 不再持有 subscription。
 */
interface RuntimeInternals {
  /** 投影器实例（从事件流投影 SessionMessage） */
  projector: SessionProjector
  /**
   * 当前 session 已处理的最后 durable seq（来自 REST 拉取或 SSE 实时事件，取最大值）。
   *
   * 全局 SSE 不断开，handleEvent 每次 apply durable 事件后实时更新此游标。
   * 切回 session 时直接用它做 after 游标增量拉取（正常情况下增量=0，仅作 SSE 真断过的兜底）。
   */
  lastDurableSeq: number | null
  /**
   * 惰性初始化期间的 pending 事件 buffer。
   *
   * 后端推送 session X 的事件但 X 的 runtime 尚未初始化时，事件先入此 buffer，
   * ensureRuntimeInitialized 完成后批量 apply（projector 按 id 去重，重复安全）。
   * 初始化失败时 fast-fail 清空 buffer + 标记 rt.lastError。
   */
  pendingEvents: EventEnvelope[]
  /**
   * 惰性初始化进行中的 Promise（用于去重并发初始化请求）。
   *
   * selectSession 和 handleEvent 同时触发 session X 初始化时，第二个调用 await 同一个 Promise，
   * 避免重复 HTTP 请求。初始化完成（成功或失败）后置 null，允许下次事件再次触发重试。
   */
  initPromise: Promise<void> | null
  /**
   * 已加载的 turn 列表（按 lastSeq 升序），用于 loadMoreTurns 追加更早的 turn 后整体 re-init 投影器。
   *
   * initFromTurns 会 reset 投影器，无法增量 prepend；故在此缓存全量已加载 turns，
   * loadMoreTurns 时 fetch 更早页 → 合并到 allLoadedTurns 头部 → initFromTurns(allLoadedTurns) 重建。
   * LRU 淘汰时随 internals 一起清理，不额外占内存。
   */
  allLoadedTurns: TurnDTO[]
  /**
   * 下一页游标（当前已加载最早 turn 的 turnId），null 表示已到最早无更多历史。
   *
   * 由 listTurns 响应的 nextCursor 填充，loadMoreTurns 据此拉取更早的 turn 页。
   */
  nextCursor: string | null
  /**
   * 已增量累加进 sessionUsage 的 stepId 集合（SSE STEP_ENDED 去重）。
   *
   * 会话打开时由 REST /usage 基线快照播种（基线的 turns 里所有 stepId 已计入）；
   * 之后每个实时 STEP_ENDED 事件先查本集合，命中则跳过（防 SSE 重连/历史回放重复累加），
   * 未命中则累加进 sessionUsage 并加入集合。
   */
  accumulatedStepIds: Set<string>
}

/** 创建初始运行时状态 */
function createRuntime(workspaceId: string, isDraft: boolean): SessionRuntime {
  return {
    session: null,
    workspaceId,
    isDraft,
    messages: [],
    messagesLoading: false,
    streamStatus: 'idle',
    lastError: null,
    lastFailedPrompt: null,
    todos: [],
    toolOutputPaths: new Set<string>(),
    contextSnapshot: null,
    contextInfo: null,
    contextInfoError: false,
    sessionUsage: null,
    currentRetrying: null,
    lastMemoryRecall: null,
    audioHistory: {},
    totalTurns: 0,
    workflowRuns: {}
  }
}

/** 创建初始内部簿记 */
function createInternals(): RuntimeInternals {
  return {
    projector: new SessionProjector(),
    lastDurableSeq: null,
    pendingEvents: [],
    initPromise: null,
    allLoadedTurns: [],
    nextCursor: null,
    accumulatedStepIds: new Set<string>()
  }
}

// ============ Token 用量账本累加 helper（模块级纯函数，供 SSE 增量累加复用） ============

/** 空 UsageTotals（用于从零累加） */
function emptyUsageTotals(): UsageTotals {
  return { input: 0, output: 0, reasoning: 0, cacheRead: 0, cacheWrite: 0, cost: null }
}

/** 累加两份 Cost（null 视为 0，对齐后端 Cost.add()） */
function addCost2(a: Cost | null, b: Cost | null): Cost | null {
  if (!a) return b
  if (!b) return a
  return {
    input: (a.input ?? 0) + (b.input ?? 0),
    output: (a.output ?? 0) + (b.output ?? 0),
    reasoning: (a.reasoning ?? 0) + (b.reasoning ?? 0),
    total: (a.total ?? 0) + (b.total ?? 0)
  }
}

/**
 * 取指定 run 的工作流进度；不存在时初始化一个 running 条目（防御事件乱序/缺 started）。
 *
 * ponytail: 用 WorkflowEnded/AgentProgress 先于 Started 到达的兜底初始化；workflowRuns 为
 * 响应式对象，原地更新即可触发视图刷新。
 */
function ensureWorkflowRun(rt: SessionRuntime, runId: string): WorkflowRunProgress {
  let run = rt.workflowRuns[runId]
  if (!run) {
    run = {
      runId,
      workflowName: 'workflow',
      status: 'running',
      phases: [],
      currentPhase: null,
      agents: [],
      error: null,
      startedAt: Date.now(),
      updatedAt: Date.now()
    }
    rt.workflowRuns[runId] = run
  }
  return run
}

/**
 * 把单个 step 的 tokens 增量累加进 sessionUsage 快照（step→turn→session 三级）。
 *
 * 前置条件：调用方已确认该 stepId 未在 `accumulatedStepIds` 中（避免重复累加）。
 * 对快照做原地更新（返回传入的 rt 引用，便于链式），保证 ContextPanel 响应式刷新。
 */
function accumulateStepUsage(rt: SessionRuntime, data: StepEndedData): void {
  if (!rt.sessionUsage || !data.tokens) return
  const snap = rt.sessionUsage
  const stepContrib: UsageTotals = {
    input: data.tokens.input,
    output: data.tokens.output,
    reasoning: data.tokens.reasoning,
    cacheRead: data.tokens.cache?.read ?? 0,
    cacheWrite: data.tokens.cache?.write ?? 0,
    cost: data.cost
  }
  // 1. step 级：写入该 turn 的 steps 映射
  const turn = snap.turns[data.turnId] ?? {
    turnId: data.turnId,
    turnTotals: emptyUsageTotals(),
    finishedAt: null,
    steps: {}
  }
  turn.steps[data.stepId] = { stepId: data.stepId, ownUsage: stepContrib }
  // 2. turn 级：重算该 turn 的 turnTotals（所有 step 之和）
  let turnInput = 0, turnOutput = 0, turnReason = 0, turnRead = 0, turnWrite = 0
  let turnCost: Cost | null = null
  for (const s of Object.values(turn.steps)) {
    turnInput += s.ownUsage.input
    turnOutput += s.ownUsage.output
    turnReason += s.ownUsage.reasoning
    turnRead += s.ownUsage.cacheRead
    turnWrite += s.ownUsage.cacheWrite
    turnCost = addCost2(turnCost, s.ownUsage.cost)
  }
  turn.turnTotals = { input: turnInput, output: turnOutput, reasoning: turnReason, cacheRead: turnRead, cacheWrite: turnWrite, cost: turnCost }
  snap.turns[data.turnId] = turn
  // 3. session 级：重算 sessionTotals（所有 turn 之和）
  let sInput = 0, sOutput = 0, sReason = 0, sRead = 0, sWrite = 0
  let sCost: Cost | null = null
  for (const t of Object.values(snap.turns)) {
    const tt = t.turnTotals
    sInput += tt.input
    sOutput += tt.output
    sReason += tt.reasoning
    sRead += tt.cacheRead
    sWrite += tt.cacheWrite
    sCost = addCost2(sCost, tt.cost)
  }
  snap.sessionTotals = { input: sInput, output: sOutput, reasoning: sReason, cacheRead: sRead, cacheWrite: sWrite, cost: sCost }
}

export const useSessionStore = defineStore('session', () => {
  // ============ 会话列表 ============
  /** 会话列表（按 updatedAt 降序，仅包含后端已持久化的会话，不含草稿） */
  const sessions = ref<SessionSummary[]>([])
  /** 列表加载中 */
  const listLoading = ref(false)

  /** 归档会话列表（仅 status==='archived'，按 updatedAt 降序） */
  const archivedSessions = ref<SessionSummary[]>([])
  /** 归档列表加载中 */
  const archivedListLoading = ref(false)

  // ============ 当前会话 ============
  /** 当前会话 id（可能是草稿 id） */
  const currentSessionId = ref<string | null>(null)

  // ============ 多会话运行时存储 ============
  /** 所有会话的运行时状态（响应式，key 为 sessionId） */
  const runtimes = reactive<Record<string, SessionRuntime>>({})
  /** 所有会话的内部簿记（非响应式） */
  const internals = new Map<string, RuntimeInternals>()
  /**
   * LRU 访问时间戳簿记（key 为 sessionId，value 为最近访问的 Date.now()）。
   *
   * 草稿 session 不参与 LRU（isDraftId 过滤）；受保护 session（streaming/initPromise/当前激活）
   * 不会被 evictIfNeeded 淘汰。被淘汰的 session 从 lastAccess 删除，切回时重新插入。
   */
  const lastAccess = new Map<string, number>()

  // ============ 全局 SSE 订阅（1 条全局连接） ============
  //
  // 1 条全局 SSE 连接承载所有 workspace、所有 session 的 durable + live 事件，
  // 按 (envelope.workspaceId, envelope.data.sessionId) 路由到对应 session 的 handleEvent。
  // 应用启动即订阅，切换 session/workspace 不断开 SSE。
  //
  // ponytail: 单一全局订阅句柄——前端整个生命周期只建 1 条 SSE 连接，
  // 彻底绕过浏览器同源 SSE 连接数限制（HTTP/1.1 每 origin 最多 6 条 TCP）。
  /** 全局 SSE 订阅句柄（应用启动时建立，永不切换） */
  let globalSseSubscription: SseSubscription | null = null

  /** 全局 SSE 连接状态（与 lastError 解耦：lastError 只承载会话自身错误，SSE 连接状态独立跟踪） */
  // ponytail: 新增 'idle' 初始态——应用启动后尚未尝试 SSE 握手时为 idle，
  // 与 'disconnected'（曾连上后断开/彻底失败）区分，避免绿点亮着却显示「SSE 已断开」的矛盾提示。
  const sseConnectionStatus = ref<'idle' | 'connected' | 'reconnecting' | 'disconnected'>('idle')

  // ============ Agent 缓存 ============
  /** agentName → Agent 信息映射（按 workspaceId 缓存） */
  const agentCache = reactive<Record<string, Record<string, Agent>>>({})

  /**
   * 按 workspaceId 加载 Agent 列表并缓存。
   * 同 workspaceId 不会重复请求。
   */
  async function ensureAgentsLoaded(workspaceId: string): Promise<void> {
    if (agentCache[workspaceId]) return
    try {
      const agents = await listAgents(false, workspaceId)
      const map: Record<string, Agent> = {}
      for (const a of agents) {
        map[a.name] = a
      }
      agentCache[workspaceId] = map
    } catch {
      agentCache[workspaceId] = {}
    }
  }

  /**
   * 获取指定 agent 的信息（displayName、avatar）。
   * @param agentName agent 内部名称（如 "coder"）
   * @returns Agent 信息，找不到返回 null
   */
  function getAgentInfo(agentName: string): Agent | null {
    const wsId = currentWorkspaceId.value
    if (!wsId) return null
    const map = agentCache[wsId]
    if (!map) return null
    return map[agentName] ?? null
  }

  // ============ 计算属性 ============

  /** 当前会话的运行时 */
  const currentRuntime = computed<SessionRuntime | null>(() => {
    const id = currentSessionId.value
    if (!id) return null
    return runtimes[id] ?? null
  })

  /** 当前会话详情 */
  const currentSession = computed<SessionInfo | null>(
    () => currentRuntime.value?.session ?? null
  )

  /** 当前工作区 ID（草稿会话也能获取到，用于 API 调用的 workspaceId 参数） */
  const currentWorkspaceId = computed<string | null>(() => currentRuntime.value?.workspaceId ?? null)

  /** 消息列表（从投影器获取） */
  const messages = computed<SessionMessage[]>(() => currentRuntime.value?.messages ?? [])

  /**
   * 会话内 turn 总数（懒加载骨架导航栏消费）。
   *
   * 初始值来自后端 listTurns 的 totalTurns；流式期间新 turn 由投影器追加到 messages，
   * 取 max(totalTurns, 已加载 turn 数) 兜底，保证骨架点数量始终不落后于实际渲染的 turn。
   */
  const totalTurnCount = computed<number>(() => {
    const rt = currentRuntime.value
    if (!rt) return 0
    const loaded = new Set<string>()
    for (const m of rt.messages) loaded.add(m.turnId)
    return Math.max(rt.totalTurns, loaded.size)
  })

  /**
   * 获取指定消息的 Part 列表（用于 UI 按 Part 分组渲染）。
   * 直接从当前会话的投影器读取，响应式依赖 streamingTick 触发更新。
   */
  function getParts(messageId: string): Part[] {
    const id = currentSessionId.value
    if (!id) return []
    const ints = internals.get(id)
    return ints ? ints.projector.getParts(messageId) : []
  }

  /**
   * 获取指定 childSessionId 对应 subagent 的 agentName（供全局权限/用户问题弹框显示来源标识）。
   * subagent 场景的权限询问统一走全局弹框后，弹框需显示"来自子代理：XXX"以区分多 subagent 并行。
   */
  function getSubagentAgentName(childSessionId: string): string | null {
    const id = currentSessionId.value
    if (!id) return null
    const ints = internals.get(id)
    return ints ? ints.projector.getSubagentAgentName(childSessionId) : null
  }

  /** 消息历史加载中 */
  const messagesLoading = computed<boolean>(() => currentRuntime.value?.messagesLoading ?? false)

  /**
   * 当前会话的 todo 列表（响应式，TodoPanel 消费）。
   *
   * 数据来源：TodoWrite 工具的 ToolSuccess.structured，由 session-projector 在 onToolSuccess 中
   * 同步到 SessionProjector.todos，handleEvent 每次事件后整体替换到 rt.todos 触发响应式更新。
   */
  const currentTodos = computed<TodoItem[]>(() => currentRuntime.value?.todos ?? [])

  /**
   * 当前会话的工具权威源路径集合（响应式，MarkdownView 正文转超链接用）。
   *
   * 数据来源：session-projector 在 onToolSuccess 收集 outputPaths + structured.files，
   * handleEvent 每次事件后整体替换到 rt.toolOutputPaths 触发响应式更新。
   */
  const currentToolOutputPaths = computed<Set<string>>(
    () => currentRuntime.value?.toolOutputPaths ?? new Set<string>()
  )

  /**
   * 当前会话的上下文快照（响应式，ContextPanel 消费）。
   *
   * 数据来源：SSE ContextUpdated 事件（后端 doBeforeStream 每轮推送）。
   * null 表示尚未收到过 ContextUpdated（会话刚创建或从未发起过 turn）。
   */
  const contextSnapshot = computed<ChatContextSnapshot | null>(
    () => currentRuntime.value?.contextSnapshot ?? null
  )

  /**
   * 上下文详情（REST 查询，含 systemSections + messages 摘要 + 工具白名单）。
   *
   * 数据来源：refreshContextInfo 拉取（会话切换 / 收到 ContextChangedSignal）。
   * null 表示尚未拉取过或会话为草稿态。供 ContextPanel "其他"tab 展示。
   */
  const contextInfo = computed<ChatContextInfo | null>(
    () => currentRuntime.value?.contextInfo ?? null
  )

  /**
   * 上下文详情拉取失败标记（响应式，ContextPanel 消费）。
   *
   * true 表示最近一次 refreshContextInfo 失败，当前 contextInfo 是旧数据。
   * 供 ContextPanel 在"上下文"标题旁显示"旧"小标签提示用户。
   */
  const contextInfoError = computed<boolean>(
    () => currentRuntime.value?.contextInfoError ?? false
  )

  /**
   * 当前会话的真实 token 用量快照（响应式，ContextPanel 用量区块消费）。
   *
   * 数据来源：REST /usage 基线（refreshSessionUsage 播种）+ SSE STEP_ENDED 累加。
   * null 表示尚未拉取过（草稿或会话未初始化）。
   */
  const sessionUsage = computed<UsageSnapshot | null>(
    () => currentRuntime.value?.sessionUsage ?? null
  )

  /** 流式状态 */
  const streamStatus = computed<StreamStatus>(() => currentRuntime.value?.streamStatus ?? 'idle')

  /** 最近错误信息 */
  const lastError = computed<string | null>(() => currentRuntime.value?.lastError ?? null)

  /** 最近一次失败的用户输入（用于"重试"按钮回填输入框） */
  const lastFailedPrompt = computed<string | null>(
    () => currentRuntime.value?.lastFailedPrompt ?? null
  )

  /**
   * 当前正在重试的 step 状态（响应式，供 UI 显示"正在重试（第 N 次）..."提示）。
   *
   * null 表示无重试。重试中携带 turnId（用于匹配对应 AssistantMessage）、attempt（重试次数）、message（错误信息）。
   */
  const currentRetrying = computed<{ turnId: string; attempt: number; message: string } | null>(
    () => currentRuntime.value?.currentRetrying ?? null
  )

  /**
   * 最近一次记忆召回可见性（MemoryRecalled 事件更新）。
   *
   * 从当前 runtime 响应式读取（每轮记忆召回后后端推送 live-only 事件）。null 表示本轮未召回记忆。
   * 供 SessionView 显示「已召回 N 条记忆」轻量提示。
   */
  const lastMemoryRecall = computed<{ count: number; timestamp: number } | null>(
    () => currentRuntime.value?.lastMemoryRecall ?? null
  )

  /** 是否正在流式 */
  const isStreaming = computed(() => streamStatus.value === 'streaming')

  /** 当前会话是否为草稿 */
  const isCurrentDraft = computed(() => {
    const id = currentSessionId.value
    return id ? isDraftId(id) : false
  })

  /**
   * 流式 tick：每次有新事件到达时递增，供 UI 层感知流式更新。
   *
   * 设计原因：虽然 messages 数组会被整体替换（触发响应式），但某些 UI 组件
   * 可能依赖 tick 做智能滚动或防抖。保留以兼容旧 UI 逻辑。
   */
  const streamingTick = ref(0)

  // ============ 工作流进度 ============
  /**
   * 当前激活会话的后台工作流进度（按 runId，响应式）。
   *
   * 来源：SSE Workflow* 事件（live-only）在 handleEvent 中原地更新 rt.workflowRuns。
   * 供 ToolWorkflowBlock 按 runId 叠加展示实时进度；切换会话后指向新会话的进度。
   */
  const currentWorkflowRuns = computed<Record<string, WorkflowRunProgress>>(() => {
    const id = currentSessionId.value
    return id ? (runtimes[id]?.workflowRuns ?? {}) : {}
  })

  // ============ 输入内容缓存 ============
  /**
   * 输入内容缓存（跨会话切换持久化，存放于 store 避免组件销毁重建丢失）。
   *
   * - draftInput：草稿会话（新建窗口）的输入内容。草稿全局唯一（createDraft 保证
   *   只有一个草稿 runtime），故用单一字段，与 draftId 解耦——切走空草稿时
   *   runtime 被删除、再次创建草稿拿到新 draftId，draftInput 仍保留。
   * - sharedInputs：已有会话（老聊天窗口）按 sessionId 隔离的输入内容。
   *   每个会话拥有独立的输入缓存，切换会话时互不干扰。
   *
   * 设计原因：InputBar 在 SessionView 的 v-if/v-else 分支切换时会被销毁重建，
   * 本地 ref 状态会丢失。放到 store 保证跨会话切换时输入内容不丢失。
   *
   * 持久化：两个 ref 同步到 localStorage，应用重启后仍可恢复未发送的暂存内容，
   * 避免误关闭窗口导致输入丢失。
   */
  const draftInput = ref(readDraftCache(STORAGE_KEY_DRAFT_INPUT))
  watch(draftInput, (v) => writeDraftCache(STORAGE_KEY_DRAFT_INPUT, v))

  /** 按 sessionId 隔离的输入缓存：Record<sessionId, text> */
  const sharedInputs = ref<Record<string, string>>(readSharedInputsCache())
  watch(sharedInputs, (v) => writeSharedInputsCache(v), { deep: true })

  /** 读取指定会话的输入缓存（不存在时返回空串） */
  function getSharedInput(sessionId: string): string {
    return sharedInputs.value[sessionId] ?? ''
  }

  /** 写入指定会话的输入缓存（空串时移除该会话的缓存项） */
  function setSharedInput(sessionId: string, value: string): void {
    const next = { ...sharedInputs.value }
    if (value) {
      next[sessionId] = value
    } else {
      delete next[sessionId]
    }
    sharedInputs.value = next
  }

  // ============ 权限模式 ============
  /**
   * 草稿态权限模式（前端内存，草稿全局唯一）。
   *
   * 草稿会话在后端没有 Session 实体，无法调 switchPermissionMode API，故前端单独维护。
   * 发送首条消息创建会话时（apiCreateSession）把该值作为初始 permissionMode 传给后端，完成同步。
   * 已有会话的模式直接从 session.permissionMode 读取（currentPermissionMode computed 派生）。
   */
  const draftPermissionMode = ref<PermissionMode>('default')

  /**
   * 新草稿初始权限模式 = 进入草稿时的全局 chat.permissionMode（「高级」设置），锁定不实时跟随。
   *
   * 「同步兜底 + 异步校正」：
   * - chat 段已加载：同步用缓存全局值立即赋值（不触发网络，createDraft 返回时初值已就绪）。
   * - chat 段未加载：先异步 fetchSegment('chat') 拉取后校正（不影响 createDraft 同步返回与首屏）。
   * 值非法/缺失一律回退 'default'，防止后端/旧配置污染草稿。
   */
  async function syncDraftPermissionModeFromGlobal(): Promise<void> {
    const cfgStore = useSettingsConfigStore()
    if (!cfgStore.segmentLoaded.chat) {
      await cfgStore.fetchSegment('chat')
    }
    const global = cfgStore.settings.chat?.permissionMode
    draftPermissionMode.value = PERMISSION_MODES.some((m) => m.code === global)
      ? (global as PermissionMode)
      : 'default'
  }

  /**
   * 当前生效的权限模式：
   * - 草稿态 -> draftPermissionMode（前端内存）
   * - 已有会话 -> currentSession.permissionMode（后端 session.json 持久化）
   */
  const currentPermissionMode = computed<PermissionMode>(
    () => currentSession.value?.permissionMode ?? draftPermissionMode.value
  )

  // ============ 模型选择 ============
  /**
   * 草稿态模型选择（前端内存，草稿全局唯一）。
   *
   * 与 draftPermissionMode 对称：草稿会话无后端 Session 实体，无法调 switchModel API，故前端单独维护。
   * 发送首条消息创建会话时（apiCreateSession）把该值作为初始 provider/model 传给后端，完成同步。
   * null 表示草稿态未切换过模型，创建会话时后端回落 defaultModel。已有会话的模型直接从 session.provider/model
   * 读取（currentModel computed 派生）。
   *
   * 关键约束：InputBar 切换模型时不再调 settingsConfigStore.changeDefaultModel 修改全局 defaultModel，
   * 仅在草稿态更新本字段或在已有会话调 switchModel API，确保草稿/session 切换模型只影响当前 session 状态。
   */
  const draftModel = ref<{ provider: string; model: string } | null>(null)

  /**
   * 当前生效的模型（ModelInfo）。
   *
   * 派生链（按确认的设计）：session.meta > draftModel > defaultModel > null。
   * 每一步找不到匹配项时继续往下兜底，而不是直接返回 null——避免 session.meta 对应的模型被删除后 UI 显示"未配置模型"。
   *
   * - 已有会话 -> 从 modelStore.models 中查找匹配 session.provider+session.model 的项；找不到则继续兜底
   * - 草稿态 -> 从 modelStore.models 中查找匹配 draftModel 的项；找不到则继续兜底
   * - 兜底 -> modelStore.defaultModel（后端 settings.json 的 defaultModel）
   * - 全部缺失 -> null（UI 显示"未配置模型"）
   */
  const currentModel = computed<ModelInfo | null>(() => {
    const modelStore = useModelStore()
    const sess = currentSession.value
    // 已有会话：优先用 session.meta 的 provider/model 在 models 列表中查找
    if (sess?.provider && sess?.model) {
      const found = modelStore.models.find((m) => m.provider === sess.provider && m.model === sess.model)
      if (found) return found
      // session.meta 对应的模型可能已被删除或 provider 名称变更，继续兜底 defaultModel
    }
    // 草稿态：用 draftModel 在 models 列表中查找
    if (draftModel.value) {
      const found = modelStore.models.find(
        (m) => m.provider === draftModel.value!.provider && m.model === draftModel.value!.model
      )
      if (found) return found
      // draftModel 对应的模型可能已被删除，继续兜底 defaultModel
    }
    // 兜底：后端 defaultModel
    return modelStore.defaultModel
  })

  // ============ 会话级 TTS 开关 ============
  /**
   * 草稿态会话 TTS 开关（前端内存，草稿全局唯一）。
   *
   * 与 draftPermissionMode / draftModel 对称：草稿会话无后端 Session 实体，无法调 switchTtsEnabled API，
   * 故前端单独维护。发送首条消息创建会话时后端默认 ttsEnabled=false（新建会话默认关闭），
   * 草稿态不向后端透传该字段。已有会话的开关直接从 session.ttsEnabled 读取（currentTtsEnabled computed 派生）。
   *
   * 仅用于草稿态 UI 即时反馈（喇叭按钮点击态），创建会话后以后端默认 false 为准。
   */
  const draftTtsEnabled = ref(false)

  /**
   * 当前生效的会话级 TTS 开关：
   * - 草稿态 -> draftTtsEnabled（前端内存，仅 UI 即时反馈）
   * - 已有会话 -> currentSession.ttsEnabled（后端 session.meta 持久化）
   */
  const currentTtsEnabled = computed<boolean>(
    () => currentSession.value?.ttsEnabled ?? draftTtsEnabled.value
  )

  // ============ 工具管理模式 ============
  /**
   * 草稿态工具管理模式（前端内存，草稿全局唯一）。
   *
   * 与 draftPermissionMode 对称：草稿会话无后端 Session 实体，工具模式创建后不可变、无切换 API，
   * 故前端单独维护。发送首条消息创建会话时（apiCreateSession）把该值作为初始 toolMode 传给后端完成同步；
   * 未切换时透传 null，由后端回落到全局默认 hiddenTools.mode。已有会话的模式直接从
   * session.toolMode 读取（currentToolMode computed 派生）。
   */
  const draftToolMode = ref<ToolMode | null>(null)

  /**
   * 当前生效的工具管理模式：
   * - 草稿态 -> draftToolMode（前端内存，未预选时为 null，创建会话时回落全局默认）
   * - 已有会话 -> currentSession.toolMode（后端 session.meta 持久化，创建后不可变，只读显示）
   */
  const currentToolMode = computed<ToolMode | null>(
    () => currentSession.value?.toolMode ?? draftToolMode.value
  )

  // ============ 内部辅助 ============

  /** 获取或创建运行时 */
  function getOrCreateRuntime(id: string, workspaceId: string, isDraft: boolean): SessionRuntime {
    // 草稿 session 不参与 LRU（生命周期短，无需淘汰）
    if (!isDraft) {
      touch(id)
    }
    if (!runtimes[id]) {
      runtimes[id] = createRuntime(workspaceId, isDraft)
      internals.set(id, createInternals())
    }
    return runtimes[id]
  }

  /** 获取内部簿记 */
  function getInternals(id: string): RuntimeInternals {
    if (!internals.has(id)) {
      internals.set(id, createInternals())
    }
    return internals.get(id)!
  }

  /** 移除运行时（清理 per-session 状态；全局 SSE 单独管理，不随 session 卸载） */
  function removeRuntime(id: string): void {
    internals.delete(id)
    delete runtimes[id]
    // 同步清理 LRU 簿记，避免 lastAccess 中残留已不存在的 session
    lastAccess.delete(id)
  }

  // ============ LRU 缓存管理 ============
  //
  // 受保护 session 集合（streaming 中 / 加载中 / 当前激活）不会被 evictIfNeeded 淘汰，
  // 确保进行中的 turn 不会因缓存上限被清理导致状态丢失。淘汰仅发生在新增 session 触发上限时。

  /** 受保护 session 集合（永不淘汰）：streaming 中 + 加载中 + 当前激活 */
  function protectedSessions(): Set<string> {
    const set = new Set<string>()
    for (const [id, rt] of Object.entries(runtimes)) {
      if (rt.streamStatus === 'streaming') set.add(id)
    }
    for (const [id, ints] of internals) {
      if (ints.initPromise) set.add(id)
    }
    if (currentSessionId.value) set.add(currentSessionId.value)
    return set
  }

  /**
   * 更新 LRU 访问时间戳并触发淘汰检查。
   *
   * 每次 getOrCreateRuntime 访问非草稿 session 时调用，保证最近访问的 session 留在缓存内。
   */
  function touch(id: string): void {
    lastAccess.set(id, Date.now())
    evictIfNeeded()
  }

  /**
   * 超过 SESSION_CACHE_LIMIT 上限时淘汰最久未访问的非受保护 session。
   *
   * ponytail: O(n log n) 排序——n 上限 40，可接受；未来 session 数量爆炸时可改用 LinkedHashMap 式双向链表。
   */
  function evictIfNeeded(): void {
    if (lastAccess.size <= SESSION_CACHE_LIMIT) return
    const protectedSet = protectedSessions()
    const candidates = [...lastAccess.entries()]
      .filter(([id]) => !protectedSet.has(id))
      .sort((a, b) => a[1] - b[1])
    while (lastAccess.size > SESSION_CACHE_LIMIT && candidates.length > 0) {
      const [id] = candidates.shift()!
      dropSession(id)
    }
  }

  /**
   * 淘汰并清理 session 运行时 + LRU 簿记。
   *
   * 与 removeRuntime 的区别：dropSession 仅在 LRU 淘汰路径调用，语义上"暂时清理，切回时重建"；
   * removeRuntime 用于显式删除会话（removeSession）或清理草稿，语义上"彻底移除"。
   * 两者实现等价（均清理 runtimes/internals/lastAccess），但语义分离便于未来扩展（如 dropSession
   * 可加日志或保留快照）。
   */
  function dropSession(id: string): void {
    removeRuntime(id)
  }

  /**
   * 解析会话所属工作区 ID。
   *
   * ponytail: 优先取运行时已记录的 workspaceId，其次从活跃会话列表反查；
   * 归档会话不在活跃列表（已被 status 过滤），需查 archivedSessions；
   * 三者都无时抛错——通常意味着会话不在当前工作区或归档列表未加载。
   */
  function resolveWorkspaceId(id: string): string {
    const fromRt = runtimes[id]?.workspaceId
    if (fromRt) return fromRt
    const fromList = sessions.value.find((s) => s.id === id)?.workspaceId
    if (fromList) return fromList
    // 归档会话不在 sessions 列表（已被 status 过滤），需查 archivedSessions
    const fromArchived = archivedSessions.value.find((s) => s.id === id)?.workspaceId
    if (fromArchived) return fromArchived
    throw new Error(`无法定位会话 ${id} 的工作区 ID，请确认会话属于当前工作区`)
  }

  /**
   * 从 EventEnvelope 解析 workspaceId。
   *
   * 全局 SSE 推送的事件顶层带 workspaceId（后端 EventBus 填充），直接读取；
   * 缺失时（不应发生，后端契约保证）从 runtimes 反查作为兜底。
   */
  function resolveWorkspaceIdFromEnvelope(envelope: EventEnvelope, sessionId: string): string {
    if (envelope.workspaceId) return envelope.workspaceId
    const fromRt = runtimes[sessionId]?.workspaceId
    if (fromRt) return fromRt
    // ponytail: 后端契约保证 envelope.workspaceId 非空，此处仅兜底
    throw new Error(`无法从 envelope 解析 workspaceId | sessionId=${sessionId} | type=${envelope.type}`)
  }

  // ============ 列表操作 ============

  /**
   * 加载会话列表（遍历所有 workspace 并发拉取，合并后按 updatedAt 降序排序）。
   *
   * 方案 A：Sidebar 按已加载会话的 workspaceId 派生分组，因此需加载全部 workspace 的会话，
   * 重启后才能看到所有 workspace 分组。workspaces 为空时清空列表；单个 workspace 拉取失败
   * 降级为空数组，不影响其他 workspace。
   */
  async function loadSessions(): Promise<void> {
    const wsStore = useWorkspaceStore()
    const allWorkspaces = wsStore.workspaces
    if (allWorkspaces.length === 0) {
      sessions.value = []
      return
    }
    listLoading.value = true
    try {
      const results = await Promise.all(
        allWorkspaces.map((ws) =>
          apiListSessions(ws.id).catch(() => [] as SessionSummary[])
        )
      )
      // 合并后按 updatedAt 降序（ISO 8601 字符串可直接字典序比较）
      sessions.value = results
        .flat()
        .sort((a, b) => (b.updatedAt ?? '').localeCompare(a.updatedAt ?? ''))
    } finally {
      listLoading.value = false
    }
  }

  // ============ 草稿会话 ============

  /**
   * 创建草稿会话（仅前端，不调用后端）。
   *
   * 点击 + 或选择工作区时调用，只创建本地空界面。
   * 首条消息发送时才真正调用 POST /api/session 创建后端会话。
   * 如果已有未使用的草稿，会被丢弃。
   *
   * @param workspaceId 工作区 ID（从 workspace store 的 currentWorkspaceId 获取）
   * @returns 草稿会话 id
   */
  function createDraft(workspaceId: string): string {
    // 新草稿锁定进入时的全局默认权限模式（后端 chat.permissionMode）：同步用已缓存全局值兜底、异步校正未加载段；
    // 草稿内切换仅改内存 draftPermissionMode，不影响全局（见 syncDraftPermissionModeFromGlobal）。覆盖丢弃旧草稿与复用空草稿两条路径
    void syncDraftPermissionModeFromGlobal()
    // 丢弃已有的草稿（未发送消息的空草稿）
    for (const [existingId, rt] of Object.entries(runtimes)) {
      if (rt.isDraft && existingId !== currentSessionId.value) {
        removeRuntime(existingId)
      }
    }
    // 如果当前就是一个空草稿（没有消息），直接复用
    if (currentSessionId.value) {
      const currentRt = runtimes[currentSessionId.value]
      if (currentRt?.isDraft && currentRt.messages.length === 0) {
        currentRt.workspaceId = workspaceId
        return currentSessionId.value
      }
    }

    const draftId = genLocalId('draft')
    getOrCreateRuntime(draftId, workspaceId, true)
    currentSessionId.value = draftId
    // 草稿无历史，懒加载骨架无更早可加载
    hasMoreTurns.value = false
    return draftId
  }

  // ============ 当前会话操作 ============

  /**
   * 持久化当前会话 ID 到后端 context.json（用于重启后恢复上次对话框）。
   *
   * ponytail: 不做 localStorage 首屏缓存——会话 id 仅在会话列表加载后有意义，
   * 缓存已删除会话的 id 反而引发闪烁；启动时直接从后端 context 读取并校验存在性。
   */
  function persistCurrentSessionId(id: string | null): void {
    const contextStore = useContextStore()
    contextStore
      .patch({ currentSessionId: id ?? null })
      .catch((e) => console.error('[SESSION] 持久化 currentSessionId 到后端失败', e))
  }

  // ============ 上下文详情拉取（A4：信号推送 + 按模块拉取） ============

  /** per-session 防抖定时器（100ms 合并连发信号） */
  const refreshTimers = new Map<string, ReturnType<typeof setTimeout>>()
  /** per-session 请求序号（防乱序覆盖：仅最新请求的响应才能写入） */
  const refreshSeqs = new Map<string, number>()
  /**
   * per-session 待拉取模块累积集（防抖窗口内合并多个 ContextChangedSignal 的 changedSections）。
   * 定时器触发时取出并清空，转成 sections 参数传给后端，实现「同一时间窗内多个信号合并为一次按模块拉取」。
   */
  const pendingSections = new Map<string, Set<ChangedSection>>()

  /**
   * 异步刷新 contextInfo（带 100ms 防抖 + 请求序号防乱序 + 按模块拉取 + 失败保留旧数据）。
   *
   * 触发时机：
   *   - 会话切换（selectSession）：全量拉取（changedSections 缺省）
   *   - 收到 ContextChangedSignal 信号（后端推送，主路径）：按 changedSections 拉取对应模块
   *
   * 按模块拉取：changedSections 指定要拉取的模块（'system'/'messages'/'tools'）， 后端仅返回对应字段，其他字段为 null。
   * 响应合并到 rt.contextInfo：非 null 字段替换旧值，null 字段保留旧值（统计快照始终替换）。
   * 防抖合并：100ms 窗口内多个信号的 changedSections 累积到 pendingSections， 一次性拉取所有变化模块，减少请求数。
   *
   * 失败时不清空旧数据，仅设置 contextInfoError=true 供 UI 显示"旧"小标签。
   * 乱序保护：每次请求递增 seq，响应回来时检查 seq 是否匹配，不匹配则丢弃。
   *
   * @param id 会话 ID
   * @param workspaceId 工作区 ID
   * @param changedSections 可选，指定拉取的模块集合；缺省表示全量拉取（如会话切换首次加载）
   */
  function refreshContextInfo(id: string, workspaceId: string, changedSections?: ChangedSection[]): void {
    // 累积 changedSections 到 pendingSections（防抖合并）
    if (changedSections && changedSections.length > 0) {
      let set = pendingSections.get(id)
      if (!set) {
        set = new Set()
        pendingSections.set(id, set)
      }
      for (const s of changedSections) set.add(s)
    } else {
      // 全量拉取请求：清空 pendingSections，标记为全量（set 为空表示全量）
      pendingSections.set(id, new Set())
    }
    const old = refreshTimers.get(id)
    if (old) clearTimeout(old)
    refreshTimers.set(id, setTimeout(async () => {
      refreshTimers.delete(id)
      const rt = runtimes[id]
      if (!rt || rt.isDraft) {
        pendingSections.delete(id)
        return
      }
      // 取出本次要拉取的模块集合，并清空 pending
      const pending = pendingSections.get(id) ?? new Set<ChangedSection>()
      pendingSections.delete(id)
      // sections 参数：pending 为空集表示全量拉取（不传 sections 参数）
      const sectionsParam = pending.size > 0 ? [...pending] : undefined
      // 递增请求序号（乱序保护）
      const seq = (refreshSeqs.get(id) ?? 0) + 1
      refreshSeqs.set(id, seq)
      try {
        const info = await apiGetContextInfo(id, workspaceId, sectionsParam)
        // 仅最新请求的响应才能写入
        if (refreshSeqs.get(id) !== seq) return
        // 按模块合并：非 null 字段替换旧值，null 字段保留旧值（统计快照始终替换）
        const oldInfo = rt.contextInfo
        rt.contextInfo = {
          estimatedTokens: info.estimatedTokens,
          tokenThreshold: info.tokenThreshold,
          maxContextTokens: info.maxContextTokens,
          reservedOutputTokens: info.reservedOutputTokens,
          messageCount: info.messageCount,
          lastCompactionMessageId: info.lastCompactionMessageId,
          lastCompactionAt: info.lastCompactionAt,
          percent: info.percent,
          systemSections: info.systemSections ?? oldInfo?.systemSections ?? null,
          ruleSections: info.ruleSections ?? oldInfo?.ruleSections ?? null,
          messages: info.messages ?? oldInfo?.messages ?? null,
          allowedTools: info.allowedTools ?? oldInfo?.allowedTools ?? null,
          loadedTools: info.loadedTools ?? oldInfo?.loadedTools ?? null,
          usage: info.usage ?? oldInfo?.usage ?? null
        }
        rt.contextInfoError = false
        // contextInfo 附带真实用量账本（后端始终返回）：覆盖本地 sessionUsage 并重新播种去重簿记，
        // 与 refreshSessionUsage 的基线语义一致，实现「每次 getContextInfo 都同步刷新用量区块」
        if (info.usage) {
          rt.sessionUsage = info.usage
          seedAccumulatedStepIds(getInternals(id), info.usage)
        }
        // 用 REST 数据初始化 contextSnapshot（仅当尚未收到 SSE ContextUpdated 事件时）
        // SSE 事件到达后会覆盖此初始值，确保实时性
        if (!rt.contextSnapshot) {
          rt.contextSnapshot = {
            estimatedTokens: info.estimatedTokens,
            tokenThreshold: info.tokenThreshold,
            maxContextTokens: info.maxContextTokens,
            reservedOutputTokens: info.reservedOutputTokens,
            messageCount: info.messageCount,
            lastCompactionMessageId: info.lastCompactionMessageId,
            lastCompactionAt: info.lastCompactionAt,
          }
        }
      } catch (e) {
        if (refreshSeqs.get(id) !== seq) return
        rt.contextInfoError = true
        console.warn('[refreshContextInfo] 拉取失败，保留旧数据 | id=', id, 'sections=', sectionsParam, e)
      }
    }, 100))
  }

  /**
   * 异步刷新 sessionUsage（REST 基线条 + step 去重簿记播种）。
   *
   * 会话打开/切换时调用，拉取 /usage 基线快照作为 sessionUsage 的初始账本，
   * 并把基线中所有已计入的 stepId 播种进 `accumulatedStepIds`——之后实时 STEP_ENDED
   * 事件先查该集合，命中则跳过（防 SSE 重连/历史回放重复累加）。
   *
   * 失败静默：用量区块展示实时 SSE 累加，基线拉取失败仅导致初始值缺失，不阻断会话。
   */
  async function refreshSessionUsage(id: string, workspaceId: string): Promise<void> {
    const rt = runtimes[id]
    if (!rt || rt.isDraft) return
    try {
      const snap = await apiGetSessionUsage(id, workspaceId)
      if (runtimes[id] !== rt) return
      rt.sessionUsage = snap
      // 播种去重簿记：基线快照里所有 turn 的 stepId 已计入 sessionUsage
      seedAccumulatedStepIds(getInternals(id), snap)
    } catch (e) {
      console.warn('[refreshSessionUsage] 拉取失败，保留空账本 | id=', id, e)
    }
  }

  /**
   * 播种去重簿记：把快照里所有已计入的 stepId 加入 `accumulatedStepIds`，
   * 防止后续 STEP_ENDED 事件对这些 step 重复累加（refreshSessionUsage 与 refreshContextInfo 共用）。
   */
  function seedAccumulatedStepIds(ints: RuntimeInternals, snap: UsageSnapshot): void {
    for (const turn of Object.values(snap.turns)) {
      for (const stepId of Object.keys(turn.steps)) {
        ints.accumulatedStepIds.add(stepId)
      }
    }
  }

  /**
   * 切回被淘汰 session 时从 REST 增量恢复。
   *
   * 只拉最近 1 个 turn（limit=1）供投影器初始化消息列表，更早历史由
   * {@link loadMoreTurns} 用 nextCursor 游标按需追加。相比全量拉取（limit=50），
   * 减少切回时的 HTTP 体积与投影器重建成本，符合 opencode 的增量恢复模型。
   *
   * @param id 会话 id
   * @param workspaceId 工作区 id
   */
  async function initializeFromRest(id: string, workspaceId: string): Promise<void> {
    const rt = getOrCreateRuntime(id, workspaceId, false)
    const sessionInfo = await apiGetSession(id, workspaceId)
    rt.session = sessionInfo
    rt.workspaceId = sessionInfo.workspaceId
    // 异步加载 Agent 列表缓存（不阻塞消息渲染）
    ensureAgentsLoaded(sessionInfo.workspaceId)
    // 增量恢复：只拉最近 1 个 turn 初始化投影器，更早历史由 loadMoreTurns 游标追加
    const turnList = await apiListTurns(id, workspaceId, null, 1)
    const ints = getInternals(id)
    ints.projector.initFromTurns(turnList.turns, id)
    rt.messages = ints.projector.getMessages()
    // 缓存已加载 turns + 下一页游标，供 loadMoreTurns 追加更早历史
    ints.allLoadedTurns = turnList.turns
    ints.nextCursor = turnList.nextCursor
    // 同步懒加载骨架：本次初始化的会话是否还有更早历史可加载
    syncHasMoreTurns(ints)
    // 记录会话 turn 总数（懒加载骨架：导航栏据此渲染未加载的占位点）
    rt.totalTurns = turnList.totalTurns ?? turnList.turns.length
    // 计算 durable 增量游标：取所有 turn 的最大 lastSeq，无历史时传 null 全量拉取
    const maxSeq = turnList.turns.length > 0
      ? Math.max(...turnList.turns.map((t) => t.lastSeq))
      : 0
    // 拉 durable 历史增量（maxSeq 之后），更新 lastDurableSeq
    // preserveMessages=true 跳过 reset（initFromTurns 已设置）
    await loadDurableHistory(id, rt.workspaceId, maxSeq > 0 ? maxSeq : null, {
      preserveMessages: true
    })
    // apply pendingEvents buffer（初始化期间后端推送的事件，projector 按 id 去重）
    flushPendingEvents(id)
    // 异步补齐 SubagentPart children（不阻塞消息渲染，加载完成后自动刷新）
    loadSubagentChildrenAsync(ints, id, rt)
    // 拉取独立音频事件流，重建历史音频回放（不阻塞主流程，失败静默）
    void loadAudioHistory(id, rt.workspaceId)
    // 拉取真实 token 用量基线（不阻塞主流程，失败静默；累计账本由 STEP_ENDED 实时累加）
    void refreshSessionUsage(id, rt.workspaceId)
  }

  /**
   * 确保 runtime 已初始化（会话详情 + turn 历史 + durable 历史）。
   *
   * 薄封装：负责 initPromise 去重、messagesLoading 状态与错误处理，实际恢复逻辑委托
   * {@link initializeFromRest}（limit=1 增量恢复）。rt.session 非空（已初始化过）时 no-op。
   *
   * @param id 会话 id
   * @param workspaceId 工作区 id
   */
  function ensureRuntimeInitialized(id: string, workspaceId: string): Promise<void> {
    const ints = getInternals(id)
    // 已有进行中的初始化 Promise：复用，避免重复 HTTP 请求
    if (ints.initPromise) {
      return ints.initPromise
    }

    const rt = getOrCreateRuntime(id, workspaceId, false)
    // 已初始化过（rt.session 非空）：no-op
    if (rt.session) {
      return Promise.resolve()
    }

    rt.messagesLoading = true
    const promise = initializeFromRest(id, workspaceId)
      .then(() => {
        rt.messagesLoading = false
        ints.initPromise = null
      })
      .catch((e) => {
        // fast-fail：清空 buffer + 标记错误状态 + 允许下次事件再触发
        ints.pendingEvents = []
        ints.initPromise = null
        rt.messagesLoading = false
        rt.streamStatus = 'error'
        rt.lastError = e instanceof Error ? e.message : String(e)
        console.error('[ensureRuntimeInitialized] 初始化失败 | id=', id, '| err=', e)
        throw e
      })

    ints.initPromise = promise
    return promise
  }

  /**
   * 当前会话是否还有更早历史可加载（懒加载 to-top 触发依据）。
   *
   * 响应式单体：懒加载骨架只关心"当前可见会话"是否还能上滚，故用单一 ref 记录，
   * 在切换会话 / 初始化 / 加载更多 / mutation 后同步。意念上等价于
   * internals.nextCursor 非空，但 nextCursor 存于非响应式 internals，故用本 ref 反应式暴露。
   */
  const hasMoreTurns = ref(false)

  /** 同步当前会话的 hasMoreTurns（依据 internals.nextCursor 是否还有更早历史） */
  function syncHasMoreTurns(ints: RuntimeInternals): void {
    hasMoreTurns.value = !!ints.nextCursor
  }

  /**
   * 加载更早的 turn 历史（用户上滚触发）。
   *
   * 使用 {@link RuntimeInternals.nextCursor} 游标拉取更早的一页 turn，合并到 allLoadedTurns 头部，
   * 再用 initFromTurns 整体重建投影器（projector 不支持增量 prepend，只能 reset+rebuild）。
   *
   * 重建后会丢失 SSE 实时事件追加的状态（streaming 中的 part 视图），故仅在 turn 空闲期调用；
   * streaming 中调用会破坏进行中的 part 视图。调用方需确保非 streaming 状态。
   *
   * @param id 会话 ID
   * @param workspaceId 工作区 ID
   * @returns 是否成功加载了更多 turn（false 表示已到最早或无 runtime）
   */
  async function loadMoreTurns(id: string, workspaceId: string): Promise<boolean> {
    const ints = internals.get(id)
    const rt = runtimes[id]
    if (!ints || !rt || !ints.nextCursor) {
      // 无 runtime 或已到最早，无更多历史
      syncHasMoreTurns(ints ?? getInternals(id))
      return false
    }
    // streaming 中拒绝重建（会丢失进行中的 part 视图）
    if (rt.streamStatus === 'streaming') {
      return false
    }
    try {
      const page = await apiListTurns(id, workspaceId, ints.nextCursor, 50)
      if (page.turns.length === 0) {
        ints.nextCursor = null
        syncHasMoreTurns(ints)
        return false
      }
      // 合并：更早的页在前，已加载的在后（按 lastSeq 升序）
      ints.allLoadedTurns = [...page.turns, ...ints.allLoadedTurns]
      ints.nextCursor = page.nextCursor
      // 刷新会话 turn 总数（懒加载骨架导航栏的占位点数量）
      rt.totalTurns = page.totalTurns ?? rt.totalTurns
      // 整体重建投影器（initFromTurns 内部 reset + 重建消息列表 + Part 视图）
      ints.projector.initFromTurns(ints.allLoadedTurns, id)
      rt.messages = ints.projector.getMessages()
      syncHasMoreTurns(ints)
      return true
    } catch (e) {
      console.error('[loadMoreTurns] 加载更早 turn 失败 | id=', id, '| err=', e)
      return false
    }
  }

  /**
   * 加载当前会话的更早 turn（懒加载入口，MessageList 上滚到顶调用）。
   *
   * 薄封装：取当前会话 id + workspaceId 委托 {@link loadMoreTurns}，避免组件层重复取状态。
   */
  async function loadMoreTurnsForCurrent(): Promise<boolean> {
    const id = currentSessionId.value
    if (!id) return false
    const rt = runtimes[id]
    if (!rt) return false
    return loadMoreTurns(id, rt.workspaceId)
  }

  /**
   * 刷新 pendingEvents buffer：apply 所有暂存事件到投影器并更新 messages。
   *
   * 在 ensureRuntimeInitialized 完成后调用。projector 按 id 去重，与初始化期间拉取的
   * durable 历史重复 apply 安全。apply 后清空 buffer。
   */
  function flushPendingEvents(id: string): void {
    const ints = internals.get(id)
    if (!ints || ints.pendingEvents.length === 0) return
    for (const envelope of ints.pendingEvents) {
      ints.projector.apply(envelope)
      // 更新 lastDurableSeq（apply 后实时维护，供切回时增量拉取）
      if (envelope.seq != null) {
        const seq = envelope.seq
        if (ints.lastDurableSeq == null || seq > ints.lastDurableSeq) {
          ints.lastDurableSeq = seq
        }
      }
    }
    ints.pendingEvents = []
    const rt = runtimes[id]
    if (rt) {
      rt.messages = ints.projector.getMessages()
      rt.todos = ints.projector.getTodos()
      rt.toolOutputPaths = ints.projector.getToolOutputPaths()
      rt.currentRetrying = ints.projector.getCurrentRetrying()
      streamingTick.value++
    }
  }

  /**
   * 选中会话：加载详情 + REST 拉 turn 历史 + 订阅全局 SSE 事件流（混合模式）。
   *
   * 全局 SSE 架构：SSE 永不断开，切换 session 仅做 runtime 初始化 + durable 增量对齐。
   *
   * 首次访问：
   *   1. 委托 ensureRuntimeInitialized 加载会话详情 + turn 历史 + durable 历史
   *   2. 全局 SSE 已订阅（幂等），事件实时 apply 到投影器
   *
   * 切回（已访问过）：
   *   - 用 lastDurableSeq 做 after 游标增量拉取 durable 历史（兜底 SSE 真断过的场景，正常情况下增量=0）
   *   - 投影器状态保留，SSE 增量事件追加到现有消息列表
   *
   * @param id 会话 id
   */
  async function selectSession(id: string): Promise<void> {
    if (currentSessionId.value === id) return

    // 单一播放限制：切换 session 时若当前有其他 session 正在播放声音 → 硬性阻止 + 友好提示。
    // 「自身」规则：目标 session 就是正在播放的活跃 session 时允许切换（便于切回该会话管理播放）。
    const activeAudioSession = useTtsStore().activeSessionId
    if (activeAudioSession && activeAudioSession !== id) {
      toastWarning('音频播放中，请先停止播放再切换会话')
      return
    }

    // 切走当前会话：仅空草稿丢弃（非草稿保留 runtime，全局 SSE 不断开）
    if (currentSessionId.value) {
      const curId = currentSessionId.value
      const curRt = runtimes[curId]
      if (curRt?.isDraft && curRt.messages.length === 0) {
        removeRuntime(curId)
      }
    }

    // 切换会话时停止 TTS 播放（避免上一个会话的音频延续到新会话）
    useTtsStore().stopAll()

    currentSessionId.value = id
    if (!isDraftId(id)) {
      persistCurrentSessionId(id)
    }

    // 草稿不订阅 SSE
    const existingRt = runtimes[id]
    if (existingRt?.isDraft) return

    const workspaceId = resolveWorkspaceId(id)
    // 跟随：切换会话后，当前活跃工作区需同步到该会话所属工作区
    await syncWorkspaceToSession(workspaceId)
    const rt = getOrCreateRuntime(id, workspaceId, false)
    const ints = getInternals(id)
    // 同步懒加载骨架：切回会话时按该会话的 nextCursor 重置"是否还有更早历史"
    syncHasMoreTurns(ints)

    // 重置 contextInfo（避免显示上一个会话的数据，后续由 refreshContextInfo 异步填充）
    rt.contextInfo = null
    rt.contextInfoError = false
    // 异步刷新 contextInfo（不阻塞 selectSession 主流程，100ms 防抖合并连发信号）
    void refreshContextInfo(id, workspaceId)
    // 重置用量账本 + 异步拉取基线（真实 token 消耗，供 ContextPanel 用量区块展示）
    rt.sessionUsage = null
    void refreshSessionUsage(id, workspaceId)

    // 确保全局 SSE 已订阅（幂等；应用启动即订阅，切换 session/workspace 不断开）
    ensureGlobalSse()

    // 首次访问：委托 ensureRuntimeInitialized 完成完整初始化
    if (!rt.session) {
      await ensureRuntimeInitialized(id, workspaceId)
      return
    }

    // 切回：不重新拉取消息数据，仅显示当前 session 内存中已有的内容（懒加载骨架语义）。
    // ponytail: 之前用 lastDurableSeq 做 after 游标增量拉取 durable 历史，但已完成会话的
    // lastDurableSeq 为 null，会触发全量拉取导致显示全部内容。SSE 已实时维护增量，无需兜底。
    // 切回时刷新音频历史（不阻塞主流程，失败静默）
    void loadAudioHistory(id, rt.workspaceId)
  }

  /**
   * 跟随：切换会话后，将当前活跃工作区同步到该会话所属工作区。
   *
   * 复用 {@link useWorkspaceStore#selectWorkspace}（走后端 switch 端点并预热缓存），
   * 仅当目标工作区与当前不一致时才触发；失败不阻断会话切换，仅记录日志。
   */
  async function syncWorkspaceToSession(workspaceId: string): Promise<void> {
    const wsStore = useWorkspaceStore()
    if (wsStore.currentWorkspaceId === workspaceId) return
    const ws = wsStore.workspaces.find((w) => w.id === workspaceId)
    if (!ws) {
      console.warn(`[SESSION] 找不到会话所属工作区 ${workspaceId}，跳过工作区跟随`)
      return
    }
    try {
      await wsStore.selectWorkspace(ws)
    } catch (e) {
      console.error(`[SESSION] 跟随工作区 ${workspaceId} 失败，会话切换不受影响`, e)
    }
  }

  /** 清空当前会话选择（不删除会话，仅取消选中；全局 SSE 不断开） */
  function clearCurrent(): void {
    const id = currentSessionId.value
    // 先记录是否为草稿，避免 removeRuntime 后无法再判断
    const wasDraft = id ? runtimes[id]?.isDraft : false
    if (id) {
      const rt = runtimes[id]
      if (rt?.isDraft) {
        // 草稿：直接移除（没有后端数据需要保留）
        removeRuntime(id)
      }
      // 非草稿会话：保留 runtime，全局 SSE 不断开，lastDurableSeq 已被 handleEvent 实时维护
    }
    currentSessionId.value = null
    // 草稿会话不落后端，无需（也无法）清理 context；仅真实会话需要同步取消选中
    if (id && !wasDraft) {
      persistCurrentSessionId(null)
    }
  }

  // ============ Turn 级删除 / 回退 ============

  /**
   * 删除/回退 mutation 后重新加载当前会话状态。
   *
   * 共享流程：重新拉 listTurns → initFromTurns（内部已 reset）
   * → 用最新 maxSeq 作为 after 游标拉 durable 历史。
   *
   * ponytail: 抽取公共流程，调用方仅负责先调用 mutation API 这一行业务差异。
   * 草稿会话或未选中会话直接 no-op（草稿没有 turn 概念，不应被调用）。
   */
  async function reloadCurrentSessionAfterMutation(): Promise<void> {
    const id = currentSessionId.value
    if (!id || isDraftId(id)) return
    const rt = runtimes[id]
    if (!rt) return
    const workspaceId = rt.workspaceId
    const ints = getInternals(id)

    // 重新拉 turn 列表 + initFromTurns（内部已 reset 投影器）
    rt.messagesLoading = true
    try {
      const turnList = await apiListTurns(id, workspaceId, null, 50)
      ints.projector.initFromTurns(turnList.turns, id)
      rt.messages = ints.projector.getMessages()
      // 刷新已加载 turns + 下一页游标（懒加载分页基线，与 initializeFromRest 一致）
      ints.allLoadedTurns = turnList.turns
      ints.nextCursor = turnList.nextCursor
      // 同步 turn 总数 + 懒加载骨架（导航栏骨架点数量）
      rt.totalTurns = turnList.totalTurns ?? turnList.turns.length
      syncHasMoreTurns(ints)
      // 计算新的 durable 增量游标：取所有 turn 的最大 lastSeq，无历史时传 null 全量拉取
      const maxSeq = turnList.turns.length > 0
        ? Math.max(...turnList.turns.map((t) => t.lastSeq))
        : 0
      // 拉 durable 历史增量（preserveMessages=true 跳过 reset，initFromTurns 已设置消息）
      await loadDurableHistory(id, workspaceId, maxSeq > 0 ? maxSeq : null, {
        preserveMessages: true
      })
      // 异步补齐 SubagentPart children（不阻塞消息渲染，加载完成后自动刷新）
      loadSubagentChildrenAsync(ints, id, rt)
    } catch (e) {
      rt.messagesLoading = false
      throw e
    }
  }

  /**
   * 异步补齐 SubagentPart children。
   *
   * initFromTurns 构建 SubagentPart 时 children 为空（子 session 事件不在父 jsonl 中）。
   * 本函数不阻塞消息渲染，加载完成后刷新 rt.messages 让 UI 自动更新。
   */
  function loadSubagentChildrenAsync(
    ints: RuntimeInternals,
    sessionId: string,
    rt: SessionRuntime
  ): void {
    void ints.projector
      .loadSubagentChildren(async (childSessionId) => {
        const result = await apiListTurns(childSessionId, rt.workspaceId, null, 50)
        return result.turns
      })
      .then(() => {
        // 仅在仍是当前会话时刷新，避免切换会话后污染旧会话状态
        if (currentSessionId.value === sessionId) {
          rt.messages = ints.projector.getMessages()
          streamingTick.value++
        }
      })
      .catch((e) => {
        // 诊断日志：定位历史 subagent children 加载失败的根因（HTTP 错误/后端 500/路径解析等）
        console.error('[loadSubagentChildrenAsync] 加载子会话 turns 失败', sessionId, e)
      })
  }

  /**
   * 删除指定 turn（仅删对话记录，不回滚文件）。
   *
   * 调用 DELETE /api/session/:id/turn/:turnId，后端物理删除该 turnId 对应的
   * 所有事件行（用户消息 + 助手消息 + 工具调用）并重排 version。
   * 随后按后端权威返回的剩余 turn 数（remainingTurns）决定是否级联删除整个 session：
   * 删除后会话已清空（remainingTurns === 0）时改为删除整个 session 并切到草稿页，
   * 避免残留幽灵 session（事件流空 + 元信息残留）；否则前端重新加载当前会话状态
   * （重置投影器 + 重新订阅 SSE）。
   *
   * @param turnId 要删除的 turn ID
   */
  async function removeTurn(turnId: string): Promise<void> {
    const id = currentSessionId.value
    if (!id || isDraftId(id)) return
    const rt = runtimes[id]
    if (!rt) return
    const result = await apiDeleteTurn(id, turnId, rt.workspaceId)
    if (result.remainingTurns === 0) {
      await removeSession(id)
      createDraft(rt.workspaceId)
      return
    }
    await reloadCurrentSessionAfterMutation()
  }

  /**
   * 回退到指定 turn 之前（时间倒流 + 文件回滚）。
   *
   * 调用 POST /api/session/:id/turn/:turnId/rollback，后端按 turnId 回滚文件快照 +
   * 截断该 turn 及之后所有事件行。随后按后端权威返回的剩余 turn 数（remainingTurns）
   * 决定是否级联删除整个 session：回退后会话已清空（remainingTurns === 0）时改为删除
   * 整个 session 并切到草稿页，并将该轮用户输入预填到草稿输入框，便于改写重发；
   * 否则前端重新加载当前会话状态。
   *
   * @param turnId 要回退到的 turn ID（该 turn 及之后所有 turn 都会被删除）
   */
  async function rollbackToTurn(turnId: string): Promise<void> {
    const id = currentSessionId.value
    if (!id || isDraftId(id)) return
    const rt = runtimes[id]
    if (!rt) return
    // 捕获该 turn 的用户消息文本（remainingTurns === 0 时该 turn 即唯一一轮，
    // 其用户输入就是「最后一条对话」的输入；必须在 removeSession 销毁 runtime 前读取）
    const userMsg = rt.messages.find(
      (m) => m.type === 'user' && m.turnId === turnId
    )
    const result = await apiRollbackToTurn(id, turnId, rt.workspaceId)
    if (result.remainingTurns === 0) {
      await removeSession(id)
      createDraft(rt.workspaceId)
      // 预填到草稿页输入框（仅回退路径，仅文本）：InputBar 在 nextTick 的
      // restoreFromStore 中读取 draftInput，同步赋值即可被恢复
      if (userMsg && userMsg.type === 'user') {
        draftInput.value = userMsg.text
      }
      return
    }
    await reloadCurrentSessionAfterMutation()
  }

  // ============ 全局 SSE 订阅（1 条全局连接） ============

  /**
   * 事件帧级批量调度：SSE 突发（同一短窗口几十个 onmessage）时，把事件先入队、
   * 按固定间隔合并成一次 flush，避免每个事件都触发一次 Vue 同步重渲染把主线程打满。
   *
   * 机制：每个 SSE onmessage 是独立任务，handleEvent 里 streamingTick++ 会同步触发一次
   * render flush。突发 N 个事件 = N 次重渲染。本队列用尾随节流把 flush 合并到 ~每帧一次，
   * 帧内所有事件在同一次 flush（同一任务）里顺序 apply → Vue 只渲染一次，且 flush 结束后
   * 主线程回到事件循环，能执行用户点击/滚动。
   *
   * 用 setTimeout 而非 requestAnimationFrame：桌面窗口后台化时 rAF 会停摆，setTimeout
   * 即便被节流也仍会触发，保证事件不被永久卡住。间隔取一帧（16ms），突发合并与实时性平衡。
   */
  const SSE_BATCH_INTERVAL_MS = 16
  /** 待批量处理的事件队列（FIFO，顺序保证） */
  let pendingEvents: EventEnvelope[] = []
  /** flush 定时器句柄（null 表示当前无挂起的 flush） */
  let sseFlushTimer: ReturnType<typeof setTimeout> | null = null

  /** 入队一个 SSE 事件；若尚无挂起 flush 则调度一次（尾随节流） */
  function enqueueSseEvent(envelope: EventEnvelope): void {
    pendingEvents.push(envelope)
    if (sseFlushTimer) return
    sseFlushTimer = setTimeout(flushSseEvents, SSE_BATCH_INTERVAL_MS)
  }

  /** 批量 flush：把队列里所有事件按到达顺序路由并处理（同一次 flush 内 Vue 只渲染一次） */
  function flushSseEvents(): void {
    sseFlushTimer = null
    if (pendingEvents.length === 0) return
    const batch = pendingEvents
    pendingEvents = []
    for (const envelope of batch) {
      routeAndHandleEvent(envelope)
    }
  }

  /**
   * 事件路由 + 处理：按 (workspaceId, sessionId) 路由到对应 session 的 handleEvent。
   * subagent 子 session 事件路由到父 session；其余按 data.sessionId 路由。
   * 抽出为独立函数，供批量 flush 顺序调用（路由在 flush 时执行，反映已 apply 的投影状态）。
   */
  function routeAndHandleEvent(envelope: EventEnvelope): void {
    const dataSid = (envelope.data as { sessionId?: string }).sessionId
    if (!dataSid) {
      console.warn('[ensureGlobalSse] envelope 缺少 sessionId 字段 | type=', envelope.type)
      return
    }
    const parentInfo = (envelope.data as { parentInfo?: { parentSessionId: string } }).parentInfo
    let routeSid = dataSid
    if (parentInfo) {
      routeSid = parentInfo.parentSessionId
    } else {
      // ponytail: 遍历各 runtime 检查 dataSid 是否为已知 subagent session。
      // 天花板：O(n) 扫描所有 runtime（n=活跃 session 数，通常 1-2 个），可接受。
      for (const [sid, ints] of internals) {
        if (ints.projector.hasSubagent(dataSid)) {
          routeSid = sid
          break
        }
      }
    }
    handleEvent(routeSid, envelope)
  }

  /**
   * 已触发"外部新 session 发现"、尚未完成的 session 集合（幂等去重，避免该 session 的
   * 每个事件都重复触发初始化 + loadSessions，也防止并发初始化竞争）。
   */
  const discoveringSessions = new Set<string>()

  /**
   * 判断事件是否属于"外部创建、前端从未见过的新主 session"。
   *
   * 判定条件：
   * - 事件本身属于该 session（data.sessionId === id），排除 subagent 转发到父 session 的事件；
   * - 该 id 不在已知会话列表（sessions + archivedSessions）——即前端从未加载过。
   *
   * 与 LRU 淘汰的区别：LRU 淘汰的 session 仍留在 sessions 列表里（只是 runtime 被释放），
   * 切回时由 selectSession 重建即可，不需要在此拉活；只有列表里都不存在的 session
   * （例如飞书通道在后端创建的新会话）才需要"发现"。
   */
  function isExternalSessionEvent(id: string, envelope: EventEnvelope): boolean {
    const dataSid = (envelope.data as { sessionId?: string }).sessionId
    if (dataSid !== id) return false
    const known = sessions.value.some((s) => s.id === id)
      || archivedSessions.value.some((s) => s.id === id)
    return !known
  }

  /**
   * 发现外部创建的新主 session：创建 runtime + 暂存当前事件入 pendingEvents buffer +
   * 触发初始化；初始化完成后刷新会话列表，让 Sidebar 显示该会话、消息内容正常投影。
   *
   * runtime 创建后 rt.session 仍为 null，后续事件会走 handleEvent 的 `!rt.session` 分支
   * 自动入 buffer，由 ensureRuntimeInitialized 的 initPromise 去重并统一 apply。
   * 当前事件在 buffer 里等初始化完成后由 flushPendingEvents apply（projector 按 id 去重安全）。
   */
  function discoverExternalSession(id: string, envelope: EventEnvelope): void {
    if (discoveringSessions.has(id)) return
    discoveringSessions.add(id)
    let wsId: string
    try {
      wsId = resolveWorkspaceIdFromEnvelope(envelope, id)
    }
    catch (e) {
      // workspaceId 解析失败（后端契约保证不应发生），放弃发现，避免后续事件反复触发
      console.warn('[discoverExternalSession] 无法解析 workspaceId | id=', id, '| err=', e)
      discoveringSessions.delete(id)
      return
    }
    // 创建 runtime + internals（getOrCreateRuntime 内部完成），并暂存当前事件
    getOrCreateRuntime(id, wsId, false)
    internals.get(id)?.pendingEvents.push(envelope)
    void ensureRuntimeInitialized(id, wsId)
      .then(() => loadSessions())
      .catch(() => {})
      .finally(() => discoveringSessions.delete(id))
  }

  /**
   * 确保全局 SSE 已订阅（幂等）。
   *
   * 全局 SSE 架构：1 条全局 SSE 连接承载所有 workspace、所有 session 的 durable + live 事件，
   * 按 (envelope.workspaceId, envelope.data.sessionId) 路由到对应 session 的 handleEvent。
   * 应用启动即订阅，切换 session/workspace 不断开 SSE。
   *
   * SSE 断线重连由 sse-client 自动处理（指数退避，最多 5 次）。
   * 重连后对当前 session 补一次 HTTP 拉取（seq 不用于续传）。
   *
   * @param callbacks 可选回调：onOpen（连接建立）、onSubscribeError（首次连接失败）
   */
  function ensureGlobalSse(
    callbacks?: {
      onOpen?: () => void
      onSubscribeError?: (err: unknown) => void
    }
  ): void {
    // 已订阅全局 SSE：no-op（幂等）
    if (globalSseSubscription) {
      callbacks?.onOpen?.()
      return
    }
    const sub = subscribeGlobalEvents({
      onOpen: () => {
        sseConnectionStatus.value = 'connected'
        // 全局 SSE 架构：onOpen 仅在首次连接或断线重连时触发
        // PermissionAsked 等 live 事件保证在 session 初始化后才推送，无需在 onOpen 拉 pending
        // 真断线重连的 durable 补齐由健康检查 watch（disconnected->connected）触发 loadDurableHistory
        callbacks?.onOpen?.()
      },
      // 帧级批量调度：SSE 突发（短窗口内几十上百个 onmessage）时先入队，
      // 每个 16ms flush 把队列内事件按到达顺序统一处理，避免逐事件同步重建消息数组占满主线程。
      // 路由在 flush 时执行（routeAndHandleEvent），反映已 apply 的最新投影状态。
      onEvent: (envelope) => {
        enqueueSseEvent(envelope)
      },
      onError: (err) => {
        console.error('[ensureGlobalSse] onError | err=', err)
        const isFatal = (err as { fatal?: boolean })?.fatal === true
        sseConnectionStatus.value = isFatal ? 'disconnected' : 'reconnecting'
        if (isFatal) {
          // 彻底失败（超过最大重连次数）：清理订阅句柄，允许下次 ensureGlobalSse 重建连接
          // ponytail: 旧实现通过 onFirstError 在首次失败时清理，改为统一重连后，
          // 清理时机后移到 fatal——只有真正放弃重连才释放句柄。
          globalSseSubscription = null
          // 所有 streaming 会话转为 error 状态
          for (const rt of Object.values(runtimes)) {
            if (rt.streamStatus === 'streaming') {
              rt.streamStatus = 'error'
            }
            rt.messagesLoading = false
          }
          callbacks?.onSubscribeError?.(err)
        }
      }
    })
    globalSseSubscription = sub
  }

  /**
   * 拉取指定 session 的 durable 历史事件并投影到投影器（与全局 SSE 互补：HTTP 快照对齐 cutoff）。
   *
   * 调用时机：
   *   - 首次访问 session：afterSeq=null（全量拉取），配合 listTurns 初始化投影器
   *   - 切回 session：afterSeq=lastDurableSeq（增量拉取），兜底 SSE 真断过的场景（正常情况下增量=0）
   *
   * 拉取后更新 lastDurableSeq（用于下次切回的 after 游标）。
   * 投影器按事件 id 去重，重复 apply 安全。
   *
   * @param id 会话 ID
   * @param workspaceId 工作区 ID
   * @param afterSeq 游标 seq。null 表示全量拉取，>0 表示增量拉取
   * @param options 可选选项：preserveMessages（跳过 reset，保留投影器现有消息）
   */
  async function loadDurableHistory(
    id: string,
    workspaceId: string,
    afterSeq: number | null,
    options?: {
      preserveMessages?: boolean
    }
  ): Promise<void> {
    const ints = getInternals(id)
    // 全新拉取（afterSeq=null）时重置投影器和消息列表
    // preserveMessages=true 时跳过 reset（草稿迁移场景保留乐观消息）
    if (afterSeq === null && !options?.preserveMessages) {
      ints.projector.reset()
      const rt = runtimes[id]
      if (rt) {
        rt.messages = []
      }
    }
    try {
      const envelopes = await apiFetchSessionEvents(id, workspaceId, afterSeq)
      // 投影器 apply 所有 durable 事件
      for (const envelope of envelopes) {
        ints.projector.apply(envelope)
        // 更新 lastDurableSeq（取最大 seq）
        if (envelope.seq != null) {
          const seq = envelope.seq
          if (ints.lastDurableSeq == null || seq > ints.lastDurableSeq) {
            ints.lastDurableSeq = seq
          }
        }
      }
      // 更新消息列表
      const rt = runtimes[id]
      if (rt) {
        rt.messages = ints.projector.getMessages()
        rt.todos = ints.projector.getTodos()
      rt.toolOutputPaths = ints.projector.getToolOutputPaths()
        rt.currentRetrying = ints.projector.getCurrentRetrying()
        rt.messagesLoading = false
      }
      streamingTick.value++
    } catch (e) {
      console.error('[loadDurableHistory] 拉取 durable 历史失败 | id=', id, '| err=', e)
      const rt = runtimes[id]
      if (rt) {
        rt.messagesLoading = false
      }
      throw e
    }
  }

  // ============ 音频历史（独立音频事件流回放） ============

  /**
   * 拉取指定 session 的音频事件历史并重建按 turnId 分组的音频历史。
   *
   * 音频事件（AudioStarted/AudioEnded/AudioFailed）持久化在独立 {@code <sessionId>.audio.jsonl}，
   * 与主对话事件流解耦（见设计文档 七）。打开会话时调用本方法为每个 turn 重建步骤级音频条目，
   * 供 AssistantMessage 上的历史音频播放按钮使用。失败时静默忽略（音频回放是增强能力，不影响主流程）。
   *
   * @param id 会话 ID
   * @param workspaceId 工作区 ID
   */
  async function loadAudioHistory(id: string, workspaceId: string): Promise<void> {
    const rt = runtimes[id]
    if (!rt) return
    try {
      const envelopes = await apiFetchSessionAudioEvents(id, workspaceId, null)
      rt.audioHistory = buildAudioHistory(envelopes)
    } catch (e) {
      console.warn('[loadAudioHistory] 拉取音频事件历史失败 | id=', id, '| err=', e)
    }
  }

  /**
   * 获取指定 turn 的音频历史条目（供 AssistantMessage 播放按钮判断是否有可播放音频）。
   *
   * @param turnId turn ID
   * @returns 该 turn 的 step 级音频条目列表（无音频时为空数组）
   */
  function getAudioHistoryForTurn(turnId: string): AudioHistoryStep[] {
    const id = currentSessionId.value
    if (!id) return []
    const rt = runtimes[id]
    return rt?.audioHistory[turnId] ?? []
  }

  /**
   * 判断指定 turn 的音频是否正在播放（驱动播放按钮的"播放中"态）。
   *
   * 通过对比当前正在发声的 audioId 集合与该 turn 的音频条目实现。
   *
   * @param turnId turn ID
   * @returns true 表示该 turn 有音频流正在播放
   */
  function isTurnAudioPlaying(turnId: string): boolean {
    const id = currentSessionId.value
    if (!id) return false
    const rt = runtimes[id]
    if (!rt) return false
    const steps = rt.audioHistory[turnId] ?? []
    if (steps.length === 0) return false
    const playingSet = new Set(useTtsStore().playingAudioIds)
    return steps.some((s) => playingSet.has(s.audioId))
  }

  /**
   * 播放指定 turn 的历史音频（用户点击消息上的播放按钮触发）。
   *
   * 从音频事件流重建的分段 audioRef 拉取已持久化音频文件字节，按 step 顺序播放：
   * 每个 step（audioId）为一个播放流，step 内多分段 FIFO 顺序播放；step 之间等待上一流播完再播下一个，
   * 避免多 step 音频重叠。受单一播放限制约束（tts store playHistory 内部校验）。
   *
   * @param turnId turn ID
   * @returns 是否成功开始播放（false 表示被单一播放限制阻止或无音频）
   */
  async function playTurnAudio(turnId: string): Promise<boolean> {
    const id = currentSessionId.value
    if (!id) return false
    const rt = runtimes[id]
    if (!rt) return false
    const steps = rt.audioHistory[turnId]
    if (!steps || steps.length === 0) return false

    // 该 turn 正在播放时，点击应打断当前播放而非重复入队叠加
    if (isTurnAudioPlaying(turnId)) {
      useTtsStore().stopAll()
      return false
    }
    // 播放新 turn 前，停掉当前正在播放的任何音频（可能是另一个 turn 的历史回放）
    useTtsStore().stopAll()

    const workspaceId = rt.workspaceId

    let started = false
    for (const step of steps) {
      const segments = step.segments.filter((s) => !!s.audioRef)
      if (segments.length === 0) continue
      const buffers: ArrayBuffer[] = []
      for (const seg of segments) {
        try {
          buffers.push(await apiFetchAudioFileBytes(id, workspaceId, seg.audioRef!))
        } catch (e) {
          console.warn('[playTurnAudio] 拉取音频字节失败，已跳过该分段 | audioRef=', seg.audioRef, '| err=', e)
        }
      }
      if (buffers.length === 0) continue
      // 顺序播放：等待本 step 播放完成后再播下一个，避免多 step 音频重叠
      const ok = await useTtsStore().playHistory(id, id, step.audioId, buffers)
      if (!ok) return started
      started = true
    }
    return started
  }

  // ============ SSE 事件处理 ============

  /**
   * 处理 SSE 事件：投影到消息列表 + 更新流式状态。
   *
   * 历史回放事件（seq 缺失）：仅投影，不改变 streamStatus。
   * 实时事件（seq 存在 或 live delta）：投影 + 更新 streamStatus。
   *
   * streamStatus 状态机：
   *   idle → [sendMessage] → streaming → [StepEnded finish≠tool_calls] → completed
   *                                              → [StepFailed] → error
   *                                              → [SSE error] → error
   */
  function handleEvent(id: string, envelope: EventEnvelope): void {
    const rt = runtimes[id]
    const ints = internals.get(id)
    if (!rt || !ints) {
      // 外部创建的新主 session（如飞书通道受理消息后创建，前端从未打开过）：
      // 事件驱动的"发现"——创建 runtime + 初始化 + 刷新列表，让前端自动出现该会话与内容。
      if (isExternalSessionEvent(id, envelope)) {
        discoverExternalSession(id, envelope)
        return
      }
      // session 被 LRU 淘汰或从未访问：事件静默丢弃（受保护 session 不会被淘汰）。
      // 不触发 ensureRuntimeInitialized，避免单个事件重新拉活已淘汰 session 破坏 LRU。
      // 用户主动切回该 session 时由 selectSession → ensureRuntimeInitialized 从 REST 重建。
      return
    }

    // 惰性初始化：session runtime 已创建但 session 详情尚未加载（rt.session=null）
    // 全局 SSE 架构：后端推送的事件可能早于 selectSession 触发初始化
    if (!rt.session) {
      // 事件入 pendingEvents buffer，等 ensureRuntimeInitialized 完成后批量 apply
      ints.pendingEvents.push(envelope)
      // 触发异步初始化（initPromise 去重，已进行中则 no-op）
      // 失败后 initPromise 置 null 允许下次事件再触发，但 buffer 已被清空，新事件会再次入 buffer
      const wsId = resolveWorkspaceIdFromEnvelope(envelope, id)
      void ensureRuntimeInitialized(id, wsId).catch(() => {
        // 初始化失败已在 ensureRuntimeInitialized 中处理 lastError + streamStatus
        // 此处仅吞掉 reject，避免未处理的 Promise 警告
      })
      return
    }

    // 投影器处理事件
    ints.projector.apply(envelope)

    // 更新消息列表（整体替换，触发响应式）
    rt.messages = ints.projector.getMessages()
    // 同步 todo 列表（TodoWrite 工具的 ToolSuccess.structured 投影结果）
    rt.todos = ints.projector.getTodos()
    // 同步重试状态（StepRetrying 设置、StepEnded/StepFailed/TurnEnded/TurnFailed 清空）
    rt.currentRetrying = ints.projector.getCurrentRetrying()
    streamingTick.value++

    // 标记加载完成
    if (rt.messagesLoading) {
      rt.messagesLoading = false
    }

    // 更新 streamStatus（统一处理实时事件与历史回放事件）
    // 后端已删除 isReplay 标记，历史回放与实时事件无法区分，用 streamStatus 状态机兜底：
    // 仅在 streaming 状态下触发完成/失败通知，防御 SSE 重连后 durable 事件重放导致重复通知。
    // subagent 转发事件（路由到父 session 但 data.sessionId 是子 session，或 data.childSessionId 存在）
    // 已在 projector 内路由到 SubagentPartBuilder，不应触发父 session 的 streamStatus 变化。
    const dataSid = (envelope.data as { sessionId?: string }).sessionId
    const isSubagentForwarded = id !== dataSid
      || !!(envelope.data as { childSessionId?: string }).childSessionId
    if (!isSubagentForwarded) {
      switch (envelope.type) {
      case EventType.STEP_ENDED: {
        const data = envelope.data as StepEndedData
        // 真实 token 用量累加（step→turn→session 三级），按 stepId 去重防 SSE 重连/历史回放重复累加
        const ints = getInternals(id)
        if (!ints.accumulatedStepIds.has(data.stepId)) {
          ints.accumulatedStepIds.add(data.stepId)
          accumulateStepUsage(rt, data)
        }
        // finish='tool_calls' 表示还有后续 step（工具调用后继续推理），保持 streaming
        if (data.finish !== 'tool_calls') {
          // 仅在 streaming 状态下触发完成（防御历史回放重复通知）
          if (rt.streamStatus === 'streaming') {
            rt.streamStatus = 'completed'
            notifyComplete('会话已完成', '')
          }
        }
        break
      }
      case EventType.STEP_FAILED: {
        const data = envelope.data as StepFailedData
        // 仅在 streaming 状态下触发失败（防御历史回放重复通知）
        if (rt.streamStatus === 'streaming') {
          rt.streamStatus = 'error'
          rt.lastError = data.error.message
          // 记录最近一次失败的用户输入（用于"重试"按钮回填输入框）
          // 从 messages 末尾倒序找到最后一条 UserMessage 的 content
          rt.lastFailedPrompt = findLastUserPrompt(rt.messages)
          notifyComplete('会话出错', data.error.message, true)
        }
        break
      }
      case EventType.STEP_RETRYING: {
        // LLM 流式响应失败，advisor 自动重试前推送本事件。
        // 防御性恢复 streaming 状态：SessionEventStreamAdvisor.doOnError 已对可重试错误跳过 StepFailed，
        // 但若上游已通过其他路径把 streamStatus 切到 error（如断线重连场景），此处将其改回 streaming。
        // currentRetrying 状态已由 projector 同步到 rt.currentRetrying，UI 据此显示"正在重试"提示。
        if (rt.streamStatus !== 'streaming') {
          rt.streamStatus = 'streaming'
        }
        // 清掉历史 lastError（重试中不应显示旧错误）
        if (rt.lastError) {
          rt.lastError = null
        }
        break
      }
      case EventType.CONTEXT_UPDATED: {
        // 更新上下文快照，供 ContextPanel 进度条实时显示 token 占比
        // live-only 事件，不持久化，无历史回放；每轮 doBeforeStream 推送一次
        const data = envelope.data as ContextUpdatedData
        rt.contextSnapshot = data.snapshot
        // 后端推送变化量（ContextChangedSignal 已删除，职责并入本事件）：
        // 携带 changedSections 时按模块增量拉取详情，缺省表示仅统计变化、无需刷新。
        // 顺序一致性：refreshContextInfo 内部 refreshSeqs 只应用最新请求的响应，SSE 事件本身有序，
        // 故无论拉取响应乱序与否，最终 contextInfo 与后端最新状态一致。
        if (data.changedSections && data.changedSections.length > 0) {
          void refreshContextInfo(id, rt.workspaceId, data.changedSections)
        }
        break
      }
      case EventType.CONTEXT_CHANGED_SIGNAL: {
        // 上下文变更信号（live-only）：后端在 ChatContext 分区结构变化时推送，
        // 携带 changedSections 标识本次变化的分区（SYSTEM/MESSAGES/TOOLS）。
        // 前端按 changedSections 拉取对应模块（防抖合并 100ms 内多个信号），
        // 响应合并到 contextInfo（非 null 字段替换旧值，null 字段保留旧值）。
        const data = envelope.data as ContextChangedSignalData
        void refreshContextInfo(id, rt.workspaceId, data.changedSections)
        break
      }
      case EventType.USER_QUESTION_ASKED: {
        // AskUserQuestion 工具向用户发起询问（live-only）
        // 入队到 useUserQuestion，UserQuestionDialog 弹窗展示
        const data = envelope.data as UserQuestionAskedData
        useUserQuestion().enqueueAsk(data)
        break
      }
      case EventType.PERMISSION_ASKED: {
        // 权限询问（live-only）：PlanEnter/PlanExit/Ask 权限决策触发
        // 入队到 usePermission，PermissionDialog 弹窗展示
        const data = envelope.data as PermissionAskedData
        usePermission().enqueueAsk(data)
        break
      }
      case EventType.ASK_TIMED_OUT: {
        // 询问超时（live-only）：AskUserQuestion / 权限询问共用，前端按 askId 关闭对应弹框。
        // 两个队列都查（askId 全局唯一，无副作用），不调 resolve（后端 askId 已移除）。
        const data = envelope.data as AskTimedOutData
        useUserQuestion().dismissTimedOut(data.askId)
        usePermission().dismissTimedOut(data.askId)
        break
      }
      case EventType.MEMORY_RECALLED: {
        // 记忆召回可见性（live-only）：turn 启动记忆两级召回后推送。
        // 记录注入记忆条数，供消息区展示「已召回 N 条记忆」轻量提示。
        const data = envelope.data as MemoryRecalledData
        rt.lastMemoryRecall = { count: data.recalledCount, timestamp: Date.parse(data.timestamp) }
        break
      }
      case EventType.WORKFLOW_STARTED: {
        // 工作流启动（live-only）：后台 run 开始。初始化进度条目。
        const data = envelope.data as WorkflowStartedData
        rt.workflowRuns[data.runId] = {
          runId: data.runId,
          workflowName: data.workflowName,
          status: 'running',
          phases: [],
          currentPhase: null,
          agents: [],
          error: null,
          startedAt: Date.parse(data.timestamp),
          updatedAt: Date.now()
        }
        break
      }
      case EventType.WORKFLOW_PHASE_CHANGED: {
        // 工作流阶段切换（live-only）：phase started/done。
        const data = envelope.data as WorkflowPhaseChangedData
        const run = ensureWorkflowRun(rt, data.runId)
        const idx = run.phases.findIndex((p) => p.title === data.phase)
        if (idx >= 0) {
          run.phases[idx].done = data.done
        } else {
          run.phases.push({ title: data.phase, done: data.done })
        }
        run.currentPhase = data.done ? null : data.phase
        run.updatedAt = Date.now()
        break
      }
      case EventType.WORKFLOW_AGENT_PROGRESS: {
        // 工作流子代理进度（live-only）：agent started/done/progress。
        const data = envelope.data as WorkflowAgentProgressData
        const run = ensureWorkflowRun(rt, data.runId)
        const agent = run.agents.find((a) => a.agentId === data.agentId)
        if (agent) {
          agent.status = data.status as 'running' | 'done'
          agent.resultKind = data.resultKind as 'ok' | 'skipped' | 'dead' | null
          agent.tokenCount = data.tokenCount
          agent.toolCount = data.toolCount
        } else {
          run.agents.push({
            agentId: data.agentId,
            label: data.label,
            phase: data.phase,
            status: data.status as 'running' | 'done',
            resultKind: data.resultKind as 'ok' | 'skipped' | 'dead' | null,
            tokenCount: data.tokenCount,
            toolCount: data.toolCount
          })
        }
        run.updatedAt = Date.now()
        break
      }
      case EventType.WORKFLOW_ENDED: {
        // 工作流终结（live-only）：completed/failed/killed。收尾 + 通知。
        const data = envelope.data as WorkflowEndedData
        const run = ensureWorkflowRun(rt, data.runId)
        run.status = data.status as WorkflowRunProgress['status']
        run.returnValue = data.returnValue
        run.error = data.error
        run.updatedAt = Date.now()
        const statusText = data.status === 'completed' ? '完成'
          : data.status === 'failed' ? '失败' : '已停止'
        notifyComplete(`工作流${statusText}`, data.error ?? '', data.status === 'failed')
        break
      }
      case EventType.COMPACTION_FAILED: {
        // 压缩失败：手动压缩后端吞掉异常返回 200，自动压缩在 turn 内捕获，前端均通过 SSE 事件感知。
        // 按 error.code 区分提示文案（COMPACT_SKIPPED / COMPACT_FAILED），闭合 CompactionStarted 语义。
        const data = envelope.data as CompactionFailedData
        const isSkipped = data.error.code === 'app_compact_skipped'
        notifyComplete(isSkipped ? '压缩已跳过' : '压缩失败', data.error.message, true)
        break
      }
      case EventType.SESSION_TITLE_UPDATED: {
        // 会话标题更新（durable）：后端 TitleGenerator 首条 prompt 后异步生成并推送。
        // 更新会话列表中对应 session 的 title + 当前 runtime 的 session 元信息，
        // 触发侧边栏/列表/标题栏实时刷新。session 级元数据事件，不进 SessionProjector。
        const data = envelope.data as SessionTitleUpdatedData
        const idx = sessions.value.findIndex(s => s.id === data.sessionId)
        if (idx >= 0) {
          sessions.value[idx] = { ...sessions.value[idx], title: data.title }
        }
        if (rt.session) {
          rt.session = { ...rt.session, title: data.title }
        }
        break
      }
      case EventType.AUDIO_STARTED: {
        // TTS 音频流开始（音频流 durable + SSE）：转发到 tts store 创建播放器准备接收 delta
        const data = envelope.data as AudioStartedData
        console.log('[DBG-TTS] handleEvent 收到 AUDIO_STARTED | sessionId=', data.sessionId, '| audioId=', data.audioId, '| segmentId=', data.segmentId, '| text=', data.text)
        useTtsStore().onAudioStarted(data.sessionId, data.audioId, data.segmentId, data.format)
        updateAudioHistoryLive(rt.audioHistory, EventType.AUDIO_STARTED, data)
        break
      }
      case EventType.AUDIO_DELTA: {
        // TTS 音频流增量（live SSE）：audioChunk 为后端 byte[] 序列化的 base64 字符串，转发到 tts store 解码入队
        const data = envelope.data as AudioDeltaData
        console.log('[DBG-TTS] handleEvent 收到 AUDIO_DELTA | sessionId=', data.sessionId, '| audioId=', data.audioId, '| segmentId=', data.segmentId, '| chunkLen=', data.audioChunk?.length, '| head=', data.audioChunk?.slice(0, 30))
        void useTtsStore().onAudioDelta(data.sessionId, data.audioId, data.segmentId, data.audioChunk)
        break
      }
      case EventType.AUDIO_ENDED: {
        // TTS 音频流结束（音频流 durable + SSE）：转发到 tts store 标记播放完成
        const data = envelope.data as AudioEndedData
        console.log('[DBG-TTS] handleEvent 收到 AUDIO_ENDED | sessionId=', data.sessionId, '| audioId=', data.audioId, '| segmentId=', data.segmentId)
        useTtsStore().onAudioEnded(data.sessionId, data.audioId, data.segmentId)
        updateAudioHistoryLive(rt.audioHistory, EventType.AUDIO_ENDED, data)
        break
      }
      case EventType.AUDIO_FAILED: {
        // TTS 音频流失败（音频流 durable + SSE）：转发到 tts store 停止播放并清理
        const data = envelope.data as AudioFailedData
        console.log('[DBG-TTS] handleEvent 收到 AUDIO_FAILED | sessionId=', data.sessionId, '| audioId=', data.audioId, '| segmentId=', data.segmentId)
        useTtsStore().onAudioFailed(data.sessionId, data.audioId, data.segmentId)
        updateAudioHistoryLive(rt.audioHistory, EventType.AUDIO_FAILED, data)
        break
      }
      default:
        break
    }
    }
  }

  // ============ 发送消息（prompt admit 模式） ============

  /**
   * 发送消息：草稿先创建后端会话 → 异步订阅 SSE → admitPrompt → 事件通过 SSE 推送。
   *
   * prompt admit 模式流程（并行优化版）：
   *   1. 如果当前是草稿，先调用后端 createSession 创建会话
   *   2. 异步订阅 SSE（after=-1，从全量事件重建）——不阻塞等待 onOpen
   *   3. 立即 POST /api/session/:id/prompt 同步返回 Admitted（messageId）
   *   4. 后端异步触发 chatStream，事件通过 SSE 推送
   *   5. 前端 handleEvent 处理事件，投影器实时更新消息列表
   *
   * 并行化原理：
   *   - admitPrompt 不等 SSE 握手，因为后端 Sinks.many().multicast().onBackpressureBuffer()
   *     在无订阅者时会 buffer 事件，SSE 订阅后补发。durable 事件通过 loadEventsAfter 补齐。
   *   - SSE 连接失败通过 onError(fatal=true) 异步设置错误状态，不阻塞 admitPrompt。
   *
   * streamStatus 状态转换：
   *   sendMessage 调用时设为 'streaming'
   *   StepEnded(finish≠tool_calls) 时设为 'completed'
   *   StepFailed 时设为 'error'
   */
  async function sendMessage(
    content: string,
    parts?: import('@renderer/types/api').MessagePart[],
    attachments?: import('@renderer/api/session').AttachmentRef[],
    inputMode?: 'text' | 'voice'
  ): Promise<void> {
    if (!currentSessionId.value) {
      return
    }

    let sessionId = currentSessionId.value
    const rt = runtimes[sessionId]
    if (!rt) {
      console.warn('[sendMessage] runtime 不存在 | sessionId=', sessionId)
      return
    }
    // 统一中断再发送：语音/打字场景均靠此入口保证 admit 在 interrupt 之后到达后端，
    // 避免 admit 与 interrupt 并行飞行撞 app_session_busy。后端 interrupt 返回时 releaseBusy 已无条件执行，
    // 此处 await 完成后 admit 的 tryAcquireBusy 必成功。interruptCurrent 内置 guard 幂等，非 streaming 时直接返回。
    if (rt.streamStatus === 'streaming') {
      await interruptCurrent()
    }

    // 乐观消息临时ID：发送失败时用于回滚，SSE Prompted 事件到达时投影器自动去重替换为真实ID
    let optimisticId: string | null = null
    // 标记本次是否从草稿创建了新 session，admitPrompt 失败时用于判断是否补偿删除空 session
    let justCreated = false
    // 图片附件 → 乐观消息的 media（type 固定 image_url，与后端 MediaRef 对齐）
    // url 投递：url 为公网直链；base64 投递：url 为 data URL + base64Data 携带原始编码
    const optimisticMedia: MediaRef[] =
      attachments?.map((a) => ({
        type: a.type,
        url: a.url,
        ...(a.base64Data ? { base64Data: a.base64Data } : {})
      })) ?? []

    /** 回滚乐观消息（在当前生效的投影器上删除，并刷新 messages 触发响应式） */
    function rollbackOptimistic(): void {
      if (!optimisticId) return
      const ints = internals.get(sessionId)
      const curRt = runtimes[sessionId]
      if (ints && curRt) {
        ints.projector.removeOptimisticUserMessage(optimisticId)
        curRt.messages = ints.projector.getMessages()
      }
      optimisticId = null
    }

    // 如果是草稿，先持久化到后端
    if (rt.isDraft) {
      // 乐观更新：先在草稿投影器插入用户消息，UI 立即从欢迎屏切换到聊天布局
      const draftInts = internals.get(sessionId)
      if (draftInts) {
        optimisticId = draftInts.projector.insertOptimisticUserMessage(content, optimisticMedia)
        rt.messages = draftInts.projector.getMessages()
      }
      try {
        // createSession 传 workspaceId + permissionMode + 可选 provider/model + ttsEnabled（草稿态前端预选同步后端 session.meta，
        // 缺失时后端回落 defaultModel；标题默认"新会话"，首条 prompt 后异步生成写回 meta）
        // ttsEnabled 取 draftTtsEnabled：草稿语音模式激活时 toggleVoice 已把它置 true，此处透传，
        // 保证首条 AI 回复就有语音（避免 createSession 后 draft 态 TTS 丢失）
        const initialMode = draftPermissionMode.value
        const initialModel = draftModel.value
        const sessionInfo = await apiCreateSession({
          workspaceId: rt.workspaceId,
          permissionMode: initialMode,
          provider: initialModel?.provider ?? null,
          model: initialModel?.model ?? null,
          ttsEnabled: draftTtsEnabled.value,
          toolMode: draftToolMode.value
        })
        // 迁移到真实 id
        sessionId = sessionInfo.id
        const oldId = currentSessionId.value
        const newRt = getOrCreateRuntime(sessionId, sessionInfo.workspaceId, false)
        newRt.session = sessionInfo
        newRt.streamStatus = rt.streamStatus
        newRt.lastError = rt.lastError
        // 异步加载 Agent 列表缓存
        ensureAgentsLoaded(sessionInfo.workspaceId)
        // 迁移内部簿记（保留投影器状态，含乐观消息）
        const oldInts = internals.get(oldId)
        if (oldInts) {
          internals.set(sessionId, oldInts)
          internals.delete(oldId)
        }
        // 刷新新 runtime 的 messages（让乐观消息在 currentSessionId 切换后立即可见，避免闪空）
        if (oldInts) {
          newRt.messages = oldInts.projector.getMessages()
        }
        // 添加到会话列表
        sessions.value = [sessionInfo, ...sessions.value.filter((s) => s.id !== sessionInfo.id)]
        // 增量更新 workspace 摘要中的 session 计数（避免全量重拉 summaries）
        useWorkspaceStore().incrementSessionCount(sessionInfo.workspaceId)
        // 删除旧草稿运行时
        delete runtimes[oldId]
        // 更新当前会话 id
        currentSessionId.value = sessionId
        persistCurrentSessionId(sessionId)
        justCreated = true
        // 草稿迁移未走 selectSession，需主动拉取 contextInfo 建立基线（否则"其他"tab 一直"加载中"）
        void refreshContextInfo(sessionId, sessionInfo.workspaceId)

        // 确保全局 SSE 已订阅（幂等，不阻塞等待 onOpen）
        // 全局 SSE 是共享连接，乐观消息已在投影器中保留。
        // 后端 Sinks.many().multicast().onBackpressureBuffer() 会 buffer 事件，SSE 订阅后补发。
        ensureGlobalSse({
          onSubscribeError: (err) => {
            console.error('[sendMessage] 草稿 SSE 首次连接失败（异步）', err)
            const sseRt = runtimes[sessionId]
            if (sseRt) {
              sseRt.streamStatus = 'error'
              sseRt.lastError = err instanceof Error ? err.message : String(err)
            }
          }
        })
      } catch (e) {
        console.error('[sendMessage] 草稿迁移失败', e)
        rollbackOptimistic()
        const errRt = runtimes[sessionId] ?? rt
        errRt.streamStatus = 'error'
        errRt.lastError = e instanceof Error ? e.message : String(e)
        return
      }
    } else {
      // 非草稿会话：确保全局 SSE 已订阅（幂等，已订阅则 no-op）
      // 全局 SSE 是共享连接，投影器现有消息不会被清空。
      ensureGlobalSse({
        onSubscribeError: (err) => {
          console.error('[sendMessage] 非草稿 SSE 首次连接失败（异步）', err)
          rt.streamStatus = 'error'
          rt.lastError = err instanceof Error ? err.message : String(err)
        }
      })
      // 乐观更新：插入用户消息
      const readyInts = internals.get(sessionId)
      if (readyInts) {
        optimisticId = readyInts.projector.insertOptimisticUserMessage(content, optimisticMedia)
        rt.messages = readyInts.projector.getMessages()
      }
    }

    const targetRt = runtimes[sessionId]
    if (!targetRt) return

    // 设置流式状态
    targetRt.streamStatus = 'streaming'
    targetRt.lastError = null
    targetRt.lastFailedPrompt = null

    // 构造 prompt admit 请求（不等 SSE 握手，后端 sink buffer 保证事件不丢）
    // 模型是 session 属性，不走 per-turn prompt 覆盖：由 switchModel 修改 session meta
    // workspaceId 由后端以 session 归属自行确定，前端不再传
    try {
      await apiAdmitPrompt(sessionId, {
        prompt: content,
        // 结构化 parts（text/skill/command），非空时后端优先按 parts 解析
        parts: parts && parts.length > 0 ? parts : null,
        // 图片附件 URL 列表（已上传成功的公网直链），后端转为 MediaRef 传给 LLM
        attachments: attachments && attachments.length > 0 ? attachments : null,
        // 输入来源（语音转写时后端注入语音上下文包装），省略时后端默认 text
        inputMode
      })
      // 事件通过 SSE 推送，handleEvent 处理
    } catch (e) {
      rollbackOptimistic()
      // 沙箱不可用：弹模态框提示，不显示 banner（消息未发送到后端）
      if (e instanceof ApiError && e.errorCode === 'app_sandbox_unavailable') {
        showSandboxError(e.message)
        // 刚创建的 session 因沙箱失败未产生任何 turn，补偿删除避免空壳残留（后端 listSessions 惰性清理兜底）
        if (justCreated) {
          const wsId = targetRt.workspaceId
          try {
            await removeSession(sessionId)
          } catch (cleanupErr) {
            console.error('[sendMessage] 补偿删除空 session 失败，由后端惰性清理兜底', cleanupErr)
          }
          createDraft(wsId)
        }
        return
      }
      targetRt.streamStatus = 'error'
      targetRt.lastError = e instanceof Error ? e.message : String(e)
    }
  }

  // ============ 流控制 ============

  /**
   * 中断当前 turn（调用后端 interrupt 接口）。
   *
   * 后端 interrupt 清除 busy 标记，允许接受新 prompt。
   * ponytail: interrupt 会取消后端正在执行的 LLM 流调用并级联停止工具执行（含 bash 子进程），
   * 这里异步通知即可，前端先本地标记 completed 保证 UI 即时响应。
   *
   * 立即停止 TTS 播放并标记 completed，再异步通知后端：
   *   - 语音模式下 onInterrupt 以 fire-and-forget 调用本函数，随后 onSubmit 调用 sendMessage 开启新 turn。
   *     若 stopAll()/streamStatus 放在 await apiInterruptPrompt 之后，fire-and-forget 调用可能在新 turn
   *     streaming 期间才完成，stopAll() 会清掉新 turn 的音频流、streamStatus='completed' 会覆盖 'streaming'。
   *   - 前置 guard（streamStatus !== 'streaming' -> return）防止延迟完成的 fire-and-forget 调用干扰新 turn。
   */
  async function interruptCurrent(): Promise<void> {
    const id = currentSessionId.value
    if (!id) return
    if (isDraftId(id)) return

    const rt = runtimes[id]
    if (!rt) return

    // guard：已不在 streaming（可能被前一次 fire-and-forget 调用已处理，或新 turn 已开始），跳过
    if (rt.streamStatus !== 'streaming') return

    // 立即停止 TTS 播放并标记完成，不等后端响应
    // 这样 sendMessage 能立即检测到非 streaming 状态并继续发送新消息
    useTtsStore().stopAll()
    rt.streamStatus = 'completed'
    notifyComplete('已中断', '会话已中断')

    try {
      await apiInterruptPrompt(id)
    } catch {
      // 忽略中断失败（后端可能已经完成）
    }
  }

  // ============ 错误恢复 ============

  /**
   * 清除当前会话的最近错误状态（关闭 banner）。
   * 不影响已 finalize 的 AssistantMessage（含 error 字段的那条）。
   */
  function clearLastError(): void {
    const id = currentSessionId.value
    if (!id) return
    const rt = runtimes[id]
    if (!rt) return
    rt.lastError = null
    rt.lastFailedPrompt = null
  }

  /**
   * 设置草稿态工具管理模式（仅草稿态可用）。
   *
   * 工具模式创建后不可变、无后端切换 API，故仅支持草稿态前端预选：发送首条消息创建会话时
   * 透传为初始 toolMode。已有会话（非草稿）直接忽略，前端只读展示 session.toolMode。
   *
   * @param mode 目标工具模式；传 null 表示复位为"沿用全局默认"（创建时后端回落 hiddenTools.mode）
   */
  function setToolMode(mode: ToolMode | null): void {
    const id = currentSessionId.value
    if (!id || isDraftId(id)) {
      draftToolMode.value = mode
      return
    }
    console.warn('[setToolMode] 已有会话工具模式创建后不可变，忽略设置', { sessionId: id, mode })
  }

  /**
   * 切换工具管理模式（与 switchPermissionMode 对称的草稿/session 分流模式）。
   *
   * - 草稿态：仅更新前端 draftToolMode（内存），发送首条消息创建会话时透传为初始 toolMode。
   * - 已有会话：调用后端 PUT /api/session/:id/tool-mode 持久化到 session.meta，并更新本地 session 缓存。
   *
   * 切换会使搜索模式已装载的动态工具名单清空、原工具 k-v 缓存失效，下一 turn 按新模式重装——
   * 调用方（InputBar）应经二次确认后再调用，并把该后果明确告知用户。
   *
   * @param mode 新的工具管理模式
   */
  async function switchToolMode(mode: ToolMode): Promise<void> {
    const id = currentSessionId.value
    if (!id) {
      console.warn('[switchToolMode] 无当前 session，忽略切换请求', { mode })
      return
    }

    // 草稿态：仅更新前端内存
    if (isDraftId(id)) {
      const before = draftToolMode.value
      draftToolMode.value = mode
      console.log('[switchToolMode] 草稿态切换工具模式（不发后端命令）', {
        sessionId: id,
        before,
        after: mode,
        reason: '草稿会话在后端无 Session 实体，待 createSession 时作为初始 toolMode 透传'
      })
      return
    }

    // 已有会话：调后端 API 持久化（清空动态工具缓存，下一 turn 按新模式重装）
    const rt = runtimes[id]
    if (!rt) {
      console.warn('[switchToolMode] 已有会话但 runtime 缺失，忽略切换请求', { sessionId: id, mode })
      return
    }
    const before = rt.session?.toolMode
    console.log('[switchToolMode] 已有会话切换工具模式，准备调用后端 API', {
      sessionId: id,
      workspaceId: rt.workspaceId,
      before,
      after: mode,
      endpoint: `PUT /api/session/${id}/tool-mode?workspaceId=${rt.workspaceId}`
    })
    try {
      const updated = await apiSwitchToolMode(id, rt.workspaceId, mode)
      rt.session = updated
      // 同步 sessions 列表中的对应项
      sessions.value = sessions.value.map((s) => (s.id === id ? updated : s))
      console.log('[switchToolMode] 后端 API 返回成功，本地 session 缓存已更新', {
        sessionId: id,
        toolMode: updated.toolMode
      })
    } catch (e) {
      console.error('[switchToolMode] 切换工具模式失败', { sessionId: id, mode, error: e })
      throw e
    }
  }

  /**
   * 切换权限模式。
   *
   * - 草稿态：仅更新前端 draftPermissionMode（内存），发送首条消息创建会话时同步后端。
   * - 已有会话：调用后端 PUT /permission-mode 持久化到 session.json，并更新本地 session 缓存。
   *
   * @param mode 新的权限模式
   */
  async function switchPermissionMode(mode: PermissionMode): Promise<void> {
    const id = currentSessionId.value
    if (!id) {
      console.warn('[switchPermissionMode] 无当前 session，忽略切换请求', { mode })
      return
    }

    // 草稿态：仅更新前端内存（不影响全局 chat.permissionMode，全局只在「高级」设置修改）
    if (isDraftId(id)) {
      const before = draftPermissionMode.value
      draftPermissionMode.value = mode
      console.log('[switchPermissionMode] 草稿态切换权限模式（不发后端命令，不修改全局配置）', {
        sessionId: id,
        before,
        after: mode,
        reason: '草稿会话在后端无 Session 实体，待 createSession 时作为初始 permissionMode 透传'
      })
      return
    }

    // 已有会话：调后端 API 持久化
    const rt = runtimes[id]
    if (!rt) {
      console.warn('[switchPermissionMode] 已有会话但 runtime 缺失，忽略切换请求', { sessionId: id, mode })
      return
    }
    const before = rt.session?.permissionMode
    console.log('[switchPermissionMode] 已有会话切换权限模式，准备调用后端 API', {
      sessionId: id,
      workspaceId: rt.workspaceId,
      before,
      after: mode,
      endpoint: `PUT /api/session/${id}/permission-mode?workspaceId=${rt.workspaceId}`
    })
    try {
      const updated = await apiSwitchPermissionMode(id, rt.workspaceId, mode)
      rt.session = updated
      // 同步 sessions 列表中的对应项
      sessions.value = sessions.value.map((s) => (s.id === id ? updated : s))
      console.log('[switchPermissionMode] 后端 API 返回成功，本地 session 缓存已更新', {
        sessionId: id,
        permissionMode: updated.permissionMode
      })
    } catch (e) {
      console.error('[switchPermissionMode] 切换权限模式失败', { sessionId: id, mode, error: e })
      throw e
    }
  }

  /**
   * 切换模型（与 switchPermissionMode 对称的草稿/session 分流模式）。
   *
   * - 草稿态：仅更新前端 draftModel（内存），发送首条消息创建会话时同步后端。
   * - 已有会话：调用后端 PUT /api/session/:id/model 持久化到 session.meta，并更新本地 session 缓存。
   *
   * 关键约束：本方法不再调用 settingsConfigStore.changeDefaultModel 修改全局 defaultModel。
   * 草稿/session 切换模型只影响当前 session 状态，全局 defaultModel 仅在 Settings 设置页主动修改时变更。
   *
   * @param provider 模型提供商
   * @param model 模型标识
   */
  async function switchModel(provider: string, model: string): Promise<void> {
    const id = currentSessionId.value
    if (!id) {
      console.warn('[switchModel] 无当前 session，忽略切换请求', { provider, model })
      return
    }

    // 草稿态：仅更新前端 draftModel 内存
    if (isDraftId(id)) {
      const before = draftModel.value
      draftModel.value = { provider, model }
      console.log('[switchModel] 草稿态切换模型（不发后端命令）', {
        sessionId: id,
        before,
        after: { provider, model },
        reason: '草稿会话在后端无 Session 实体，待 createSession 时作为初始 provider/model 透传'
      })
      return
    }

    // 已有会话：调后端 API 持久化
    const rt = runtimes[id]
    if (!rt) {
      console.warn('[switchModel] 已有会话但 runtime 缺失，忽略切换请求', { sessionId: id, provider, model })
      return
    }
    const before = rt.session ? { provider: rt.session.provider, model: rt.session.model } : null
    console.log('[switchModel] 已有会话切换模型，准备调用后端 API', {
      sessionId: id,
      workspaceId: rt.workspaceId,
      before,
      after: { provider, model },
      endpoint: `PUT /api/session/${id}/model?workspaceId=${rt.workspaceId}`
    })
    try {
      const updated = await apiSwitchModel(id, rt.workspaceId, provider, model)
      rt.session = updated
      // 同步 sessions 列表中的对应项
      sessions.value = sessions.value.map((s) => (s.id === id ? updated : s))
      console.log('[switchModel] 后端 API 返回成功，本地 session 缓存已更新', {
        sessionId: id,
        provider: updated.provider,
        model: updated.model
      })
    } catch (e) {
      console.error('[switchModel] 切换模型失败', { sessionId: id, provider, model, error: e })
      throw e
    }
  }

  /**
   * 切换会话级 TTS 播报开关（与 switchPermissionMode / switchModel 对称的草稿/session 分流模式）。
   *
   * - 草稿态：仅更新前端 draftTtsEnabled（内存，仅 UI 即时反馈）。创建会话时后端默认 ttsEnabled=false，
   *   不向后端透传该字段。
   * - 已有会话：调用后端 PUT /api/session/:id/tts-enabled 持久化到 session.meta，并更新本地 session 缓存。
   *
   * @param enabled 目标开关状态
   * @returns 是否成功（草稿态恒为 true；已有会话失败时抛错）
   */
  async function switchTtsEnabled(enabled: boolean): Promise<boolean> {
    const id = currentSessionId.value
    if (!id) {
      console.warn('[switchTtsEnabled] 无当前 session，忽略切换请求', { enabled })
      return true
    }

    // 草稿态：仅更新前端内存
    if (isDraftId(id)) {
      draftTtsEnabled.value = enabled
      console.log('[switchTtsEnabled] 草稿态切换 TTS 开关（不发后端命令）', {
        sessionId: id,
        after: enabled,
        reason: '草稿会话在后端无 Session 实体，创建会话后以默认 false 为准'
      })
      return true
    }

    // 已有会话：调后端 API 持久化
    const rt = runtimes[id]
    if (!rt) {
      console.warn('[switchTtsEnabled] 已有会话但 runtime 缺失，忽略切换请求', { sessionId: id, enabled })
      return true
    }
    const before = rt.session?.ttsEnabled
    console.log('[switchTtsEnabled] 已有会话切换 TTS 开关，准备调用后端 API', {
      sessionId: id,
      workspaceId: rt.workspaceId,
      before,
      after: enabled,
      endpoint: `PUT /api/session/${id}/tts-enabled?workspaceId=${rt.workspaceId}`
    })
    try {
      const updated = await apiSwitchTtsEnabled(id, rt.workspaceId, enabled)
      rt.session = updated
      // 同步 sessions 列表中的对应项
      sessions.value = sessions.value.map((s) => (s.id === id ? updated : s))
      console.log('[switchTtsEnabled] 后端 API 返回成功，本地 session 缓存已更新', {
        sessionId: id,
        ttsEnabled: updated.ttsEnabled
      })
      return true
    } catch (e) {
      console.error('[switchTtsEnabled] 切换会话 TTS 开关失败', { sessionId: id, enabled, error: e })
      throw e
    }
  }

  /**
   * 重试最近一次失败的 prompt：把 lastFailedPrompt 回填输入框并重新发起 sendMessage。
   * 如果没有 lastFailedPrompt 或当前正在流式中，则忽略。
   */
  async function retryLastFailed(): Promise<void> {
    const id = currentSessionId.value
    if (!id) return
    const rt = runtimes[id]
    if (!rt) return
    const prompt = rt.lastFailedPrompt
    if (!prompt) return
    // 清空错误状态（lastError/lastFailedPrompt 都是响应式 reactive 字段，赋值即触发 UI 更新）
    rt.lastError = null
    rt.lastFailedPrompt = null
    // 直接发送，跳过 InputBar 中转
    await sendMessage(prompt)
  }

  // ============ 会话删除 ============

  /** 删除会话（后端 + 前端运行时） */
  async function removeSession(id: string): Promise<void> {
    const workspaceId = resolveWorkspaceId(id)
    await apiDeleteSession(id, workspaceId)
    if (currentSessionId.value === id) {
      clearCurrent()
    }
    removeRuntime(id)
    // 增量更新 workspace 摘要中的 session 计数（避免全量重拉 summaries）
    useWorkspaceStore().decrementSessionCount(workspaceId)
    await loadSessions()
    // 若归档列表已加载过，同步刷新（避免归档列表中残留已删除项）
    if (archivedSessions.value.length > 0) {
      await loadArchivedSessions().catch(() => {})
    }
  }

  // ============ 会话归档 ============

  /**
   * 加载归档会话列表（遍历所有 workspace 并发拉取 includeArchived=true，过滤 status==='archived'）。
   *
   * 与 loadSessions 对齐方案 A：全量加载所有 workspace 的归档会话，按 updatedAt 降序排序。
   * 归档可逆（unarchive 端点可将 status 改回 active），归档列表支持恢复与删除。
   */
  async function loadArchivedSessions(): Promise<void> {
    const wsStore = useWorkspaceStore()
    const allWorkspaces = wsStore.workspaces
    if (allWorkspaces.length === 0) {
      archivedSessions.value = []
      return
    }
    archivedListLoading.value = true
    try {
      const results = await Promise.all(
        allWorkspaces.map((ws) =>
          apiListSessions(ws.id, true).catch(() => [] as SessionSummary[])
        )
      )
      archivedSessions.value = results
        .flat()
        .filter((s) => s.status === 'archived')
        .sort((a, b) => (b.updatedAt ?? '').localeCompare(a.updatedAt ?? ''))
    } finally {
      archivedListLoading.value = false
    }
  }

  /** 归档会话（后端标记 status=archived + 刷新活跃列表 + 刷新归档列表） */
  async function archiveSession(id: string): Promise<void> {
    const workspaceId = resolveWorkspaceId(id)
    await apiArchiveSession(id, workspaceId)
    if (currentSessionId.value === id) {
      clearCurrent()
    }
    removeRuntime(id)
    await loadSessions()
    // 归档列表若已加载过则同步刷新，让用户立刻看到新归档项
    if (archivedSessions.value.length > 0) {
      await loadArchivedSessions().catch(() => {})
    }
  }

  /**
   * 恢复归档会话（后端将 status 改回 active + 刷新活跃列表 + 刷新归档列表）。
   *
   * 与归档对称但不清当前会话、不删 runtime：归档列表中点击恢复时，当前会话通常不是被恢复的那条；
   * 若恰好是，runtime 状态可继续复用（status 仅元信息变更）。
   */
  async function unarchiveSession(id: string): Promise<void> {
    const workspaceId = resolveWorkspaceId(id)
    await apiUnarchiveSession(id, workspaceId)
    await loadSessions()
    if (archivedSessions.value.length > 0) {
      await loadArchivedSessions().catch(() => {})
    }
  }

  // ============ 辅 ============

  /** 获取任意会话的流式状态（用于 Sidebar 显示后台流指示） */
  function getSessionStreamStatus(id: string): StreamStatus {
    return runtimes[id]?.streamStatus ?? 'idle'
  }

  /** 发送会话完成通知 */
  function notifyComplete(title: string, body: string, force = false): void {
    const store = useNotificationStore()
    store.notify(title, body, force)
  }

  // ============ 健康检查恢复时自动重连 SSE ============
  //
  // 场景：后端重启/网络断开 → 全局 SSE 连接失败或重连超限停止 →
  // 健康检查恢复 connected → 自动重新订阅全局 SSE 并拉取当前会话 durable 增量。
  //
  // 全局 SSE 架构：1 条共享连接，重连后 durable + live 事件恢复推送。
  // 断线期间持久化的 durable 事件通过 REST 端点按 lastDurableSeq 增量拉取补齐。
  // 其他会话的 durable 增量在切回时通过 loadDurableHistory(lastDurableSeq) 补齐。
  const settingsStore = useSettingsStore()
  watch(
    () => settingsStore.connectionStatus,
    (newStatus, oldStatus) => {
      // 仅在 disconnected/checking → connected 恢复时触发
      if (newStatus !== 'connected' || oldStatus === 'connected') return
      const id = currentSessionId.value
      if (!id) return
      const rt = runtimes[id]
      if (!rt || rt.isDraft) return // 草稿不订阅
      const ints = internals.get(id)
      if (!ints) return
      rt.messagesLoading = true
      // 重新订阅全局 SSE（幂等：已订阅则 no-op，未订阅则重建连接）
      ensureGlobalSse()
      // 拉取当前会话断线期间持久化的 durable 增量（游标取 lastDurableSeq）
      // ponytail: preserveMessages=true 避免投影器 reset 清空已有消息，投影器按 id 去重安全。
      void loadDurableHistory(id, rt.workspaceId, ints.lastDurableSeq, { preserveMessages: true })
        .finally(() => {
          const r = runtimes[id]
          if (r) r.messagesLoading = false
        })
    }
  )

  return {
    // 状态
    sessions,
    listLoading,
    currentSessionId,
    currentSession,
    currentWorkspaceId,
    messages,
    getParts,
    getSubagentAgentName,
    messagesLoading,
    streamStatus,
    totalTurnCount,
    lastError,
    lastFailedPrompt,
    // 全局 SSE 连接状态（断线/重连提示）
    sseConnectionStatus,
    // 当前重试状态（StepRetrying 事件触发，供对应 AssistantMessage 顶部显示"正在重试"提示）
    currentRetrying,
    // 记忆召回可见性（MemoryRecalled 事件触发，供消息区显示"已召回 N 条记忆"提示）
    lastMemoryRecall,
    // todo 列表（TodoPanel 消费）
    currentTodos,
    // 工具权威源路径集合（MarkdownView 正文转超链接用）
    currentToolOutputPaths,
    // 上下文快照（ContextPanel 消费）
    contextSnapshot,
    // 上下文详情 + 拉取失败标记（ContextPanel "其他"tab 消费）
    contextInfo,
    contextInfoError,
    // 真实 token 用量快照（ContextPanel 用量区块消费）
    sessionUsage,
    // 计算属性
    isStreaming,
    isCurrentDraft,
    // 流式 UI 信号
    streamingTick,
    // 当前激活会话的后台工作流进度（按 runId；ToolWorkflowBlock 叠加展示实时进度）
    currentWorkflowRuns,
    // 输入内容缓存
    draftInput,
    sharedInputs,
    getSharedInput,
    setSharedInput,
    // 权限模式
    currentPermissionMode,
    switchPermissionMode,
    // 模型选择（草稿态 draftModel + 已有会话 switchModel API；不再修改全局 defaultModel）
    currentModel,
    draftModel,
    switchModel,
    // 会话级 TTS 开关（草稿态 draftTtsEnabled + 已有会话 switchTtsEnabled API）
    currentTtsEnabled,
    switchTtsEnabled,
    // 工具管理模式（草稿态 draftToolMode 预选 + 已有会话 switchToolMode 中途切换）
    currentToolMode,
    draftToolMode,
    setToolMode,
    switchToolMode,
    // 列表操作
    loadSessions,
    createDraft,
    removeSession,
    // 归档
    archivedSessions,
    archivedListLoading,
    loadArchivedSessions,
    archiveSession,
    unarchiveSession,
    // 当前会话
    selectSession,
    clearCurrent,
    getSessionStreamStatus,
    // 全局 SSE（应用启动即订阅，供外部新 session 事件自动发现）
    ensureGlobalSse,
    // Turn 级删除 / 回退
    removeTurn,
    rollbackToTurn,
    // 切回被淘汰 session 的增量恢复
    initializeFromRest,
    // Turn 历史分页（用户上滚加载更早 turn）
    loadMoreTurns,
    loadMoreTurnsForCurrent,
    hasMoreTurns,
    // 音频历史（独立音频事件流回放）
    getAudioHistoryForTurn,
    isTurnAudioPlaying,
    playTurnAudio,
    // 流式
    sendMessage,
    interruptCurrent,
    // 错误恢复
    retryLastFailed,
    clearLastError,
    // Agent 信息
    getAgentInfo,
    ensureAgentsLoaded
  }
})
