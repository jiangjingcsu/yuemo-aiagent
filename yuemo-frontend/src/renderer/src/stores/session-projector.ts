// 前端事件流投影器 —— 从 EventEnvelope 流投影为 SessionMessage 列表。
//
// 对齐后端 SessionProjector 的纯重放算法，额外处理 live delta 事件用于流式 UI 更新。
//
// turn=message 模型（一次用户输入 = 一个 turn = 一条 AssistantMessage）：
//   TurnStarted -> 创建 turnBuilder（幂等防御增量续传重复回放）
//   StepStarted -> 建立 stepToTurn 映射 + 兜底创建 turnBuilder（防御 TurnStarted 缺失）
//   step 内事件（Text/Reasoning/Tool）-> 通过 stepToTurn/reasoningToTurn 路由到 turnBuilder
//   StepEnded -> 累积 cost/tokens/finish/snapshot 到 turnBuilder（不 finalize）
//   StepFailed -> no-op（turn 终结由 TurnFailed 决定）
//   TurnEnded -> finalize AssistantMessage（携带跨 step 累积的 cost/tokens/finish/snapshot）
//   TurnFailed -> finalize AssistantMessage (error)
//
// Subagent 嵌套显示模型：
//   主 TurnStarted -> turnBuilder（主 agent）
//   主 ToolStarted("Agent") -> 不创建 ToolPart，记录为 pending subagent
//   子 session TurnStarted(归属子 session，parentInfo 携带 parent 关系) -> 创建 SubagentPart + SubagentBuilder，
//     后续 subagent 事件通过 data.sessionId 路由到 SubagentBuilder
//   Sub 事件（StepStarted/TextDelta/ToolStarted 等）-> SubagentBuilder 构建子 Part 列表
//   子 session TurnEnded/TurnFailed -> finalize SubagentPart（completed/error 状态）
//   主 ToolSuccess("Agent") -> 不更新 Part（SubagentPart 已完成）
//
// 工具事件三事件模型（拆分自原 ToolEnded 单事件）：
//   ToolStarted -> 创建 running 态 ToolPart（含 input 参数）
//   ToolSuccess -> 替换为 completed 态（含 content/structured/outputPaths）
//   ToolFailed -> 替换为 error 态（含 error 信息）
//
// 其他事件投影规则：
//   Prompted -> UserMessage
//   CompactionEnded -> CompactionMessage
//
// Shell 事件（ShellStarted/ShellEnded）不再投影为独立 ShellMessage：
//   Bash/PowerShell 工具已通过 ToolStarted/ToolSuccess/ToolFailed 事件投影为 ToolPart（ToolBlock 渲染，有折叠），
//   ShellStarted/ShellEnded 是冗余事件，过去导致同一命令被重复显示（ToolBlock + 独立 ShellMessage）。
//   现在前端忽略 shell 事件，统一用 ToolBlock 显示，与其他工具一致。

import { EventType } from '@renderer/types/events'
import type {
  CompactionEndedData,
  CompactionFailedData,
  PermissionAskedData,
  PromptedData,
  ReasoningDeltaData,
  ReasoningEndedData,
  ReasoningStartedData,
  SessionEventData,
  StepEndedData,
  StepFailedData,
  StepRetryingData,
  StepStartedData,
  TextDeltaData,
  TextEndedData,
  ToolFailedData,
  ToolResult,
  ToolStartedData,
  ToolSuccessData,
  ToolTruncatedData,
  TurnEndedData,
  TurnFailedData,
  TurnStartedData,
  UserQuestionAskedData
} from '@renderer/types/events'
import type { EventEnvelope } from '@renderer/types/event-envelope'
import type { TurnDTO } from '@renderer/types/session'
import type {
  CompactionPart,
  Part,
  ReasoningPart,
  StepFinishPart,
  StepStartPart,
  SubagentPart,
  TextPart,
  TodoItem,
  ToolPart,
  ToolPartStateAsking,
  ToolPartStateCompleted,
  ToolPartStateError,
  ToolPartStateRunning,
  UserQuestionItem
} from '@renderer/types/part'
import type {
  AssistantContent,
  AssistantMessage,
  AssistantReasoning,
  AssistantText,
  AssistantTool,
  CompactionMessage,
  Cost,
  ErrorInfo,
  FinishReason,
  SessionMessage,
  TokenUsage,
  ToolStateCompleted,
  ToolStateError,
  ToolStateRunning,
  UserMessage
} from '@renderer/types/session-message'
import type { MediaRef, ModelSelector } from '@renderer/types/session-message'

/** "Agent" 工具名——触发 subagent 调用的工具，在 Part 视图中替换为 SubagentPart */
const AGENT_TOOL_NAME = 'Agent'

/** "TodoWrite" 工具名——结构化结果会被同步到 todos 状态供 TodoPanel 渲染 */
const TODO_WRITE_TOOL_NAME = 'TodoWrite'

/** "AskUserQuestion" 工具名——用户问题询问工具，UserQuestionAsked 事件按此工具名查找 running 态 ToolPart */
const ASK_USER_QUESTION_TOOL_NAME = 'AskUserQuestion'

/**
 * 从 ToolSuccess.structured 提取 todo 列表。
 *
 * 后端 TodoWriteToolExecutor 通过 ToolExecutionResult.structured 返回 TodoOutput（kind="todo" + todos 字段），
 * 经 Jackson 序列化为 JSON 对象，前端 SSE 解析后类型为 unknown。
 * 本函数做最小防御：校验 kind === 'todo' 且 todos 为数组，否则返回空。
 */
function extractTodos(structured: unknown): TodoItem[] {
  if (!structured || typeof structured !== 'object') return []
  const s = structured as { kind?: unknown; todos?: unknown }
  if (s.kind !== 'todo' || !Array.isArray(s.todos)) return []
  return s.todos as TodoItem[]
}

