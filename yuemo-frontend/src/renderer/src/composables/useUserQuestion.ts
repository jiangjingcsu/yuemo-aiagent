// AskUserQuestion 工具向用户提问的状态管理（单例 composable，按 session 维度隔离队列）
//
// 后端 AskUserQuestionTool 通过 SSE 推送 session.next.user_question.asked 事件，
// session store.handleEvent 调用 enqueueAsk 入队，UserQuestionDialog 读取 currentAsk(sessionId)
// 单题分页渲染（一次只展示一个问题，上一题/下一题切换，末题统一提交所有已答）。
// 用户提交后调用 resolve(sessionId, ...) 提交答案到后端，唤醒阻塞的工具执行线程。
//
// 统一全局弹框：无论 main agent 还是 subagent 发起的询问，都进对应 session 的弹框队列，
// 由全局 UserQuestionDialog 弹框展示。工具卡片（ToolShell）仅显示「待确认」状态标签，不内嵌弹框。
// subagent 场景（childSessionId !== null）的来源标识由 UserQuestionDialog 通过
// sessionStore.getSubagentAgentName(childSessionId) 反查 agentName 显示。
//
// UserQuestionAskedData 字段差异（Task 7 确认）：
//   - 没有 callId 字段（后端 UserQuestionAsked record 未携带）——故 UserQuestionAsk 接口也不加此字段
//   - 没有 toolName 字段
//   - 没有 questions 数组字段，只有 questionsJson（JSON 字符串原文）——enqueueAsk 内部 parseQuestions 解析
//
// 单例实现：模块顶层 askQueues（Record<sessionId, UserQuestionAsk[]>）+ enqueuedAskIds Set 跨组件共享。
import { ref } from 'vue'
import { resolveUserQuestion } from '@renderer/api/session'
import type { UserQuestionAskedData } from '@renderer/types/events'

/** 单个问题选项 */
export interface QuestionOption {
  /** 显示文本（1-5 词，简洁描述选择） */
  label: string
  /** 说明（选项的含义或选择后的影响） */
  description: string
  /** 预览内容（可选，当前不渲染但接收） */
  preview?: string | null
}

/** 单个问题 */
export interface UserQuestion {
  /** 问题文本（完整、清晰、以问号结尾） */
  question: string
  /** 短标签（最多 12 字符） */
  header: string
  /** 选项列表（2-4 个，不含 "Other"，系统自动提供） */
  options: QuestionOption[]
  /** 是否允许多选 */
  multiSelect: boolean
}

/** 待处理的用户问题询问 */
export interface UserQuestionAsk {
  /** 会话 ID */
  sessionId: string
  /** 询问唯一 id（用于关联 resolve 请求） */
  askId: string
  /**
   * 子 session id（subagent 场景标识发起方；main agent 为 null）。
   * 统一全局弹框后保留真实值，供 UserQuestionDialog 反查 agentName 显示来源标识。
   * 不加 callId 字段：后端 UserQuestionAskedData 未携带此字段（与 PermissionAskedData 不同）。
   */
  childSessionId: string | null
  /** 解析后的问题列表 */
  questions: UserQuestion[]
  /** 创建时间 */
  createdAt: string
}

// ============ 模块顶层单例状态 ============

/**
 * 各 session 的待处理询问队列（sessionId → UserQuestionAsk[]），按 session 隔离避免串扰。
 *
 * ponytail: 用 Record 而非 Map<string, ref[]>：响应式粒度足够（替换整个数组触发更新），
 * 删除 session 时外部不主动清理（量小，会话切回时复用），未来若有内存压力可加 cleanup 钩子。
 */
const askQueues = ref<Record<string, UserQuestionAsk[]>>({})

/**
 * 各 session 的当前问题索引（sessionId → 当前展示的问题索引）。
 *
 * 单题分页模式：每个 session 的当前 ask 内部用索引切换问题。按 session 维度隔离避免跨 session 串扰。
 * ponytail: 用 Record 而非 Map，与 askQueues 风格一致；goNext/goPrev 时直接赋值触发响应式。
 */
