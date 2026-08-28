// 权限询问弹窗状态管理（单例 composable，按 session 维度隔离队列）
//
// 后端 YuemoPermissionAskCoordinator 通过 SSE 推送 session.next.permission.asked 事件，
// session store.handleEvent 调用 enqueueAsk 入队，PermissionDialog 读取 currentAsk(sessionId) 渲染。
// 用户选择后调用 resolve(sessionId, ...) 提交决策到后端，唤醒阻塞的工具执行线程。
//
// 双通道恢复（对齐 opencode forSession 模式）：
//   1. SSE 实时通知：handleEvent 收到 PERMISSION_ASKED 事件 → enqueueAsk 入队（最优延迟）
//   2. HTTP 状态拉取：SSE onOpen 后调用 loadPending → listPendingPermissions → 批量入队（正确性兜底）
// 两条通道通过 askId 去重（enqueuedAskIds Set），避免重复弹窗。
//
// 统一全局弹框：无论 main agent 还是 subagent 发起的权限询问，都进对应 session 的弹框队列，
// 由全局 PermissionDialog 弹框展示。工具卡片（ToolShell）仅显示「待确认」状态标签，不内嵌弹框。
// subagent 场景（childSessionId !== null）的来源标识由 PermissionDialog 通过
// sessionStore.getSubagentAgentName(childSessionId) 反查 agentName 显示。
//
// 单例实现：模块顶层 askQueues（Record<sessionId, PermissionAsk[]>）+ enqueuedAskIds Set 跨组件共享。
import { ref } from 'vue'
import { listPendingPermissions, resolvePermission, type PermissionDecision } from '@renderer/api/session'
import type { PermissionAskedData } from '@renderer/types/events'

/** 待处理的权限询问（前端 UI 展示用，仅保留必要字段） */
export interface PermissionAsk {
  /** 会话 ID */
  sessionId: string
  /** 询问唯一 id（用于关联 resolve 请求） */
  askId: string
  /** 工具调用 id（关联 ToolPart，用于 subagent 路由；main agent 场景也保留供后续追溯） */
  callId: string
  /**
   * 子 session id（subagent 场景标识发起方；main agent 为 null）。
   * 统一全局弹框后保留真实值，供 PermissionDialog 反查 agentName 显示来源标识。
   */
  childSessionId: string | null
  /** 工具名称（如 "Bash"、"PlanEnter"） */
  toolName: string
  /** 工具输入参数 JSON 原文（前端按 schema 渲染展示） */
  inputJson: string
  /** 创建时间 */
  createdAt: string
}

// 重新导出 PermissionDecision，供调用方（如 PermissionDialog）类型推断使用
export type { PermissionDecision }

// ============ 模块顶层单例状态 ============

/**
 * 各 session 的待处理询问队列（sessionId → PermissionAsk[]），按 session 隔离避免串扰。
 *
 * ponytail: 用 Record 而非 Map<string, ref[]>：响应式粒度足够（替换整个数组触发更新），
 * 删除 session 时外部不主动清理（量小，会话切回时复用），未来若有内存压力可加 cleanup 钩子。
 */
const askQueues = ref<Record<string, PermissionAsk[]>>({})

/** 已入队的 askId 集合（去重，避免 SSE + HTTP 双通道触发重复弹窗）。非响应式：仅内部判断，UI 不观察 */
const enqueuedAskIds = new Set<string>()

/** 提交中状态（防止重复点击，跨 session 共享——同一时刻用户只能在一个对话框上操作） */
const submitting = ref(false)

// ============ 对外方法 ============

/** 当前展示的询问（队列首项，由组件传入 sessionId 查询） */
function currentAsk(sessionId: string): PermissionAsk | null {
  return askQueues.value[sessionId]?.[0] ?? null
}

/** 是否有待处理的权限询问（由组件传入 sessionId 查询） */
function hasPending(sessionId: string): boolean {
  return (askQueues.value[sessionId]?.length ?? 0) > 0
}

/** 待处理询问数量（由组件传入 sessionId 查询） */
function pendingCount(sessionId: string): number {
  return askQueues.value[sessionId]?.length ?? 0
}