/** 生成乐观消息的临时 ID（前缀 optimistic- 便于调试识别） */
function genOptimisticId(): string {
  if (typeof crypto !== 'undefined' && 'randomUUID' in crypto) {
    return `optimistic-${crypto.randomUUID()}`
  }
  return `optimistic-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
}

/** 累加两份 Cost（null 视为 0，对齐后端 Cost.add()） */
function addCost(a: Cost | null, b: Cost | null): Cost | null {
  if (!a) return b
  if (!b) return a
  return {
    input: (a.input ?? 0) + (b.input ?? 0),
    output: (a.output ?? 0) + (b.output ?? 0),
    reasoning: (a.reasoning ?? 0) + (b.reasoning ?? 0),
    total: (a.total ?? 0) + (b.total ?? 0)
  }
}

/** 累加两份 TokenUsage（null 视为 0，对齐后端 TokenUsage.add()） */
function addTokens(a: TokenUsage | null, b: TokenUsage | null): TokenUsage | null {
  if (!a) return b
  if (!b) return a
  const aRead = a.cache?.read ?? 0
  const aWrite = a.cache?.write ?? 0
  const bRead = b.cache?.read ?? 0
  const bWrite = b.cache?.write ?? 0
  return {
    input: a.input + b.input,
    output: a.output + b.output,
    reasoning: a.reasoning + b.reasoning,
    cache: { read: aRead + bRead, write: aWrite + bWrite }
  }
}

/**
 * 解析被截断的 tool call arguments 为 input 对象。
 *
 * ponytail: 截断的 arguments 通常是空串或不完整 JSON 片段，JSON.parse 失败时用 _raw 字段
 * 保留原始内容供 ToolBlock 审计展示。完整解析需后端按 schema 重建，前端不做。
 * 天花板：非对象 JSON（如数组/字符串/数字）也归入 _raw，不强行包装为对象。
 */
function parseTruncatedArguments(argumentsJson: string): Record<string, unknown> {
  if (!argumentsJson) return {}
  try {
    const parsed: unknown = JSON.parse(argumentsJson)
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
      return parsed as Record<string, unknown>
    }
  } catch {
    // 解析失败 fall through 到 _raw 兜底
  }
  return { _raw: argumentsJson }
}

/**
 * 前端事件流投影器。
 *
 * 纯逻辑类，不依赖 Vue 响应式。store 负责调用 apply() 处理事件，然后调用 getMessages() 获取最新消息列表。
 *
 * ponytail: getMessages 引用稳定化——缓存上次结果，仅在状态变更事件后失效。
 * 天花板为高频 TextDelta 时的 O(n) 数组拷贝（每次都需重算 streaming 消息），桌面端可接受。
 * 优化场景：ContextUpdated 等不改变 messages/turnBuilders 的事件触发 apply 后，getMessages 返回缓存，
 * 让 store 层 rt.messages 引用不变，跳过 MessageList v-for diff。
 */
export class SessionProjector {
  /** 已 finalize 的消息列表 */
  private readonly messages: SessionMessage[] = []
  /** 正在构建的 turn 消息：turnId → builder（一个 turn 内所有 step 的内容聚合到同一 builder） */
  private readonly turnBuilders = new Map<string, AssistantMessageBuilder>()
  /** stepId -> turnId 映射（StepStarted 建立，step 内事件路由用） */
  private readonly stepToTurn = new Map<string, string>()
  /** reasoningId → turnId 映射（ReasoningStarted 建立，ReasoningEnded 消费） */
  private readonly reasoningToTurn = new Map<string, string>()
  /**
   * 乐观用户消息的临时 ID 队列（FIFO，用于 onPrompted 去重）。
   *
   * 用数组而非 Set：保持插入顺序，onPrompted 按「最早的待确认乐观消息」匹配，
   * 避免连续发送相同文本时 findIndex 命中错误的乐观消息导致重复或丢失。
   */
  private readonly optimisticIds: string[] = []
  /** 已定稿的 turn ID 集合（用于 onTurnStarted 幂等，防御增量续传时整组事件重复回放导致 AI 回复累加） */
  private readonly finalizedTurnIds = new Set<string>()
  /**
   * 按 turnId 索引的 Part 视图（对齐 opencode Part 模型，供 UI 渲染时按 Part 分组）。
   *
   * ponytail: projector 内部的 Map 非响应式，Vue 通过 streamingTick 触发 getParts 重新调用。
   * 因此 Map 可原地 set，无需新建 Map 触发响应式（原实现每次 new Map 造成 O(n) 拷贝开销）。
   * 天花板为高频 TextDelta 时的数组浅拷贝（[...parts]），桌面端聊天场景可接受。
   */
  private partByMessage: Map<string, Part[]> = new Map()
  /**
   * getMessages 缓存：仅在状态变更事件后失效。
   *
   * 失效时机：apply 处理了已知事件（非 default 分支）、reset/initFromMessages/initFromTurns。
   * 命中场景：ContextUpdated 等不在 projector case 列表的事件触发 apply 后，getMessages 返回缓存，
   * 让 store 层 rt.messages 引用不变，跳过 MessageList v-for diff。
   */
  private messagesCache: SessionMessage[] | null = null

  /**
   * 当前会话的最新 todo 列表（覆盖式更新，对齐后端 TodoWriteTool 的覆盖语义）。
   *
   * 数据来源：TodoWrite 工具的 ToolSuccess.structured。每次 LLM 调用 TodoWrite 时
   * 传入完整列表替换旧列表，故这里只保留最新一份即可。
   * ponytail: 不区分 turn 归属——todo 是会话级状态，不属于某个 turn 的 Part 视图。
   */
  private todos: TodoItem[] = []

  /**
   * 工具权威源路径集合（当前会话工具真实产出/返回的本地路径，归一化为绝对路径）。
   *
   * 数据来源：ToolSuccess.result.outputPaths（外置文件绝对路径）+ result.structured.files
   * （Glob 等返回的文件列表，相对路径按 cwd 解析）。用途：正文路径转超链接时「权威源优先匹配」——
   * 命中权威源的路径直接转链接（工具刚执行完，文件一定存在，免二次 stat），未命中再做存在性校验。
   * ponytail: 不区分 turn 归属——权威源是会话级累积，正文里引用本会话任何工具产出的路径都应可点。
   */
  private readonly toolOutputPaths = new Set<string>()

  // ============ Subagent 路由状态 ============

  /** 活跃的 subagent builder：childSessionId → builder */
  private readonly subagentBuilders = new Map<string, SubagentPartBuilder>()
  /** 等待 subagent TurnStarted 的 "Agent" 工具调用：callId → { turnId } */
  private readonly pendingAgentCalls = new Map<string, { turnId: string; ts: number }>()

  // ============ Ask 事件路由状态 ============

  /**
   * ask 事件先于 ToolStarted 到达时的暂存（SSE 乱序兜底），onToolStarted 时回填。
   *
   * ponytail: key 语义按 askKind 区分（UserQuestionAskedData 后端未携带 callId，无法统一用 callId）：
   * - PermissionAsked：key = data.callId（与 ToolPart.callId 直接匹配，onToolStarted 用 data.callId 查）
   * - UserQuestionAsked：key = data.stepId（onToolStarted 在 data.tool === 'AskUserQuestion' 时用 data.stepId 查）
   * 两者 key 空间不冲突（callId 通常 'call_xxx'，stepId 通常 'step_xxx'）。
   * 天花板：同一 step 内并发多个 AskUserQuestion 调用会冲突——但工具阻塞串行，实际不会发生。
   */
  private readonly pendingAsksByCallId = new Map<
    string,
    { data: PermissionAskedData | UserQuestionAskedData; childSessionId: string | null }
  >()

  /**
   * 当前正在重试的 step 状态（live-only，供 UI 显示"正在重试（第 N 次）..."）。
   *
   * 数据来源：StepRetrying 事件（后端 advisor 自动重试前推送）。
   * 清空时机：
   *   - 重试成功：收到该 step 的下一条 TextDelta/ReasoningStarted 时（新 chunk 开始累积）
   *   - step 终结：收到 StepEnded/StepFailed 时
   *   - turn 终结：收到 TurnEnded/TurnFailed 时
   *   - reset()
   * ponytail: 单字段表示当前重试状态——同一时刻只会重试一个 step（advisor 串行处理）。
   * 多 step 并发重试场景不存在（流式 advisor 链是单链串行），故无需 Map。
   */
  private currentRetrying: { turnId: string; attempt: number; message: string } | null = null

  /**
   * 处理事件信封。
   * @param envelope 事件信封
   */
  apply(envelope: EventEnvelope): void {
    const { type, data } = envelope

    // 权限询问 / 用户问题询问：路由到对应 ToolPart 置 asking 态（不区分主/subagent，统一路由）。
    // PermissionAsked 按 callId 路由；UserQuestionAsked 后端未携带 callId，按 stepId 兜底查找
    // tool='AskUserQuestion' 的 running ToolPart（详见 routeAskEvent 注释）。
    // 事件 data 自带 childSessionId 字段（subagent 场景非 null），无需信封 metadata。
    if (type === EventType.PERMISSION_ASKED || type === EventType.USER_QUESTION_ASKED) {
      const askData = data as PermissionAskedData | UserQuestionAskedData
      this.routeAskEvent(askData, askData.childSessionId)
      this.messagesCache = null
      return
    }

    // Subagent 事件路由：data.sessionId 是子 session id
    // TurnStarted 携带 parentInfo -> 新 subagent（builder 尚未创建）；
    // 其余事件查 subagentBuilders 判断是否为已知 subagent session
    const dataSid = (data as { sessionId?: string }).sessionId
    if (dataSid) {
      const isSubagentTurn = type === EventType.TURN_STARTED
        && !!(data as TurnStartedData).parentInfo
      if (isSubagentTurn || this.subagentBuilders.has(dataSid)) {
        this.routeSubagentEvent(dataSid, type, data)
        this.messagesCache = null
        return
      }
    }

    let handled = true
    switch (type) {
      case EventType.PROMPTED:
        this.onPrompted(data as PromptedData)
        break
      case EventType.TURN_STARTED:
        this.onTurnStarted(data as TurnStartedData)
        break
      case EventType.STEP_STARTED:
        this.onStepStarted(data as StepStartedData)
        break
      case EventType.TEXT_DELTA:
        this.onTextDelta(data as TextDeltaData)
        break
      case EventType.TEXT_ENDED:
        this.onTextEnded(data as TextEndedData)
        break
      case EventType.REASONING_STARTED:
        this.onReasoningStarted(data as ReasoningStartedData)
        break
      case EventType.REASONING_DELTA:
        this.onReasoningDelta(data as ReasoningDeltaData)
        break
      case EventType.REASONING_ENDED:
        this.onReasoningEnded(data as ReasoningEndedData)
        break
      case EventType.TOOL_STARTED:
        this.onToolStarted(data as ToolStartedData)
        break
      case EventType.TOOL_SUCCESS:
        this.onToolSuccess(data as ToolSuccessData)
        break
      case EventType.TOOL_FAILED:
        this.onToolFailed(data as ToolFailedData)
        break
      case EventType.TOOL_TRUNCATED:
        this.onToolTruncated(data as ToolTruncatedData)
        break
      case EventType.STEP_ENDED:
        this.onStepEnded(data as StepEndedData)
        break
      case EventType.STEP_FAILED:
        this.onStepFailed(data as StepFailedData)
        break
      case EventType.STEP_RETRYING:
        this.onStepRetrying(data as StepRetryingData)
        break
      case EventType.TURN_ENDED:
        this.onTurnEnded(data as TurnEndedData)
        break
      case EventType.TURN_FAILED:
        this.onTurnFailed(data as TurnFailedData)
        break
      case EventType.COMPACTION_ENDED:
        this.onCompactionEnded(data as CompactionEndedData)
        break
      case EventType.COMPACTION_FAILED:
        this.onCompactionFailed(data as CompactionFailedData)
        break
      default:
        handled = false
        break
    }
    // 已处理的事件可能改变 messages/turnBuilders 状态，失效缓存。
    // default 分支（如 ContextUpdated/ContextChangedSignal）不改变 projector 状态，保留缓存。
    if (handled) {
      this.messagesCache = null
    }
  }

  /** 检查指定 childSessionId 是否已注册为 subagent（供 SSE 路由查询） */
  hasSubagent(childSessionId: string): boolean {
    return this.subagentBuilders.has(childSessionId)
  }

  /**
   * 获取指定 childSessionId 对应 subagent 的 agentName（供全局权限弹框显示来源标识）。
   *
   * 先查运行中的 subagentBuilders；查不到则遍历 partByMessage 顶层找已 finalize 的 SubagentPart（兜底）。
   * ponytail: 不递归嵌套 subagent 的 children——嵌套 subagent 的权限询问极少见，查不到返回 null 降级不显示来源。
   */
  getSubagentAgentName(childSessionId: string): string | null {
    const builder = this.subagentBuilders.get(childSessionId)
    if (builder) return builder.agentName
    for (const parts of this.partByMessage.values()) {
      for (const p of parts) {
        if (p.type === 'subagent' && p.childSessionId === childSessionId) {
          return p.agentName
        }
      }
    }
    return null
  }

  /**
   * 获取当前消息列表（包含正在构建的 turn 消息）。
   *
   * 引用稳定化：缓存上次结果，仅在状态变更事件后失效。
   * 命中缓存时返回原数组引用，让 store 层 rt.messages 引用不变，跳过 MessageList v-for diff。
   * @returns 消息列表（按时间顺序）
   */
  getMessages(): SessionMessage[] {
    if (this.messagesCache) return this.messagesCache
    const streaming = [...this.turnBuilders.values()].map((b) => b.toMessage())
    this.messagesCache = [...this.messages, ...streaming]
    return this.messagesCache
  }

  /** 重置投影器（清空所有状态） */
  reset(): void {
    this.messages.length = 0
    this.turnBuilders.clear()
    this.stepToTurn.clear()
    this.reasoningToTurn.clear()
    this.optimisticIds.length = 0
    this.finalizedTurnIds.clear()
    this.partByMessage = new Map()
    this.todos = []
    this.toolOutputPaths.clear()
    this.subagentBuilders.clear()
    this.pendingAgentCalls.clear()
    this.pendingAsksByCallId.clear()
    this.currentRetrying = null
    this.messagesCache = null
  }

  /** 用已有消息列表初始化（从 REST 加载历史消息后调用） */
  initFromMessages(msgs: SessionMessage[]): void {
    this.reset()
    this.messages.push(...msgs)
    this.messagesCache = null
  }

  /**
   * 用 turn 列表初始化（从 REST 加载历史后调用）。
   *
   * 比单纯 initFromMessages 多做两件事：
   *   1. 解开 turn 聚合，按 user→assistant→compaction 顺序还原为 SessionMessage 列表
   *   2. 为每条 AssistantMessage 反向构建 Part 视图（UI 按 Part 分组渲染的依赖）
   *
   * ponytail: Part 视图从 AssistantMessage.content 反向构建，缺少 step-start/step-finish
   * 等元信息 Part（历史回放不需要 step 边界提示），UI 渲染已通过 filter 过滤掉这些 Part 类型。
   * 天花板：流式期间仍在用 SSE 实时构建完整 Part 视图，历史消息的简化 Part 视图仅用于静态展示。
   *
   * @param turns turn 列表（按 lastSeq 升序）
   * @param sessionId 会话 ID（Part.sessionID 字段用）
   */
  initFromTurns(turns: TurnDTO[], sessionId: string): void {
    this.reset()
    for (const turn of turns) {
      if (turn.user) {
        this.messages.push(turn.user)
        // 标记该 turnId 已 finalize（防御后续 SSE 增量回放重复触发 turn builder）
        this.finalizedTurnIds.add(turn.turnId)
      }
      if (turn.assistant) {
        this.messages.push(turn.assistant)
        this.finalizedTurnIds.add(turn.assistant.turnId)
        // 反向构建 Part 视图
        // ponytail: partByMessage 的 key 用 AssistantMessage.id（msg_xxx），与 MessageItem.vue
        // 调用 getParts(props.message.id) 对齐——之前用 turnId 作 key 导致前端查不到 part，AI 消息空白
        const parts = buildPartsFromAssistantMessage(turn.assistant, sessionId)
        for (const p of parts) {
          this.pushPart(turn.assistant.id, p)
        }
      }
      for (const cm of turn.compaction) {
        this.messages.push(cm)
        this.finalizedTurnIds.add(cm.turnId)
        const part: CompactionPart = {
          id: cm.id,
          sessionID: sessionId,
          messageId: cm.id,
          type: 'compaction',
          reason: cm.reason,
          summary: cm.summary
        }
        this.pushPart(cm.id, part)
      }
    }
    // 从最后一个 turn 的 TodoWrite 工具恢复 todos（todos 是 turn 级状态，每个 turn 一份）
    this.restoreTodosFromLastTurn(turns)
  }

  /**
   * 从最后一个 turn 的 TodoWrite 工具调用恢复 todos。
   *
   * todos 是 turn 级状态：每个 turn 开始时清空，TodoWrite 工具写入后生效。
   * 初始化时从最后一个 turn 的 assistant 消息里找最后一次 TodoWrite 调用的
   * structured 结果恢复。如果最后一个 turn 没有调用 TodoWrite，todos 为空。
   *
   * ponytail: 不倒序遍历 turns -- todos 只属于最后一个 turn，前序 turn 的 todos
   * 已被后端 ChatStreamOrchestrator 清空，不应继承。
   */
  private restoreTodosFromLastTurn(turns: TurnDTO[]): void {
    if (turns.length === 0) return
    const lastTurn = turns[turns.length - 1]
    if (!lastTurn.assistant) return
    // 倒序找最后一次 TodoWrite 调用（一个 turn 内可能多次调用，最后一次是最终状态）
    for (let i = lastTurn.assistant.content.length - 1; i >= 0; i--) {
      const c = lastTurn.assistant.content[i]
      if (c.type === 'tool' && c.name === TODO_WRITE_TOOL_NAME && c.state.status === 'completed') {
        this.todos = extractTodos(c.state.structured)
        return
      }
    }
  }

  /**
   * 异步补齐历史回放的 SubagentPart children。
   *
   * initFromTurns 构建 SubagentPart 时 children 为空（子 session 事件不在父 session jsonl 中）。
   * 本方法遍历所有有 childSessionId 的 SubagentPart，通过 loader 回调加载子 session turns，
   * 用 buildPartsFromAssistantMessage 构建子 Part 列表，更新到 SubagentPart.children。
   *
   * @param loader 接收 childSessionId，返回子 session 的 TurnDTO 列表
   */
  async loadSubagentChildren(loader: (childSessionId: string) => Promise<TurnDTO[]>): Promise<void> {
    const tasks: Promise<void>[] = []
    for (const [messageId, parts] of this.partByMessage) {
      for (const part of parts) {
        if (part.type !== 'subagent') continue
        const sub = part as SubagentPart
        if (!sub.childSessionId || sub.children.length > 0) {
          // 诊断日志：childSessionId 为空说明 structured 解析失败（kind!==agent 或类型不符）
          if (!sub.childSessionId) {
            console.warn('[loadSubagentChildren] 跳过：childSessionId 为空', messageId, sub.id)
          }
          continue
        }
        tasks.push(
          loader(sub.childSessionId)
            .then((turns) => {
              if (!turns || turns.length === 0) {
                console.warn('[loadSubagentChildren] 子会话 turns 为空', sub.childSessionId)
                return
              }
              const turnWithAssistant = turns.find((t) => t.assistant)
              if (!turnWithAssistant?.assistant) {
                console.warn('[loadSubagentChildren] 子会话 turns 无 assistant 消息', sub.childSessionId)
                return
              }
              const children = buildPartsFromAssistantMessage(turnWithAssistant.assistant, sub.childSessionId)
              this.updateSubagentChildren(messageId, sub.id, children)
            })
            .catch((e) => {
              // 诊断日志：定位 loader（apiListTurns）失败的根因（HTTP 错误/后端 500 等）
              console.error('[loadSubagentChildren] loader 调用失败', sub.childSessionId, e)
            })
        )
      }
    }
    await Promise.all(tasks)
  }

  /** 更新指定 SubagentPart 的 children 列表 */
  private updateSubagentChildren(messageId: string, partId: string, children: Part[]): void {
    const parts = this.partByMessage.get(messageId) ?? []
    const idx = parts.findIndex((p) => p.id === partId && p.type === 'subagent')
    if (idx < 0) return
    const sub = parts[idx] as SubagentPart
    parts[idx] = { ...sub, children }
    this.replaceParts(messageId, parts)
  }

  /**
   * 获取指定消息的 Part 列表（用于 UI 按 Part 分组渲染）。
   * @param messageId AssistantMessage ID（turn=message 模型下即 turnId）
   * @returns Part 列表（按事件到达顺序），无则返回空数组
   */
  getParts(messageId: string): Part[] {
    return this.partByMessage.get(messageId) ?? []
  }

  /**
   * 获取当前会话的最新 todo 列表（供 TodoPanel 渲染）。
   *
   * 返回的是引用——store 层应在 apply 后立即调用并整体替换响应式数组，避免后续修改污染。
   * @returns todo 列表（按 LLM 写入顺序），无 TodoWrite 调用时为空数组
   */
  getTodos(): TodoItem[] {
    return this.todos
  }

  /**
   * 收集工具权威源路径到 {@link #toolOutputPaths}：
   * - result.outputPaths（外置文件绝对路径，ToolOutputStore 写入）
   * - result.structured.files（Glob 等返回的文件列表，可能是相对路径，保持原样交由 MarkdownView 结合 cwd 解析）
   */
  private collectToolOutputPaths(result: ToolResult): void {
    if (!result) return
    const out = result.outputPaths
    if (Array.isArray(out)) {
      for (const p of out) if (typeof p === 'string' && p.trim()) this.toolOutputPaths.add(p.trim())
    }
    const structured = result.structured as { files?: unknown } | null
    const files = structured?.files
    if (Array.isArray(files)) {
      for (const f of files) if (typeof f === 'string' && f.trim()) this.toolOutputPaths.add(f.trim())
    }
  }

  /**
   * 获取当前会话的工具权威源路径集合（正文转超链接的「权威源优先匹配」用）。
   * @returns 权威源路径（绝对或相对原样，去重）；无工具产出时为空集合
   */
  getToolOutputPaths(): Set<string> {
    return this.toolOutputPaths
  }

  /**
   * 获取当前正在重试的 step 状态（供 UI 显示"正在重试（第 N 次）..."）。
   *
   * 返回的是引用——store 层应在 apply 后立即调用并整体替换响应式对象，避免后续修改污染。
   * @returns 重试状态对象，无重试时返回 null
   */
  getCurrentRetrying(): { turnId: string; attempt: number; message: string } | null {
    return this.currentRetrying
  }

  // ============ 乐观更新 ============

  /**
   * 插入乐观用户消息（发送消息时立即显示，不等后端 SSE 确认）。
   *
   * 后端 Prompted 事件到达时，onPrompted 会按文本匹配去重，把临时 ID 替换为真实 messageId。
   * 失败时由 store 调用 removeOptimisticUserMessage 回滚。
   *
   * @param text 用户输入文本
   * @param media 用户消息携带的图片附件列表（乐观显示用），默认空数组
   * @returns 乐观消息的临时 ID（用于失败回滚）
   */
  insertOptimisticUserMessage(text: string, media: MediaRef[] = []): string {
    const id = genOptimisticId()
    const msg: UserMessage = {
      type: 'user',
      id,
      // ponytail: 乐观插入时后端尚未分配 turnId，用临时 id 作 fallback，
      // Prompted 事件到达后 onPrompted 会整体替换为真实 turnId
      turnId: id,
      createdAt: new Date().toISOString(),
      text,
      metadata: null,
      files: null,
      agents: null,
      media
    }
    this.optimisticIds.push(id)
    this.messages.push(msg)
    // 乐观插入不在 apply 路径中，需显式失效缓存
    this.messagesCache = null
    return id
  }

  /**
   * 删除乐观用户消息（发送失败回滚用）。
   *
   * 仅能删除由 insertOptimisticUserMessage 插入的消息，已确认的真实消息不受影响。
   */
  removeOptimisticUserMessage(id: string): void {
    const i = this.optimisticIds.indexOf(id)
    if (i < 0) return
    this.optimisticIds.splice(i, 1)
    const idx = this.messages.findIndex((m) => m.id === id)
    if (idx >= 0) this.messages.splice(idx, 1)
    // 回滚不在 apply 路径中，需显式失效缓存
    this.messagesCache = null
  }

  // ============ 事件处理 ============

  private onPrompted(data: PromptedData): void {
    const existsById = this.messages.some((m) => m.type === 'user' && m.id === data.promptMessageId)
    if (existsById) return

    // 按 FIFO 队首匹配乐观消息：取 optimisticIds 中最早插入且仍在 messages 中的那条。
    // 不用文本匹配——连续发送相同文本时 findIndex 会命中错误的乐观消息，
    // 导致第二个 Prompted 事件误替换第一个乐观消息，第二个乐观消息残留 → 重复显示。
    while (this.optimisticIds.length > 0) {
      const optimisticId = this.optimisticIds[0]
      const optimisticIdx = this.messages.findIndex((m) => m.id === optimisticId)
      if (optimisticIdx < 0) {
        // 该乐观消息已被回滚移除，跳过继续找下一条
        this.optimisticIds.shift()
        continue
      }
      this.optimisticIds.shift()
      this.messages[optimisticIdx] = {
        type: 'user',
        id: data.promptMessageId,
        turnId: data.turnId,
        createdAt: data.timestamp,
        text: data.prompt,
        metadata: null,
        files: null,
        agents: null,
        media: data.media
      }
      return
    }

    // 无对应乐观消息（如历史回放、重连后补发），追加真实消息
    const msg: UserMessage = {
      type: 'user',
      id: data.promptMessageId,
      turnId: data.turnId,
      createdAt: data.timestamp,
      text: data.prompt,
      metadata: null,
      files: null,
      agents: null,
      media: data.media
    }
    this.messages.push(msg)
  }

  private onTurnStarted(data: TurnStartedData): void {
    if (this.finalizedTurnIds.has(data.turnId)) return
    if (this.turnBuilders.has(data.turnId)) return
    // 新 turn 开始：清空 todos（对齐后端 ChatStreamOrchestrator 每 turn 清空语义）
    this.todos = []
    this.turnBuilders.set(
      data.turnId,
      new AssistantMessageBuilder(data.assistantMessageId, data.turnId, data.timestamp, data.agent, data.model)
    )
  }

  private onStepStarted(data: StepStartedData): void {
    if (this.finalizedTurnIds.has(data.turnId)) return
    this.stepToTurn.set(data.stepId, data.turnId)
    let b = this.turnBuilders.get(data.turnId)
    if (!b) {
      // ponytail: 兜底场景缺少 assistantMessageId，用 turnId 作 id fallback
      b = new AssistantMessageBuilder(data.turnId, data.turnId, data.timestamp, data.agent, data.model)
      this.turnBuilders.set(data.turnId, b)
    }
    const part: StepStartPart = {
      id: data.stepId,
      sessionID: data.sessionId,
      messageId: b.id,
      type: 'step-start'
    }
    this.pushPart(b.id, part)
  }

  private onTextDelta(data: TextDeltaData): void {
    const turnId = this.stepToTurn.get(data.stepId)
    if (!turnId) return
    const b = this.turnBuilders.get(turnId)
    if (!b) return
    b.appendTextDelta(data.textId, data.delta)
    const ts = Date.parse(data.timestamp)
    const parts = this.partByMessage.get(b.id) ?? []
    let tp = parts.find((p): p is TextPart => p.type === 'text' && p.id === data.textId)
    if (!tp) {
      tp = {
        id: data.textId,
        sessionID: data.sessionId,
        messageId: b.id,
        type: 'text',
        text: '',
        time: { start: ts }
      }
      parts.push(tp)
    }
    tp.text += data.delta
    this.replaceParts(b.id, parts)
  }

  private onTextEnded(data: TextEndedData): void {
    const turnId = this.stepToTurn.get(data.stepId)
    if (!turnId) return
    const b = this.turnBuilders.get(turnId)
    if (!b) return
    b.finalizeText(data.textId, data.text)
    const ts = Date.parse(data.timestamp)
    const parts = this.partByMessage.get(b.id) ?? []
    const idx = parts.findIndex((p) => p.type === 'text' && p.id === data.textId)
    const tp: TextPart = {
      id: data.textId,
      sessionID: data.sessionId,
      messageId: b.id,
      type: 'text',
      text: data.text,
      time: { start: ts, end: ts }
    }
    if (idx >= 0) {
      parts[idx] = tp
    } else {
      parts.push(tp)
    }
    this.replaceParts(b.id, parts)
  }

  private onReasoningStarted(data: ReasoningStartedData): void {
    const turnId = this.stepToTurn.get(data.stepId)
    if (!turnId) return
    const b = this.turnBuilders.get(turnId)
    if (!b) return
    this.reasoningToTurn.set(data.reasoningId, turnId)
    b.startReasoning(data.reasoningId, data.timestamp)
    const ts = Date.parse(data.timestamp)
    const parts = this.partByMessage.get(b.id) ?? []
    const rp: ReasoningPart = {
      id: data.reasoningId,
      sessionID: data.sessionId,
      messageId: b.id,
      type: 'reasoning',
      text: '',
      time: { start: ts }
    }
    parts.push(rp)
    this.replaceParts(b.id, parts)
  }

  private onReasoningDelta(data: ReasoningDeltaData): void {
    const turnId = this.reasoningToTurn.get(data.reasoningId)
    if (!turnId) return
    const b = this.turnBuilders.get(turnId)
    if (!b) return
    b.appendReasoningDelta(data.reasoningId, data.delta)
    const parts = this.partByMessage.get(b.id) ?? []
    const idx = parts.findIndex((p) => p.type === 'reasoning' && p.id === data.reasoningId)
    if (idx >= 0) {
      // 不可变替换：新建 ReasoningPart 对象让 Vue 检测到 :part 引用变化触发 ReasoningBlock 更新。
      // 原地 rp.text += delta 会导致 g.part 引用不变，Vue 跳过子组件更新
      // （text 正常是因为 MarkdownView 收到的是 g.part.text 字符串值，而非对象引用）。
      const old = parts[idx] as ReasoningPart
      parts[idx] = { ...old, text: old.text + data.delta }
      this.replaceParts(b.id, parts)
    }
  }

  private onReasoningEnded(data: ReasoningEndedData): void {
    const turnId = this.reasoningToTurn.get(data.reasoningId)
    if (!turnId) return
    this.reasoningToTurn.delete(data.reasoningId)
    const b = this.turnBuilders.get(turnId)
    if (!b) return
    b.finalizeReasoning(data.reasoningId, data.text, data.timestamp)
    const ts = Date.parse(data.timestamp)
    const parts = this.partByMessage.get(b.id) ?? []
    const idx = parts.findIndex((p) => p.type === 'reasoning' && p.id === data.reasoningId)
    if (idx >= 0) {
      // 不可变替换：新建 ReasoningPart 让 Vue 检测到 :part 引用变化。
      // 原地 rp.time.end = ts 会导致 g.part 引用不变，Vue 跳过 ReasoningBlock 更新，
      // isStreaming() 永远返回 true，文案卡在「思考中」无法切换为「已思考」。
      const old = parts[idx] as ReasoningPart
      parts[idx] = { ...old, text: data.text, time: { ...(old.time ?? { start: ts }), end: ts } }
      this.replaceParts(b.id, parts)
    }
  }

  /**
   * 工具开始事件处理（统一两事件模型）。
   *
   * 替代原 onToolCalled：通过 stepId 路由到对应 turnBuilder，创建 running 态 ToolPart。
   * 特殊处理："Agent" 工具调用即 subagent 调用，不创建 ToolPart，记录到 pendingAgentCalls
   * 等待子 session TurnStarted 时创建 SubagentPart。
   */
  private onToolStarted(data: ToolStartedData): void {
    // 优先用 stepId 路由，回退用 turnId（防御 stepToTurn 未命中导致 ToolPart 丢失）
    const turnId = this.stepToTurn.get(data.stepId) ?? data.turnId
    if (!turnId) return
    const b = this.turnBuilders.get(turnId)
    if (!b) return
    b.addTool(data)

    // "Agent" 工具 = subagent 调用，不创建 ToolPart，等待 TurnStarted 创建 SubagentPart
    if (data.tool === AGENT_TOOL_NAME) {
      this.pendingAgentCalls.set(data.callId, { turnId, ts: Date.parse(data.timestamp) })
      return
    }

    const ts = Date.parse(data.timestamp)
    const parts = this.partByMessage.get(b.id) ?? []
    // ponytail: 按 callId 去重，防止重复 apply（初始化重叠 / SSE 重连）创建重复 ToolPart
    if (parts.some((p) => p.type === 'tool' && p.id === data.callId)) return
    const state: ToolPartStateRunning = {
      status: 'running',
      structured: null,
      content: []
    }
    const tp: ToolPart = {
      id: data.callId,
      sessionID: data.sessionId,
      messageId: b.id,
      type: 'tool',
      callId: data.callId,
      tool: data.tool,
      input: data.input,
      state,
      time: { created: ts, ran: ts }
    }
    parts.push(tp)
    this.replaceParts(b.id, parts)

    // 回填先到的 ask 事件（SSE 乱序兜底：ask 事件先于 ToolStarted 到达的情况）
    // PermissionAsked 按 callId 查；AskUserQuestion 工具按 stepId 查（UserQuestionAsked 无 callId）
    const pendingPermissionAsk = this.pendingAsksByCallId.get(data.callId)
    if (pendingPermissionAsk) {
      this.applyAskToToolPart(tp, pendingPermissionAsk.data, pendingPermissionAsk.childSessionId)
      this.pendingAsksByCallId.delete(data.callId)
    }
    if (data.tool === ASK_USER_QUESTION_TOOL_NAME) {
      const pendingUserQuestionAsk = this.pendingAsksByCallId.get(data.stepId)
      if (pendingUserQuestionAsk) {
        this.applyAskToToolPart(tp, pendingUserQuestionAsk.data, pendingUserQuestionAsk.childSessionId)
        this.pendingAsksByCallId.delete(data.stepId)
      }
    }
  }

  /**
   * 工具成功事件处理。
   *
   * 替换为 completed 态（含 result.content/structured/outputPaths）。
   *
   * 特殊处理：
   *   - "Agent" 工具成功：清理 pendingAgentCalls，由子 session TurnEnded 处理 SubagentPart
   *   - TodoWrite 工具成功：把 structured 同步到会话级 todos 状态，供 TodoPanel 渲染
   */
  private onToolSuccess(data: ToolSuccessData): void {
    // 收集工具权威源路径：outputPaths（外置文件绝对路径）+ structured.files（Glob 等文件列表）
    this.collectToolOutputPaths(data.result)
    // 优先用 stepId 路由，回退用 turnId（防御 stepToTurn 未命中导致工具状态不更新）
    const turnId = this.stepToTurn.get(data.stepId) ?? data.turnId
    if (!turnId) return
    const b = this.turnBuilders.get(turnId)
    if (!b) return

    b.completeTool(data)

    // "Agent" 工具成功 → 清理 pending 记录（SubagentPart 已由 TurnEnded finalize）
    if (data.tool === AGENT_TOOL_NAME) {
      this.pendingAgentCalls.delete(data.callId)
      return
    }

    const ts = Date.parse(data.timestamp)
    const parts = this.partByMessage.get(b.id) ?? []
    const idx = parts.findIndex((p) => p.type === 'tool' && p.id === data.callId)
    if (idx < 0) return
    const old = parts[idx] as ToolPart
    const result = data.result
    // TodoWrite 工具完成 → 把结构化结果同步到会话级 todos 状态，供 TodoPanel 渲染
    // ponytail: 直接在 onToolSuccess 中分流，不另起事件类型。覆盖式更新对齐后端语义。
    if (old.tool === TODO_WRITE_TOOL_NAME) {
      this.todos = extractTodos(result.structured)
    }
    const state: ToolPartStateCompleted = {
      status: 'completed',
      content: result.content,
      outputPaths: result.outputPaths,
      structured: result.structured
    }
    parts[idx] = { ...old, state, time: { ...old.time, completed: ts } }
    this.replaceParts(b.id, parts)
  }

  /**
   * 工具失败事件处理。
   *
   * 替换为 error 态（含 error 信息）。
   *
   * 特殊处理：
   *   - "Agent" 工具失败且仍有 pending 记录（subagent 未启动）：回退创建 error ToolPart
   */
  private onToolFailed(data: ToolFailedData): void {
    // 优先用 stepId 路由，回退用 turnId（防御 stepToTurn 未命中导致工具状态不更新）
    const turnId = this.stepToTurn.get(data.stepId) ?? data.turnId
    if (!turnId) return
    const b = this.turnBuilders.get(turnId)
    if (!b) return

    b.failTool(data)

    // "Agent" 工具失败 → 清理 pending 记录；若 subagent 未启动（仍有 pending）则回退创建 error ToolPart
    if (data.tool === AGENT_TOOL_NAME) {
      const pending = this.pendingAgentCalls.get(data.callId)
      if (pending) {
        this.pendingAgentCalls.delete(data.callId)
        // subagent 未启动 → 回退创建 error ToolPart
        const ts = Date.parse(data.timestamp)
        const parts = this.partByMessage.get(b.id) ?? []
        const state: ToolPartStateError = {
          status: 'error',
          content: [],
          structured: null,
          error: data.error
        }
        const tp: ToolPart = {
          id: data.callId,
          sessionID: data.sessionId,
          messageId: b.id,
          type: 'tool',
          callId: data.callId,
          tool: AGENT_TOOL_NAME,
          input: {},
          state,
          time: { created: pending.ts, ran: pending.ts, completed: ts }
        }
        parts.push(tp)
        this.replaceParts(b.id, parts)
      }
      // subagent 已启动（pending 已清理）：由子 session TurnEnded/TurnFailed 处理 SubagentPart
      return
    }

    const ts = Date.parse(data.timestamp)
    const parts = this.partByMessage.get(b.id) ?? []
    const idx = parts.findIndex((p) => p.type === 'tool' && p.id === data.callId)
    if (idx < 0) return
    const old = parts[idx] as ToolPart
    const state: ToolPartStateError = {
      status: 'error',
      content: [],
      structured: null,
      error: data.error
    }
    parts[idx] = { ...old, state, time: { ...old.time, completed: ts } }
    this.replaceParts(b.id, parts)
  }

  /**
   * 工具调用被截断事件处理。
   *
   * 与 onToolFailed 的区别：ToolFailed 是工具执行失败（已有 running 态 ToolPart，更新为 error），
   * ToolTruncated 是 LLM 因 max_tokens 截断产生残缺 tool call，工具从未执行（无 ToolStarted 事件，
   * partByMessage 中无对应 ToolPart），需直接创建 error 态 ToolPart。
   *
   * 错误码 'tool_truncated_by_length' 与 ToolFailed 区分，前端渲染视觉与 ToolFailed 一致（error 态）。
   * error.message 直接用后端下发的 reasonDesc（面向用户的中文描述），前端不维护描述翻译逻辑。
   */
  private onToolTruncated(data: ToolTruncatedData): void {
    // 优先用 stepId 路由，回退用 turnId（防御 stepToTurn 未命中）
    const turnId = this.stepToTurn.get(data.stepId) ?? data.turnId
    if (!turnId) return
    const b = this.turnBuilders.get(turnId)
    if (!b) return

    b.addTruncatedTool(data)

    // 直接创建 error 态 ToolPart（onToolStarted 未执行，partByMessage 中无对应 Part）
    const ts = Date.parse(data.timestamp)
    const parts = this.partByMessage.get(b.id) ?? []
    // ponytail: 按 callId 去重，防止重复 apply（初始化重叠 / SSE 重连）创建重复 ToolPart
    if (parts.some((p) => p.type === 'tool' && p.id === data.callId)) return
    const error: ErrorInfo = {
      message: data.reasonDesc,
      code: 'tool_truncated_by_length',
      details: null
    }
    const state: ToolPartStateError = {
      status: 'error',
      content: [],
      structured: null,
      error
    }
    const tp: ToolPart = {
      id: data.callId,
      sessionID: data.sessionId,
      messageId: b.id,
      type: 'tool',
      callId: data.callId,
      tool: data.toolName,
      input: parseTruncatedArguments(data.arguments),
      state,
      time: { created: ts, ran: undefined, completed: ts }
    }
    parts.push(tp)
    this.replaceParts(b.id, parts)
  }

  private onStepEnded(data: StepEndedData): void {
    const turnId = this.stepToTurn.get(data.stepId)
    if (!turnId) return
    const b = this.turnBuilders.get(turnId)
    if (!b) return
    b.accumulateStep(data)
    const part: StepFinishPart = {
      id: `${data.stepId}:finish`,
      sessionID: data.sessionId,
      messageId: b.id,
      type: 'step-finish',
      reason: data.finish,
      cost: data.cost ? (data.cost.total ?? 0) : null,
      tokens: data.tokens
        ? { input: data.tokens.input, output: data.tokens.output, reasoning: data.tokens.reasoning }
        : null
    }
    this.pushPart(b.id, part)
    // step 终结：清空重试状态（重试已成功，step 完成）
    this.currentRetrying = null
  }

  private onStepFailed(data: StepFailedData): void {
    this.stepToTurn.delete(data.stepId)
    // step 终结：清空重试状态（重试耗尽或不可重试错误）
    this.currentRetrying = null
  }

  /**
   * StepRetrying 事件处理：LLM 流式响应失败，advisor 即将自动重试。
   *
   * 行为：
   *   1. 找到当前 step 对应的 turnBuilder
   *   2. 清空该 builder 中正在流式的 text/reasoning Part（未 finalize 的）
   *   3. 记录 retrying 状态供 UI 显示"正在重试（第 N 次）"
   *
   * 不清理：
   *   - 已 finalize 的 Text/Reasoning（之前 step 的内容）
   *   - ToolPart（工具调用结果）
   *
   * 不删除 stepToTurn 映射：重试仍在同一 step 内（stepId 不变），
   * 后续重试产生的 chunk 仍要路由到同一 turnBuilder。
   */
  private onStepRetrying(data: StepRetryingData): void {
    const turnId = this.stepToTurn.get(data.stepId)
    if (!turnId) return
    const builder = this.turnBuilders.get(turnId)
    if (!builder) return
    builder.clearStreamingParts()
    // 同步清理 partByMessage 中未 finalize 的 text/reasoning Part
    // partByMessage 是 UI 实际渲染源（getParts 返回它），仅清 builder.content 不够
    this.clearStreamingPartsFromView(builder.id)
    // 记录重试状态（供 UI 显示"正在重试..."）
    this.currentRetrying = {
      turnId,
      attempt: data.attempt,
      message: data.error.message
    }
  }

  /**
   * 清理指定 messageId 在 partByMessage 中未 finalize 的 text/reasoning Part。
   *
   * Part 视图未 finalize 的判定：time.end === undefined（onTextEnded/onReasoningEnded
   * 才会写入 time.end）。这些是 StepRetrying 触发时仍在流式累积的"半截"内容，
   * 重试后会重新从头生成，故需清掉避免重试后内容重复。
   */
  private clearStreamingPartsFromView(messageId: string): void {
    const parts = this.partByMessage.get(messageId)
    if (!parts || parts.length === 0) return
    const filtered = parts.filter((p) => {
      if (p.type === 'text' || p.type === 'reasoning') {
        // time.end === undefined 表示该 Part 仍在流式累积中，未 finalize
        return p.time?.end !== undefined
      }
      return true
    })
    this.replaceParts(messageId, filtered)
  }

  private onTurnEnded(data: TurnEndedData): void {
    const b = this.turnBuilders.get(data.turnId)
    if (!b) return
    this.turnBuilders.delete(data.turnId)
    this.finalizedTurnIds.add(data.turnId)
    // turn 正常终结前，把所有未收到 ToolSuccess/ToolFailed 的 running 工具降级为 error
    b.truncateRunningTools()
    this.syncTruncatedParts(b.id, data.timestamp)
    this.messages.push(b.buildTurn(data))
    this.cleanupStepToTurn(data.turnId)
    // turn 终结：清空重试状态
    this.currentRetrying = null
  }

  private onTurnFailed(data: TurnFailedData): void {
    const existing = this.turnBuilders.get(data.turnId)
    if (existing) {
      this.turnBuilders.delete(data.turnId)
    }
    this.finalizedTurnIds.add(data.turnId)
    // ChatGPT 风格：仅在 turn 已生成部分内容时才 finalize 消息（保留已输出内容 + 错误标记）。
    // 首轮就失败的 turn（builder 为空 / 无任何 step 内容）不 push 空 AssistantMessage，
    // 错误仅通过 lastError banner（InputBar 上方）展示，避免"空错误消息充当最新消息"。
    if (existing && existing.hasContent()) {
      // turn 异常终结前，把所有未收到 ToolSuccess/ToolFailed 的 running 工具降级为 error
      existing.truncateRunningTools()
      this.syncTruncatedParts(existing.id, data.timestamp)
      this.messages.push(existing.buildError(data))
    }
    this.cleanupStepToTurn(data.turnId)
    // turn 终结：清空重试状态
    this.currentRetrying = null
  }

  /**
   * 同步 partByMessage 中所有 running 态的 ToolPart 为 error 态。
   *
   * 与 AssistantMessageBuilder.truncateRunningTools 配套——后者只更新消息内容层 content，
   * 此方法同步 Part 视图层 partByMessage，确保 ToolShell 立即停止转圈动画。
   * 错误码与文案与后端 ToolResultCode.TRUNCATED_BY_TURN_END（code=tool_truncated_by_turn_end）严格对齐。
   */
  private syncTruncatedParts(messageId: string, timestamp: string): void {
    const parts = this.partByMessage.get(messageId)
    if (!parts || parts.length === 0) return
    const error: ErrorInfo = {
      message: 'turn 终结时工具未完成',
      code: 'tool_truncated_by_turn_end',
      details: null
    }
    const ts = Date.parse(timestamp)
    let changed = false
    for (let i = 0; i < parts.length; i++) {
      const p = parts[i]
      if (p.type === 'tool' && p.state.status === 'running') {
        const old = p as ToolPart
        const state: ToolPartStateError = {
          status: 'error',
          content: [],
          structured: null,
          error
        }
        parts[i] = { ...old, state, time: { ...old.time, completed: ts } }
        changed = true
      }
    }
    if (changed) {
      this.replaceParts(messageId, parts)
    }
  }

  /** 清理指定 turnId 关联的所有 stepToTurn 映射 */
  private cleanupStepToTurn(turnId: string): void {
    for (const [stepId, tid] of this.stepToTurn) {
      if (tid === turnId) {
        this.stepToTurn.delete(stepId)
      }
    }
  }

  private onCompactionEnded(data: CompactionEndedData): void {
    const part: CompactionPart = {
      id: data.compactionId,
      sessionID: data.sessionId,
      // 归属 message：auto 压缩嵌入 assistant 时指向 assistant 消息 id；手动压缩指向
      // CompactionMessage.id（msg_xxx），与 MessageItem.vue 调用 getParts(props.message.id) 对齐
      messageId: data.compactionId,
      type: 'compaction',
      reason: data.reason,
      summary: data.text
    }
    // auto 压缩（携带 stepId）：把压缩条嵌入 assistant 消息内，位于触发 step 内容之前
    if (data.stepId) {
      const turnId = this.stepToTurn.get(data.stepId)
      const b = turnId ? this.turnBuilders.get(turnId) : undefined
      if (b) {
        const parts = this.partByMessage.get(b.id) ?? []
        // 定位触发 step 的 step-start part，压缩条插在其后（即该 step 的 text/tool 内容之前）。
        // 理论必命中：后端压缩在 onStepStart 内触发，StepStarted 已先于压缩事件到达。
        const stepStartIdx = parts.findIndex((p) => p.type === 'step-start' && p.id === data.stepId)
        const insertAt = stepStartIdx >= 0 ? stepStartIdx + 1 : parts.length
        parts.splice(insertAt, 0, { ...part, messageId: b.id })
        this.replaceParts(b.id, parts)
        return
      }
    }
    // 手动压缩（无 stepId）或 step 路由失败：独立 CompactionMessage
    const msg: CompactionMessage = {
      type: 'compaction',
      id: data.compactionId,
      createdAt: data.timestamp,
      reason: data.reason,
      summary: data.text,
      tailStartSeq: data.tailStartSeq,
      turnId: data.turnId,
      metadata: null
    }
    this.messages.push(msg)
    this.pushPart(data.compactionId, part)
  }

  /**
   * 压缩失败：不投影为消息，仅闭合事件流语义。
   *
   * 与后端 SessionProjector 行为一致——CompactionFailed 仅与 CompactionStarted 配对，
   * 不在历史对话中插入"压缩失败"消息气泡。错误提示由 session store 捕获事件后通过
   * message.error 显示（错误码区分 COMPACT_SKIPPED / COMPACT_FAILED）。
   *
   * ponytail: 此处保持空实现，由上层 store 做差异化提示。
   */
  private onCompactionFailed(_data: CompactionFailedData): void {
    // no-op：不投影为消息
  }

  /** 推一个新 Part 到指定 message（不可变替换，触发 Vue 响应式更新） */
  private pushPart(messageId: string, part: Part): void {
    const parts = this.partByMessage.get(messageId) ?? []
    parts.push(part)
    this.replaceParts(messageId, parts)
  }

  /**
   * 不可变替换指定 message 的 Part 列表。
   *
   * 性能优化：projector 内部的 partByMessage 非响应式，Vue 通过 streamingTick 触发 getParts 重新调用，
   * 因此 Map 可原地 set，无需新建 Map（原实现每次 new Map 造成 O(n) 拷贝开销）。
   * 保留数组浅拷贝（[...parts]）保持不可变性，让消费者通过引用比较识别变化。
   */
  private replaceParts(messageId: string, parts: Part[]): void {
    this.partByMessage.set(messageId, [...parts])
  }

  // ============ Ask 事件路由（权限询问 / 用户问题询问） ============

  /**
   * 路由权限/用户问题询问事件到对应 ToolPart，置为 asking 状态。
   *
   * 路由策略（按 askKind 区分，因后端 UserQuestionAsked 未携带 callId）：
   * - PermissionAsked：按 data.callId 在 Part 树中查找 ToolPart（含 subagent 递归）
   * - UserQuestionAsked：按 childSessionId 找到对应作用域（main=顶层，sub=SubagentPart.children），
   *   再找 tool='AskUserQuestion' 且 state.status='running' 的 ToolPart
   *
   * 找不到则暂存到 pendingAsksByCallId（SSE 乱序兜底），onToolStarted 时回填。
   *
   * ponytail: UserQuestionAsked 不按 callId 路由——后端事件未携带此字段（仅 PermissionAsked 有）。
   * AskUserQuestion 工具阻塞串行，同一作用域内同时只有一个 running 的 AskUserQuestion ToolPart，
   * 故按 tool='AskUserQuestion' + running 查找不会歧义。
   */
  private routeAskEvent(data: PermissionAskedData | UserQuestionAskedData, childSessionId: string | null): void {
    const isUserQuestion = 'questionsJson' in data
    const toolPart = isUserQuestion
      ? this.findAskUserQuestionPart(childSessionId)
      : this.findToolPartByCallId((data as PermissionAskedData).callId)
    if (!toolPart) {
      // ponytail: ask 事件先于 ToolStarted 到达（SSE 乱序兜底），暂存等回填
      const key = isUserQuestion ? (data as UserQuestionAskedData).stepId : (data as PermissionAskedData).callId
      this.pendingAsksByCallId.set(key, { data, childSessionId })
      return
    }
    this.applyAskToToolPart(toolPart, data, childSessionId)
  }

  /**
   * 按 callId 在当前 Part 树中查找 ToolPart。
   * 搜索范围：所有 partByMessage 的 Part 列表（含 streaming + finalized），含 SubagentPart.children 递归。
   */
  private findToolPartByCallId(callId: string): ToolPart | null {
    for (const parts of this.partByMessage.values()) {
      const found = this.findToolPartInParts(parts, callId)
      if (found) return found
    }
    return null
  }

  /** 递归在 Part 列表中按 callId 查找 ToolPart（含 SubagentPart.children 递归） */
  private findToolPartInParts(parts: Part[], callId: string): ToolPart | null {
    for (const p of parts) {
      if (p.type === 'tool' && p.callId === callId) return p
      if (p.type === 'subagent') {
        const found = this.findToolPartInParts(p.children, callId)
        if (found) return found
      }
    }
    return null
  }

  /**
   * 查找 tool='AskUserQuestion' 且 state.status='running' 的 ToolPart（UserQuestionAsked 路由用）。
   * @param childSessionId null=main agent（在顶层 Part 找）；非 null=subagent（在对应 SubagentPart.children 找）
   */
  private findAskUserQuestionPart(childSessionId: string | null): ToolPart | null {
    for (const parts of this.partByMessage.values()) {
      if (childSessionId === null) {
        const found = this.findAskUserQuestionInParts(parts)
        if (found) return found
      } else {
        for (const p of parts) {
          if (p.type === 'subagent' && p.childSessionId === childSessionId) {
            const found = this.findAskUserQuestionInParts(p.children)
            if (found) return found
          }
        }
      }
    }
    return null
  }

  /** 在 Part 列表顶层找 tool='AskUserQuestion' 且 running 的 ToolPart（不递归 subagent，已按 childSessionId 路由） */
  private findAskUserQuestionInParts(parts: Part[]): ToolPart | null {
    for (const p of parts) {
      if (p.type === 'tool' && p.tool === ASK_USER_QUESTION_TOOL_NAME && p.state.status === 'running') return p
    }
    return null
  }

  /**
   * 把 ask 数据写入 ToolPart.state，置为 asking 状态。
   *
   * ponytail: callId/toolName 对 UserQuestionAsked 不在事件 data 中——
   * callId 取 ToolPart.callId（事件未携带但 ToolPart 已有），toolName 取 ToolPart.tool（'AskUserQuestion'）。
   * questions 从 questionsJson JSON.parse 得到（与 useUserQuestion.parseQuestions 同逻辑）。
   *
   * 支持嵌套：subagent 场景下 ToolPart 在 SubagentPart.children 中，递归更新并做不可变替换触发 Vue 响应式。
   * ponytail: 不更新 SubagentPartBuilder.children——asking 态持续到 ToolSuccess/ToolFailed 到达，
   * 期间 AskUserQuestion 工具阻塞无其他 subagent 事件，refreshSubagentPart 不会覆盖。
   */
  private applyAskToToolPart(
    toolPart: ToolPart,
    data: PermissionAskedData | UserQuestionAskedData,
    childSessionId: string | null
  ): void {
    const isUserQuestion = 'questionsJson' in data
    const askKind: 'permission' | 'user_question' = isUserQuestion ? 'user_question' : 'permission'
    const newState: ToolPartStateAsking = {
      status: 'asking',
      askKind,
      askId: data.askId,
      callId: toolPart.callId,
      childSessionId,
      toolName: isUserQuestion ? toolPart.tool : (data as PermissionAskedData).toolName,
      inputJson: isUserQuestion ? undefined : (data as PermissionAskedData).inputJson,
      questions: isUserQuestion ? this.parseQuestionsJson((data as UserQuestionAskedData).questionsJson) : undefined,
      createdAt: data.timestamp
    }
    // 递归更新 Part 树中的 ToolPart（含 SubagentPart.children 嵌套），不可变替换触发 Vue 响应式
    const parts = this.partByMessage.get(toolPart.messageId) ?? []
    if (this.updateToolPartStateInParts(parts, toolPart.callId, newState)) {
      this.replaceParts(toolPart.messageId, parts)
    }
  }

  /** 递归在 Part 列表中按 callId 更新 ToolPart.state（含 SubagentPart.children 嵌套） */
  private updateToolPartStateInParts(parts: Part[], callId: string, newState: ToolPartStateAsking): boolean {
    for (let i = 0; i < parts.length; i++) {
      const p = parts[i]
      if (p.type === 'tool' && p.callId === callId) {
        parts[i] = { ...p, state: newState }
        return true
      }
      if (p.type === 'subagent') {
        if (this.updateToolPartStateInParts(p.children, callId, newState)) {
          // 不可变替换 SubagentPart（含 children 浅拷贝）触发 Vue 响应式
          parts[i] = { ...p, children: [...p.children] }
          return true
        }
      }
    }
    return false
  }

  /**
   * 将 UserQuestionAskedData.questionsJson 解析为 UserQuestionItem[]。
   * 与 useUserQuestion.parseQuestions 同逻辑（结构校验由后端 AskUserQuestionTool 保证，前端做最小防御）。
   */
  private parseQuestionsJson(questionsJson: string): UserQuestionItem[] {
    try {
      const parsed = JSON.parse(questionsJson)
      if (!Array.isArray(parsed)) return []
      return parsed as UserQuestionItem[]
    } catch {
      console.error('[SessionProjector] 解析 questionsJson 失败:', questionsJson)
      return []
    }
  }

  // ============ Subagent 事件路由 ============

  /**
   * 路由 subagent 事件到对应 SubagentPartBuilder。
   *
   * TurnStarted → 创建 SubagentPart + builder（从 pendingAgentCalls 中找到对应父 turn）
   * TurnEnded/TurnFailed → finalize SubagentPart
   * 其他事件 → 委托给 builder 处理
   */
  private routeSubagentEvent(
    childSessionId: string,
    type: string,
    data: SessionEventData
  ): void {
    // 子 session TurnStarted：创建 builder + SubagentPart（subagent 生命周期的起点）
    if (type === EventType.TURN_STARTED) {
      this.onSubagentTurnStarted(childSessionId, data as unknown as TurnStartedData)
      return
    }

    const builder = this.subagentBuilders.get(childSessionId)
    if (!builder) return

    if (type === EventType.TURN_ENDED) {
      builder.onTurnEnded(data as unknown as TurnEndedData)
      this.finalizeSubagent(childSessionId)
      return
    }
    if (type === EventType.TURN_FAILED) {
      builder.onTurnFailed(data as unknown as TurnFailedData)
      this.finalizeSubagent(childSessionId)
      return
    }

    // 委托给 builder 处理 step 内事件
    switch (type) {
      case EventType.STEP_STARTED:
        builder.onStepStarted(data as unknown as StepStartedData)
        break
      case EventType.STEP_ENDED:
        builder.onStepEnded(data as unknown as StepEndedData)
        break
      case EventType.STEP_FAILED:
        builder.onStepFailed(data as unknown as StepFailedData)
        break
      case EventType.TEXT_DELTA:
        builder.onTextDelta(data as unknown as TextDeltaData)
        break
      case EventType.TEXT_ENDED:
        builder.onTextEnded(data as unknown as TextEndedData)
        break
      case EventType.REASONING_STARTED:
        builder.onReasoningStarted(data as unknown as ReasoningStartedData)
        break
      case EventType.REASONING_DELTA:
        builder.onReasoningDelta(data as unknown as ReasoningDeltaData)
        break
      case EventType.REASONING_ENDED:
        builder.onReasoningEnded(data as unknown as ReasoningEndedData)
        break
      case EventType.TOOL_STARTED:
        builder.onToolStarted(data as unknown as ToolStartedData)
        break
      case EventType.TOOL_SUCCESS:
        builder.onToolSuccess(data as unknown as ToolSuccessData)
        break
      case EventType.TOOL_FAILED:
        builder.onToolFailed(data as unknown as ToolFailedData)
        break
      default:
        break
    }

    // 每次 subagent 事件后刷新父 turn 的 partByMessage
    this.refreshSubagentPart(builder)
  }

  /** 子 session TurnStarted：创建 SubagentPart + builder（subagent 生命周期的起点） */
  private onSubagentTurnStarted(
    childSessionId: string,
    data: TurnStartedData
  ): void {
    // 幂等防御：增量续传重复回放时跳过
    if (this.subagentBuilders.has(childSessionId)) return

    // 找到对应的 "Agent" 工具调用确定父 turnId
    // parentInfo 随事件自携带（live + 历史回放均有），无需 fallback
    const pi = data.parentInfo!
    const agentName = pi.agentName || data.agent || 'Agent'
    const task = pi.task || ''
    const depth = pi.depth ?? 1
    const parentTurnId = pi.parentTurnId

    // 获取父 AssistantMessage.id（msg_xxx）作为 partByMessage 的 key
    // ponytail: partByMessage 的 key 必须用 AssistantMessage.id（msg_xxx），与 MessageItem.vue
    // 调用 getParts(props.message.id) 对齐——之前用 turnId 作 key 导致 subagent Part 查不到
    const parentBuilder = this.turnBuilders.get(parentTurnId)
    if (!parentBuilder) return
    const parentMessageId = parentBuilder.id

    // 清理对应的 pending 记录
    for (const [callId, pending] of this.pendingAgentCalls) {
      if (pending.turnId === parentTurnId) {
        this.pendingAgentCalls.delete(callId)
        break
      }
    }

    const ts = Date.parse(data.timestamp)
    const builder = new SubagentPartBuilder(
      childSessionId,
      agentName,
      task,
      depth,
      parentMessageId,
      ts,
      data.sessionId
    )
    this.subagentBuilders.set(childSessionId, builder)

    // 创建 SubagentPart 并推入父 message 的 parts
    const part: SubagentPart = builder.toPart()
    this.pushPart(parentMessageId, part)
  }

  /** Subagent 结束（成功/失败）：刷新父 parts 并清理 builder */
  private finalizeSubagent(childSessionId: string): void {
    const builder = this.subagentBuilders.get(childSessionId)
    if (!builder) return
    this.subagentBuilders.delete(childSessionId)
    this.refreshSubagentPart(builder)
  }

  /** 用 builder 的最新状态刷新父 message 中的 SubagentPart */
  private refreshSubagentPart(builder: SubagentPartBuilder): void {
    const parts = this.partByMessage.get(builder.parentMessageId) ?? []
    const idx = parts.findIndex(
      (p) => p.type === 'subagent' && (p as SubagentPart).childSessionId === builder.childSessionId
    )
    const updated = builder.toPart()
    if (idx >= 0) {
      parts[idx] = updated
    } else {
      parts.push(updated)
    }
    this.replaceParts(builder.parentMessageId, parts)
  }
}

// ============ 历史回放 Part 反向构建 ============

/**
 * 从 AssistantMessage.content 反向构建 Part 视图（initFromTurns 用）。
 *
 * 流式 SSE 路径中 Part 由事件流实时累积；REST 加载的历史 turn 已是 finalize 状态，
 * 直接从 content 反向构建简化 Part 视图即可（缺少 step-start/step-finish，UI 已过滤）。
 *
 * 类型判定：通过 type 判别字段区分 AssistantTool / AssistantReasoning / AssistantText。
 * ponytail: ToolState 和 ToolPartState 字段完全一致，直接 as 断言复用。
 */
function buildPartsFromAssistantMessage(msg: AssistantMessage, sessionId: string): Part[] {
  const parts: Part[] = []
  const startTs = Date.parse(msg.createdAt)
  const endTs = msg.completedAt ? Date.parse(msg.completedAt) : startTs
  // ponytail: partByMessage 的 key 用 AssistantMessage.id（msg_xxx），与 MessageItem.vue
  // 调用 getParts(props.message.id) 对齐——之前用 turnId 作 key 导致前端查不到 part，AI 消息空白
  for (const c of msg.content) {
    if (c.type === 'tool') {
      const tool = c
      // ponytail: pending 工具无 structured/对象型 input/无 content，历史回放无可显示内容。
      // 理论上不应出现在已 finalize 的 turn 中（turn 完成时工具至少进入 running）。
      // 跳过后 TS 自动将 tool.state 收窄为 Running|Completed|Error，三者都有 structured 字段。
      if (tool.state.status === 'pending') continue
      // Agent 工具调用 → 构造 SubagentPart（而非 ToolPart），确保历史回放样式与 SSE 实时一致
      if (tool.name === AGENT_TOOL_NAME) {
        const structured = tool.state.structured as { kind?: unknown; childSessionId?: unknown; agentName?: unknown } | null
        const childSessionId = (structured?.kind === 'agent' && typeof structured.childSessionId === 'string')
          ? structured.childSessionId
          : ''
        const agentName = (structured?.kind === 'agent' && typeof structured.agentName === 'string')
          ? structured.agentName
          : 'Agent'
        const input = tool.input as Record<string, unknown> | undefined
        const task = (input?.prompt as string) || (input?.description as string) || ''
        const subState = tool.state.status === 'completed' ? 'completed'
          : tool.state.status === 'error' ? 'error' : 'running'
        parts.push({
          id: tool.id,
          sessionID: sessionId,
          messageId: msg.id,
          type: 'subagent',
          childSessionId,
          agentName,
          task,
          depth: 1,
          state: subState,
          error: subState === 'error' ? (tool.state as unknown as { error: ErrorInfo }).error : undefined,
          children: [],
          time: {
            start: Date.parse(tool.createdAt),
            end: tool.completedAt ? Date.parse(tool.completedAt) : undefined
          }
        })
        continue
      }
      parts.push({
        id: tool.id,
        sessionID: sessionId,
        messageId: msg.id,
        type: 'tool',
        callId: tool.id,
        tool: tool.name,
        input: tool.input,
        state: tool.state as unknown as ToolPartStateCompleted,
        time: {
          created: Date.parse(tool.createdAt),
          ran: tool.ranAt ? Date.parse(tool.ranAt) : undefined,
          completed: tool.completedAt ? Date.parse(tool.completedAt) : undefined
        }
      })
    } else if (c.type === 'reasoning') {
      const reasoning = c
      // 优先用 reasoning 自身的时间戳（后端持久化的 startedAt/endedAt），缺失时回退到 msg 时间
      const rStart = reasoning.startedAt ? Date.parse(reasoning.startedAt) : startTs
      const rEnd = reasoning.endedAt ? Date.parse(reasoning.endedAt) : endTs
      parts.push({
        id: reasoning.id,
        sessionID: sessionId,
        messageId: msg.id,
        type: 'reasoning',
        text: reasoning.text,
        time: { start: rStart, end: rEnd }
      })
    } else {
      const text = c
      parts.push({
        id: text.id,
        sessionID: sessionId,
        messageId: msg.id,
        type: 'text',
        text: text.text,
        time: { start: startTs, end: endTs }
      })
    }
  }
  return parts
}

// ============ 内部 Builder ============

/**
 * AssistantMessage 构建器（turn 级累积模式）。
 *
 * 一个 turn 内可能包含多个 step（工具调用递归触发的多次 LLM 调用），所有 step 的内容（文本/推理/工具）
 * 聚合到同一 builder，cost/tokens/finish/snapshot 跨 step 累加。turn 终结（TurnEnded/TurnFailed）时 finalize。
 */
class AssistantMessageBuilder {
  /** AssistantMessage.id（msg_xxx），外部用作 partByMessage 的 key */
  readonly id: string
  private readonly turnId: string
  private readonly createdAt: string
  private readonly agent: string | null
  private readonly model: ModelSelector | null
  private readonly content: AssistantContent[] = []
  /** textId → AssistantText 索引（用于 live delta 追加） */
  private readonly textIndex = new Map<string, AssistantText>()
  /** reasoningId -> AssistantReasoning 索引（用于 live delta 追加） */
  private readonly reasoningIndex = new Map<string, AssistantReasoning>()
  /** reasoningId -> startedAt ISO 字符串（ReasoningStarted 建立，appendReasoningDelta 首次创建 content 时消费） */
  private readonly reasoningStartedAt = new Map<string, string>()
  /** 已定稿的 textId 集合（TextEnded 后标记，防御过期 TextDelta 污染） */
  private readonly finalizedTextIds = new Set<string>()
  /** 已定稿的 reasoningId 集合（ReasoningEnded 后标记，防御过期 ReasoningDelta 污染） */
  private readonly finalizedReasoningIds = new Set<string>()
  /** 跨 step 累加：cost */
  private accumulatedCost: Cost | null = null
  /** 跨 step 累加：tokens */
  private accumulatedTokens: TokenUsage | null = null
  /** 最后一个 step 的 finish reason（turn 内最后一次 LLM 调用的完成原因作为整体 finish） */
  private lastFinish: FinishReason | null = null

  constructor(id: string, turnId: string, createdAt: string, agent: string | null, model: ModelSelector | null) {
    this.id = id
    this.turnId = turnId
    this.createdAt = createdAt
    this.agent = agent
    this.model = model
  }

  /** live delta：追加文本到临时的 AssistantText */
  appendTextDelta(textId: string, delta: string): void {
    if (this.finalizedTextIds.has(textId)) return
    let text = this.textIndex.get(textId)
    if (!text) {
      text = { type: 'text', id: textId, text: '' }
      this.content.push(text)
      this.textIndex.set(textId, text)
    }
    text.text += delta
  }

  /** durable：用完整文本替换临时的 AssistantText */
  finalizeText(textId: string, fullText: string): void {
    this.finalizedTextIds.add(textId)
    const existing = this.textIndex.get(textId)
    if (existing) {
      existing.text = fullText
    } else {
      const text: AssistantText = { type: 'text', id: textId, text: fullText }
      this.content.push(text)
      this.textIndex.set(textId, text)
    }
  }

  /** live delta：追加文本到临时的 AssistantReasoning */
  appendReasoningDelta(reasoningId: string, delta: string): void {
    if (this.finalizedReasoningIds.has(reasoningId)) return
    let reasoning = this.reasoningIndex.get(reasoningId)
    if (!reasoning) {
      const startedAt = this.reasoningStartedAt.get(reasoningId)
      reasoning = { type: 'reasoning', id: reasoningId, text: '', startedAt }
      this.content.push(reasoning)
      this.reasoningIndex.set(reasoningId, reasoning)
    }
    reasoning.text += delta
  }

  /** durable：用完整文本替换临时的 AssistantReasoning，并填充 endedAt */
  finalizeReasoning(reasoningId: string, fullText: string, endedAtIso: string): void {
    this.finalizedReasoningIds.add(reasoningId)
    this.reasoningStartedAt.delete(reasoningId)
    const existing = this.reasoningIndex.get(reasoningId)
    if (existing) {
      existing.text = fullText
      existing.endedAt = endedAtIso
    } else {
      const reasoning: AssistantReasoning = { type: 'reasoning', id: reasoningId, text: fullText, endedAt: endedAtIso }
      this.content.push(reasoning)
      this.reasoningIndex.set(reasoningId, reasoning)
    }
  }

  /** ReasoningStarted：记录 startedAt，供 appendReasoningDelta 首次创建 content 时填入 */
  startReasoning(reasoningId: string, startedAtIso: string): void {
    this.reasoningStartedAt.set(reasoningId, startedAtIso)
  }

  /** 添加工具调用（running 状态），由 onToolStarted 调用 */
  addTool(data: ToolStartedData): void {
    // ponytail: 按 callId 去重，防止重复 apply 创建重复工具
    if (this.findToolIndex(data.callId) >= 0) return
    const state: ToolStateRunning = {
      status: 'running',
      structured: null,
      content: []
    }
    const tool: AssistantTool = {
      type: 'tool',
      id: data.callId,
      name: data.tool,
      provider: data.provider,
      input: data.input,
      state,
      createdAt: data.timestamp,
      ranAt: data.timestamp,
      completedAt: null,
      prunedAt: null
    }
    this.content.push(tool)
  }

  /** 完成 tool（completed 状态），由 onToolSuccess 调用 */
  completeTool(data: ToolSuccessData): void {
    const idx = this.findToolIndex(data.callId)
    if (idx < 0) return
    const old = this.content[idx] as AssistantTool
    const result = data.result
    const state: ToolStateCompleted = {
      status: 'completed',
      content: result.content,
      outputPaths: result.outputPaths,
      structured: result.structured
    }
    this.content[idx] = { ...old, state, completedAt: data.timestamp }
  }

  /** 失败 tool（error 状态），由 onToolFailed 调用 */
  failTool(data: ToolFailedData): void {
    const idx = this.findToolIndex(data.callId)
    if (idx < 0) return
    const old = this.content[idx] as AssistantTool
    const state: ToolStateError = {
      status: 'error',
      content: [],
      structured: null,
      error: data.error
    }
    this.content[idx] = { ...old, state, completedAt: data.timestamp }
  }

  /**
   * 添加被截断的 tool call（直接以 error 状态创建），由 onToolTruncated 调用。
   *
   * 与 failTool 的区别：failTool 是把已存在的 running 态工具更新为 error；
   * addTruncatedTool 是工具从未执行（无 ToolStarted），直接以 error 态创建 AssistantTool。
   * 错误码 'tool_truncated_by_length'，与 ToolFailed 的错误码区分。
   * error.message 用后端下发的 reasonDesc（面向用户的中文描述）。
   */
  addTruncatedTool(data: ToolTruncatedData): void {
    // ponytail: 按 callId 去重，防止重复 apply 创建重复工具
    if (this.findToolIndex(data.callId) >= 0) return
    const error: ErrorInfo = {
      message: data.reasonDesc,
      code: 'tool_truncated_by_length',
      details: null
    }
    const state: ToolStateError = {
      status: 'error',
      content: [],
      structured: null,
      error
    }
    const tool: AssistantTool = {
      type: 'tool',
      id: data.callId,
      name: data.toolName,
      provider: null,
      input: parseTruncatedArguments(data.arguments),
      state,
      createdAt: data.timestamp,
      ranAt: null,
      completedAt: data.timestamp,
      prunedAt: null
    }
    this.content.push(tool)
  }

  /**
   * 把所有 running 态的 AssistantTool 降级为 error 态。
   *
   * 与后端 SessionProjector.truncateRunningTools 对齐——turn 终结时若仍有未收到
   * ToolSuccess/ToolFailed 事件的工具（如 subagent 崩溃、turn 异常终结），降级为 error，
   * 错误码 tool_truncated_by_turn_end，避免前端 ToolPart 永久转圈。
   *
   * ponytail: 此方法只更新 content（消息内容层），Part 视图层由调用方
   * (onTurnEnded/onTurnFailed) 通过 syncTruncatedParts 单独同步 partByMessage。
   */
  truncateRunningTools(): void {
    const error: ErrorInfo = {
      message: 'turn 终结时工具未完成',
      code: 'tool_truncated_by_turn_end',
      details: null
    }
    for (let i = 0; i < this.content.length; i++) {
      const c = this.content[i]
      if (c.type === 'tool' && c.state.status === 'running') {
        const old = c as AssistantTool
        const state: ToolStateError = {
          status: 'error',
          content: [],
          structured: null,
          error
        }
        this.content[i] = { ...old, state }
      }
    }
  }

  /**
   * 累积 step 结束信息（不 finalize）。
   *
   * turn=message 模型下，一个 turn 内可能多次调用此方法（多 step），cost/tokens 累加，
   * finish 取最后一次（最后一次 LLM 调用的状态作为整体 turn 的状态）。
   */
  accumulateStep(data: StepEndedData): void {
    this.accumulatedCost = addCost(this.accumulatedCost, data.cost)
    this.accumulatedTokens = addTokens(this.accumulatedTokens, data.tokens)
    this.lastFinish = data.finish as FinishReason
  }

  /** 构建流式中的 AssistantMessage（未 finalize） */
  toMessage(): AssistantMessage {
    return {
      type: 'assistant',
      id: this.id,
      turnId: this.turnId,
      createdAt: this.createdAt,
      metadata: null,
      completedAt: null,
      agent: this.agent,
      model: this.model,
      content: [...this.content],
      finish: this.lastFinish,
      // 流式中 turn 尚未终结，endReason 恒为 null
      endReason: null,
      cost: this.accumulatedCost,
      tokens: this.accumulatedTokens,
      error: null
    }
  }

  /** finalize：TurnEnded 时构建完整 AssistantMessage（携带跨 step 累积的 cost/tokens/finish） */
  buildTurn(data: TurnEndedData): AssistantMessage {
    return {
      type: 'assistant',
      id: this.id,
      turnId: this.turnId,
      createdAt: this.createdAt,
      metadata: null,
      completedAt: data.timestamp,
      agent: this.agent,
      model: this.model,
      content: [...this.content],
      finish: this.lastFinish,
      endReason: data.endReason,
      cost: this.accumulatedCost,
      tokens: this.accumulatedTokens,
      error: null
    }
  }

  /** finalize：TurnFailed 时构建带错误的 AssistantMessage（保留已累积的 cost/tokens 用于显示） */
  buildError(data: TurnFailedData): AssistantMessage {
    return {
      type: 'assistant',
      id: this.id,
      turnId: this.turnId,
      createdAt: this.createdAt,
      metadata: null,
      completedAt: data.timestamp,
      agent: this.agent,
      model: this.model,
      content: [...this.content],
      finish: 'error',
      endReason: null,
      cost: this.accumulatedCost,
      tokens: this.accumulatedTokens,
      error: data.error
    }
  }

  /**
   * 判断当前 turn 是否已生成任何内容（文本 / 工具调用 / reasoning）。
   * 用于 onTurnFailed 决定是否 finalize 一条 AssistantMessage：
   * - 有内容：保留已输出内容并附加 error 标记，让用户看到部分结果。
   * - 无内容：不 push 空消息，避免"空错误消息充当最新消息"。
   */
  hasContent(): boolean {
    return this.content.length > 0
  }

  /**
   * 清空当前 step 中正在流式的 text/reasoning Part（未 finalize 的）。
   *
   * 用于 StepRetrying 事件：advisor 在自动重试前推送，前端据此清空当前 step 已累积的
   * text/reasoning chunk，避免重试后内容重复。已 finalize 的 Part（durable 的 ToolCall、
   * 已完成的 Text 等）不受影响。
   */
  clearStreamingParts(): void {
    // 收集需要移除的 Part（未 finalize 的 text 和 reasoning）
    const toRemove: AssistantText[] = []
    const toRemoveReasoning: AssistantReasoning[] = []
    for (const part of this.content) {
      // 通过 type 判别字段区分 reasoning / text（tool 不属于 streaming parts）
      if (part.type === 'reasoning') {
        const reasoning = part
        if (!this.finalizedReasoningIds.has(reasoning.id)) {
          toRemoveReasoning.push(reasoning)
        }
      } else if (part.type === 'text') {
        const text = part
        if (!this.finalizedTextIds.has(text.id)) {
          toRemove.push(text)
        }
      }
    }
    // 从 content 数组移除
    for (const t of toRemove) {
      const idx = this.content.indexOf(t)
      if (idx >= 0) this.content.splice(idx, 1)
      this.textIndex.delete(t.id)
    }
    for (const r of toRemoveReasoning) {
      const idx = this.content.indexOf(r)
      if (idx >= 0) this.content.splice(idx, 1)
      this.reasoningIndex.delete(r.id)
    }
  }

  private findToolIndex(callId: string): number {
    for (let i = 0; i < this.content.length; i++) {
      const c = this.content[i]
      if (c.type === 'tool' && c.id === callId) {
        return i
      }
    }
    return -1
  }
}

/**
 * Subagent Part 构建器——管理 SubagentPart 的 children Parts 列表。
 *
 * 类似 AssistantMessageBuilder 的 Part 构建逻辑，但输出到 SubagentPart.children
 * 而非 AssistantMessage.content。不维护 AssistantContent（message model 层面
 * subagent 的工具调用已在父 AssistantMessageBuilder 中通过 addTool 记录）。
 */
class SubagentPartBuilder {
  readonly childSessionId: string
  readonly agentName: string
  readonly task: string
  readonly depth: number
  /** 父 AssistantMessage.id（msg_xxx），用作 partByMessage 的 key */
  readonly parentMessageId: string
  private readonly sessionId: string
  private readonly startTs: number

  private children: Part[] = []
  /** reasoningId → index in children */
  private readonly reasoningIdx = new Map<string, number>()
  /** textId → index in children */
  private readonly textIdx = new Map<string, number>()
  /** callId → index in children */
  private readonly toolIdx = new Map<string, number>()

  private state: 'running' | 'completed' | 'error' = 'running'
  private error: ErrorInfo | undefined
  private endTs: number | undefined

  constructor(
    childSessionId: string,
    agentName: string,
    task: string,
    depth: number,
    parentMessageId: string,
    startTs: number,
    sessionId: string
  ) {
    this.childSessionId = childSessionId
    this.agentName = agentName
    this.task = task
    this.depth = depth
    this.parentMessageId = parentMessageId
    this.startTs = startTs
    this.sessionId = sessionId
  }

  /** 构建 SubagentPart（每次事件后调用，返回最新快照） */
  toPart(): SubagentPart {
    return {
      id: `subagent:${this.childSessionId}`,
      sessionID: this.sessionId,
      messageId: this.parentMessageId,
      type: 'subagent',
      childSessionId: this.childSessionId,
      agentName: this.agentName,
      task: this.task,
      depth: this.depth,
      state: this.state,
      error: this.error,
      children: [...this.children],
      time: { start: this.startTs, end: this.endTs }
    }
  }

  onStepStarted(_data: StepStartedData): void {
    // subagent step 不创建 StepStartPart（UI 不显示 step 边界）
  }

  onStepEnded(_data: StepEndedData): void {
    // subagent step 不创建 StepFinishPart
  }

  onStepFailed(_data: StepFailedData): void {
    // 同顶层：step 失败不 finalize subagent
  }

  onTextDelta(data: TextDeltaData): void {
    const ts = Date.parse(data.timestamp)
    let i = this.textIdx.get(data.textId)
    if (i === undefined) {
      const tp: TextPart = {
        id: data.textId,
        sessionID: data.sessionId,
        messageId: this.parentMessageId,
        type: 'text',
        text: data.delta,
        time: { start: ts }
      }
      this.children.push(tp)
      this.textIdx.set(data.textId, this.children.length - 1)
    } else {
      const tp = this.children[i] as TextPart
      tp.text += data.delta
    }
  }

  onTextEnded(data: TextEndedData): void {
    const ts = Date.parse(data.timestamp)
    const i = this.textIdx.get(data.textId)
    const tp: TextPart = {
      id: data.textId,
      sessionID: data.sessionId,
      messageId: this.parentMessageId,
      type: 'text',
      text: data.text,
      time: { start: ts, end: ts }
    }
    if (i !== undefined) {
      this.children[i] = tp
    } else {
      this.children.push(tp)
      this.textIdx.set(data.textId, this.children.length - 1)
    }
  }

  onReasoningStarted(data: ReasoningStartedData): void {
    const ts = Date.parse(data.timestamp)
    const rp: ReasoningPart = {
      id: data.reasoningId,
      sessionID: data.sessionId,
      messageId: this.parentMessageId,
      type: 'reasoning',
      text: '',
      time: { start: ts }
    }
    this.children.push(rp)
    this.reasoningIdx.set(data.reasoningId, this.children.length - 1)
  }

  onReasoningDelta(data: ReasoningDeltaData): void {
    const i = this.reasoningIdx.get(data.reasoningId)
    if (i === undefined) return
    // 不可变替换：与主 session onReasoningDelta 同理，新建对象让 Vue 检测到 :part 引用变化。
    // toPart() 的 [...this.children] 仅浅拷贝数组，数组内对象引用需是新的才能触发 ReasoningBlock 更新。
    const old = this.children[i] as ReasoningPart
    this.children[i] = { ...old, text: old.text + data.delta }
  }

  onReasoningEnded(data: ReasoningEndedData): void {
    const ts = Date.parse(data.timestamp)
    const i = this.reasoningIdx.get(data.reasoningId)
    if (i === undefined) return
    this.reasoningIdx.delete(data.reasoningId)
    // 不可变替换：与主 session onReasoningEnded 同理，新建对象让 Vue 检测到 :part 引用变化。
    const old = this.children[i] as ReasoningPart
    this.children[i] = { ...old, text: data.text, time: { ...(old.time ?? { start: ts }), end: ts } }
  }

  onToolStarted(data: ToolStartedData): void {
    // ponytail: subagent 内如果也调用 "Agent"（嵌套 subagent），depth=1 时后端会拒绝，
    // 此处仍创建 ToolPart 兜底（不支持嵌套 SubagentPart，MAX_SUBAGENT_DEPTH=1）
    const ts = Date.parse(data.timestamp)
    const state: ToolPartStateRunning = {
      status: 'running',
      structured: null,
      content: []
    }
    const tp: ToolPart = {
      id: data.callId,
      sessionID: data.sessionId,
      messageId: this.parentMessageId,
      type: 'tool',
      callId: data.callId,
      tool: data.tool,
      input: data.input,
      state,
      time: { created: ts, ran: ts }
    }
    this.children.push(tp)
    this.toolIdx.set(data.callId, this.children.length - 1)
  }

  onToolSuccess(data: ToolSuccessData): void {
    const ts = Date.parse(data.timestamp)
    const i = this.toolIdx.get(data.callId)
    if (i === undefined) return
    const old = this.children[i] as ToolPart
    const result = data.result
    const state: ToolPartStateCompleted = {
      status: 'completed',
      content: result.content,
      outputPaths: result.outputPaths,
      structured: result.structured
    }
    this.children[i] = { ...old, state, time: { ...old.time, completed: ts } }
  }

  onToolFailed(data: ToolFailedData): void {
    const ts = Date.parse(data.timestamp)
    const i = this.toolIdx.get(data.callId)
    if (i === undefined) return
    const old = this.children[i] as ToolPart
    const state: ToolPartStateError = {
      status: 'error',
      content: [],
      structured: null,
      error: data.error
    }
    this.children[i] = { ...old, state, time: { ...old.time, completed: ts } }
  }

  onTurnEnded(_data: TurnEndedData): void {
    this.markCompleted(_data.timestamp)
  }

  onTurnFailed(data: TurnFailedData): void {
    this.markFailed(data.error, data.timestamp)
  }

  /** 标记 subagent 完成（由子 TurnEnded 触发） */
  markCompleted(timestamp: string): void {
    this.state = 'completed'
    this.endTs = Date.parse(timestamp)
  }

  /** 标记 subagent 失败（由子 TurnFailed 触发） */
  markFailed(error: ErrorInfo, timestamp: string): void {
    this.state = 'error'
    this.error = error
    this.endTs = Date.parse(timestamp)
  }
}