const currentIndexMap = ref<Record<string, number>>({})

/** 已入队的 askId 集合（去重，避免 SSE 重复触发）。非响应式：仅内部判断，UI 不观察 */
const enqueuedAskIds = new Set<string>()

/** 提交中状态（防止重复点击，跨 session 共享——同一时刻用户只能在一个对话框上操作） */
const submitting = ref(false)

// ============ 内部方法 ============

/** 将 SSE 事件中的 questionsJson 解析为 UserQuestion[] */
function parseQuestions(questionsJson: string): UserQuestion[] | null {
  try {
    const parsed = JSON.parse(questionsJson)
    if (!Array.isArray(parsed)) return null
    // 简单结构校验，详细 schema 由后端 AskUserQuestionTool 保证
    return parsed as UserQuestion[]
  } catch {
    console.error('[useUserQuestion] 解析 questionsJson 失败:', questionsJson)
    return null
  }
}

// ============ 对外查询方法（按 session 维度） ============

/** 当前展示的询问（队列首项，由组件传入 sessionId 查询） */
function currentAsk(sessionId: string): UserQuestionAsk | null {
  return askQueues.value[sessionId]?.[0] ?? null
}

/** 是否有待处理的询问（由组件传入 sessionId 查询） */
function hasPending(sessionId: string): boolean {
  return (askQueues.value[sessionId]?.length ?? 0) > 0
}

/** 待处理询问数量（由组件传入 sessionId 查询） */
function pendingCount(sessionId: string): number {
  return askQueues.value[sessionId]?.length ?? 0
}

/** 当前展示的问题索引（在 currentAsk(sessionId).questions 内，单题分页模式） */
function currentIndex(sessionId: string): number {
  return currentIndexMap.value[sessionId] ?? 0
}

/** 当前询问的问题总数 */
function totalQuestions(sessionId: string): number {
  return currentAsk(sessionId)?.questions.length ?? 0
}

/** 当前展示的单个问题 */
function currentQuestion(sessionId: string): UserQuestion | null {
  const ask = currentAsk(sessionId)
  if (!ask) return null
  return ask.questions[currentIndex(sessionId)] ?? null
}

/** 跳到下一题（已是末题则无操作） */
function goNext(sessionId: string): void {
  const total = totalQuestions(sessionId)
  const idx = currentIndex(sessionId)
  if (idx < total - 1) {
    currentIndexMap.value[sessionId] = idx + 1
  }
}

/** 跳到上一题（已是首题则无操作） */
function goPrev(sessionId: string): void {
  const idx = currentIndex(sessionId)
  if (idx > 0) {
    currentIndexMap.value[sessionId] = idx - 1
  }
}

// ============ 对外操作方法 ============

/**
 * 入队一个用户问题询问（由 session store.handleEvent 在收到 USER_QUESTION_ASKED 事件时调用）。
 *
 * 统一全局弹框：无论 main agent 还是 subagent 场景都进对应 session 的弹框队列。
 *
 * 内部按 askId 去重：同一 askId 重复入队会被跳过。
 *
 * @returns true 表示入队成功；false 表示 questionsJson 解析失败（已丢弃）
 */
