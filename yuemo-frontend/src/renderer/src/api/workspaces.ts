// Workspace 相关 REST API（对应后端 WorkspaceController）
import { request } from './client'
import type {
  CreateWorkspaceRequest,
  WorkspaceListResponse,
  WorkspaceResponse,
  WorkspaceSummaryListResponse
} from '@renderer/types/api'

/** 创建工作区（POST /api/workspaces） */
export function createWorkspace(body: CreateWorkspaceRequest): Promise<WorkspaceResponse> {
  return request<WorkspaceResponse>('/api/workspaces', {
    method: 'POST',
    body: JSON.stringify(body)
  })
}

/** 列出所有工作区（GET /api/workspaces） */
export function listWorkspaces(): Promise<WorkspaceListResponse> {
  return request<WorkspaceListResponse>('/api/workspaces')
}

/**
 * 查询所有工作区摘要（GET /api/workspaces/summary，含 session 计数）
 *
 * 供前端启动时一次性加载，避免为每个 workspace 单独调用 listSessions 端点。
 */
export function getWorkspaceSummaries(): Promise<WorkspaceSummaryListResponse> {
  return request<WorkspaceSummaryListResponse>('/api/workspaces/summary')
}

/** 删除工作区（DELETE /api/workspaces/{id}） */
export function deleteWorkspace(id: string): Promise<void> {
  return request<void>(`/api/workspaces/${id}`, { method: 'DELETE' })
}

/** 切换工作区（POST /api/workspaces/{id}/switch，更新当前激活 + 预热 skills/agents/rules 缓存） */
export function switchWorkspace(id: string): Promise<WorkspaceResponse> {
  return request<WorkspaceResponse>(`/api/workspaces/${id}/switch`, { method: 'POST' })
}
