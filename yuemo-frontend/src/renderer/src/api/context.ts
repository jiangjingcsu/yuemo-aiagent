// 运行时上下文 REST API（对应后端 ContextController）
//
// 后端 preferences.json → context.json 改造后，仅保留运行时状态三字段：
//   lastCwd / currentWorkspaceId / currentSessionId
// theme / trustedWorkspaces 已迁入 settings.json，走 /api/settings。
import { request } from './client'
import type { ContextResponse, UpdateContextRequest } from '@renderer/types/api'

/** 获取运行时上下文（GET /api/context） */
export function getContext(): Promise<ContextResponse> {
  return request<ContextResponse>('/api/context')
}

/** 部分更新运行时上下文（PATCH /api/context），未传字段保持原值 */
export function updateContext(body: UpdateContextRequest): Promise<ContextResponse> {
  return request<ContextResponse>('/api/context', {
    method: 'PATCH',
    body: JSON.stringify(body)
  })
}