function enqueueAsk(data: UserQuestionAskedData): boolean {
  if (enqueuedAskIds.has(data.askId)) {
    // ponytail: 已在队列中（SSE 重复触发），跳过避免重复弹窗
    return false
  }
  enqueuedAskIds.add(data.askId)

  // 统一全局弹框：main agent 和 subagent 场景都进对应 session 的弹框队列
  const questions = parseQuestions(data.questionsJson)
  if (!questions || questions.length === 0) {
    console.warn('[useUserQuestion] 丢弃无效的 ask 事件: questionsJson=', data.questionsJson)
    // ponytail: 解析失败也消费 askId（已 add），避免后续重复尝试解析
    return false
  }
  const sid = data.sessionId
  if (!askQueues.value[sid]) askQueues.value[sid] = []
  askQueues.value[sid].push({
    sessionId: data.sessionId,
    askId: data.askId,
    // 保留真实 childSessionId：subagent 场景非 null，供 UserQuestionDialog 反查 agentName 显示来源
    childSessionId: data.childSessionId,
    questions,
    createdAt: data.timestamp
  })
  // 初始化当前问题索引（新询问入队，从第 0 题开始）
  currentIndexMap.value[sid] = 0
  return true
}

/**
 * 提交指定 session 当前询问的答案到后端，唤醒阻塞的工具执行线程。
 *
 * @param sessionId 会话 ID（用于定位队列首项）
 * @param answers 问题文本 → 用户选择的 label（多选时多个 label 以逗号分隔）
 */
async function resolve(sessionId: string, answers: Record<string, string>): Promise<boolean> {
  const ask = currentAsk(sessionId)
  if (!ask || submitting.value) return false

  submitting.value = true
  try {
    const resp = await resolveUserQuestion(ask.sessionId, ask.askId, answers)
    if (!resp.resolved) {
      console.warn('[useUserQuestion] 后端唤醒失败: askId=', ask.askId, '（可能已超时）')
    }
    // 无论后端是否成功唤醒，前端都要出队（避免队列卡死）
    askQueues.value[sessionId]?.shift()
    // 重置当前 session 的问题索引（下一个 ask 从第 0 题开始）
    currentIndexMap.value[sessionId] = 0
    enqueuedAskIds.delete(ask.askId)
    return resp.resolved
  } catch (e) {
    console.error('[useUserQuestion] 提交答案失败:', e)
    // 网络错误等情况下也出队，避免队列卡死（用户可重新触发）
    askQueues.value[sessionId]?.shift()
    currentIndexMap.value[sessionId] = 0
    enqueuedAskIds.delete(ask.askId)
    return false
  } finally {
    submitting.value = false
  }
}

/**
 * 用户主动关闭对话框（ESC / 点遮罩）：丢弃指定 session 当前询问，提交空答案。
 *
 * 与 usePermission.dismiss 语义一致：通过 resolve 提交"未回复"，让后端唤醒线程
 * （工具会收到"未回复"，按默认行为处理）。
 */
async function dismiss(sessionId: string): Promise<void> {
  const ask = currentAsk(sessionId)
  if (!ask || submitting.value) return
  // 提交空 answers，让后端唤醒线程（工具会收到"未回复"）
  await resolve(sessionId, {})
}

/**
 * 后端询问超时后本地移除指定弹框（不调后端，askId 已被后端移除）。
 *
 * 由 session store.handleEvent 在收到 ASK_TIMED_OUT 事件时调用。askId 全局唯一，
 * 可能在队首也可能在队列中段（非首项不能被 shift-only 逻辑处理），故按 askId 遍历移除。
 */
function dismissTimedOut(askId: string): void {
  for (const sid of Object.keys(askQueues.value)) {
    const queue = askQueues.value[sid]
    const idx = queue?.findIndex((a) => a.askId === askId) ?? -1
    if (idx === -1) continue
    queue.splice(idx, 1)
    enqueuedAskIds.delete(askId)
    // 若移除的是当前首项（正在展示），重置问题索引让下一个 ask 从第 0 题开始
    if (idx === 0) currentIndexMap.value[sid] = 0
    return
  }
}

export function useUserQuestion() {
  return {
    currentAsk,
    currentQuestion,
    currentIndex,
    totalQuestions,
    hasPending,
    pendingCount,
    submitting,
    enqueueAsk,
    resolve,
    dismiss,
    dismissTimedOut,
    goNext,
    goPrev
  }
}