/**
 * 入队一个权限询问（由 session store.handleEvent 在收到 PERMISSION_ASKED 事件时调用）。
 *
 * 统一全局弹框：无论 main agent 还是 subagent 场景都进对应 session 的弹框队列。
 *
 * 内部按 askId 去重：同一 askId 重复入队会被跳过（SSE 实时推送 + HTTP 拉取恢复可能命中同一 askId）。
 */
function enqueueAsk(data: PermissionAskedData): void {
  if (enqueuedAskIds.has(data.askId)) {
    // ponytail: 已在队列中（SSE + HTTP 双通道触发），跳过避免重复弹窗
    return
  }
  enqueuedAskIds.add(data.askId)

  // 统一全局弹框：main agent 和 subagent 场景都进对应 session 的弹框队列
  const sid = data.sessionId
  if (!askQueues.value[sid]) askQueues.value[sid] = []
  askQueues.value[sid].push({
    sessionId: data.sessionId,
    askId: data.askId,
    callId: data.callId,
    // 保留真实 childSessionId：subagent 场景非 null，供 PermissionDialog 反查 agentName 显示来源
    childSessionId: data.childSessionId,
    toolName: data.toolName,
    inputJson: data.inputJson,
    createdAt: data.timestamp
  })
}

/**
 * 拉取指定会话当前所有 pending 权限询问并批量入队（双通道恢复路径）。
 *
 * 由 session store.subscribeSse 的 onOpen 回调调用，覆盖场景：
 *   - 用户刷新页面（SSE 断开后重连）
 *   - 切换会话（旧 SSE 关闭，新会话 SSE 建立）
 *   - SSE 断线自动重连成功
 *
 * live 事件 PermissionAsked 不持久化，重连后只能靠此 HTTP 端点恢复 UI 状态。
 * 内部循环调用 enqueueAsk，靠 enqueuedAskIds 自动去重已入队的 askId。
 */
async function loadPending(sessionId: string): Promise<void> {
  try {
    const items = await listPendingPermissions(sessionId)
    for (const item of items) {
      enqueueAsk(item)
    }
  } catch (e) {
    // ponytail: 拉取失败不阻塞 SSE 主流程，仅记日志。前端会缺失 pending 弹窗，
    // 但 SSE 后续推送的实时事件仍能正常入队（实时通道兜底）。
    console.error('[usePermission] 拉取 pending 失败:', e)
  }
}

/**
 * 提交指定 session 当前询问的决策到后端，唤醒阻塞的工具执行线程。
 *
 * @param sessionId 会话 ID（用于定位队列首项）
 * @param decision 用户决策：allow=允许，deny=拒绝
 * @param remember 是否记住决策（true=始终按此决策，未来可用于更新权限规则缓存）
 */
async function resolve(
  sessionId: string,
  decision: PermissionDecision,
  remember: boolean
): Promise<boolean> {
  const ask = currentAsk(sessionId)
  if (!ask || submitting.value) return false

  submitting.value = true
  try {
    const resp = await resolvePermission(ask.sessionId, ask.askId, decision, remember)
    if (!resp.resolved) {
      console.warn('[usePermission] 后端唤醒失败: askId=', ask.askId, '（可能已超时）')
    }
    // 无论后端是否成功唤醒，前端都要出队（避免队列卡死）
    askQueues.value[sessionId]?.shift()
    enqueuedAskIds.delete(ask.askId)
    return resp.resolved
  } catch (e) {
    console.error('[usePermission] 提交决策失败:', e)
    // 网络错误等情况下也出队，避免队列卡死（用户可重新触发）
    askQueues.value[sessionId]?.shift()
    enqueuedAskIds.delete(ask.askId)
    return false
  } finally {
    submitting.value = false
  }
}

/**
 * 用户主动关闭对话框（ESC / 点遮罩）：丢弃指定 session 当前询问，提交 deny 决策。
 *
 * 与 useUserQuestion.dismiss 语义一致：通过 resolve 提交一个"未明确同意"的决策，
 * 让后端唤醒阻塞线程（工具会收到 deny，跳过执行）。
 */
async function dismiss(sessionId: string): Promise<void> {
  const ask = currentAsk(sessionId)
  if (!ask || submitting.value) return
  await resolve(sessionId, 'deny', false)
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
    return
  }
}

export function usePermission() {
  return {
    currentAsk,
    hasPending,
    pendingCount,
    submitting,
    enqueueAsk,
    loadPending,
    resolve,
    dismiss,
    dismissTimedOut
  }
}
