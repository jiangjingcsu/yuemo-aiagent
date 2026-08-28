// 聊天前置条件阻塞原因派生：无工作区 / 未配置对话模型。
//
// 纯函数设计（与 useAskingDetection 同款模式）：InputBar 等组件消费该派生结果，
// 渲染「原因文案 + 一键解决」的可行动禁用态，避免输入框被静默禁用无从下手。
export type ChatBlockReason =
  | { kind: 'workspace'; message: string }
  | { kind: 'model'; message: string }

/**
 * 根据前置条件派生聊天阻塞原因。
 * - 无 session（≈未选工作区）→ workspace
 * - 有 session 但未配置对话模型 → model
 * - 前置条件满足 → null（可正常聊天）
 */
export function resolveChatBlockReason(opts: {
  hasSession: boolean
  hasModel: boolean
}): ChatBlockReason | null {
  if (!opts.hasSession) {
    return { kind: 'workspace', message: '请先选择工作区以开始聊天' }
  }
  if (!opts.hasModel) {
    return { kind: 'model', message: '未配置对话模型，请先在设置中配置' }
  }
  return null
}
