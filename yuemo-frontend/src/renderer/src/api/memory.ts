// 记忆管理 REST API（对应后端 MemoryController /api/memories）
// - GET    /api/memories              列表查询（status/type/scope/keyword 过滤）
// - GET    /api/memories/{id}         获取详情
// - POST   /api/memories              创建记忆
// - PUT    /api/memories/{id}         更新记忆（内容/重要性）
// - DELETE /api/memories/{id}         软删除（归档）
// - POST   /api/memories/{id}/restore 恢复
// - POST   /api/memories/{id}/purge   彻底删除（不可恢复）
// - POST   /api/memories/search       语义搜索
// - GET    /api/memories/meta         类型元数据（label/desc 由后端唯一维护）
// - GET    /api/memories/stats        统计 + 蒸馏报告
import { request } from './client'
import type {
  MemoryInfo,
  MemoryStats,
  MemoryTypeMeta,
  CreateMemoryRequest,
  UpdateMemoryRequest,
  SearchMemoryRequest
} from '@renderer/types/memory'

/** 列表查询参数 */
export interface ListMemoriesParams {
  /** 状态过滤（多个用逗号分隔，缺省仅 ACTIVE；配合 allStatuses=true 返回全部） */
  status?: string[]
  /** 类型过滤（多个用逗号分隔） */
  type?: string[]
  /** 作用域过滤 */
  scope?: string
  /** 工作区过滤 */
  workspaceId?: string
  /** 关键词（语义搜索） */
  keyword?: string
  /** true 时返回全部状态 */
  allStatuses?: boolean
}

/** 拼接列表查询字符串（仅拼接非空参数） */
function buildListQuery(params: ListMemoriesParams): string {
  const qs = new URLSearchParams()
  if (params.status?.length) qs.append('status', params.status.join(','))
  if (params.type?.length) qs.append('type', params.type.join(','))
  if (params.scope) qs.append('scope', params.scope)
  if (params.workspaceId) qs.append('workspaceId', params.workspaceId)
  if (params.keyword) qs.append('keyword', params.keyword)
  if (params.allStatuses) qs.append('allStatuses', 'true')
  const s = qs.toString()
  return s ? `?${s}` : ''
}

/** 列表查询（GET /api/memories） */
export async function listMemories(params: ListMemoriesParams = {}): Promise<MemoryInfo[]> {
  const url = `/api/memories${buildListQuery(params)}`
  console.log(`[MEMORY] 前端请求列表查询: url=${url}, params=${JSON.stringify(params)}`)
  const result = await request<MemoryInfo[]>(url)
  console.log(`[MEMORY] 前端列表查询响应: 条数=${result.length}`, result.map((m) => m.id))
  return result
}

/** 获取详情（GET /api/memories/{id}） */
export async function getMemory(id: string): Promise<MemoryInfo> {
  return request<MemoryInfo>(`/api/memories/${id}`)
}

/** 创建记忆（POST /api/memories） */
export async function createMemory(req: CreateMemoryRequest): Promise<MemoryInfo> {
  return request<MemoryInfo>('/api/memories', {
    method: 'POST',
    body: JSON.stringify(req)
  })
}

/** 更新记忆（PUT /api/memories/{id}） */
export async function updateMemory(id: string, req: UpdateMemoryRequest): Promise<MemoryInfo> {
  return request<MemoryInfo>(`/api/memories/${id}`, {
    method: 'PUT',
    body: JSON.stringify(req)
  })
}

/** 软删除（DELETE /api/memories/{id}，返回 204） */
export async function deleteMemory(id: string): Promise<void> {
  await request<void>(`/api/memories/${id}`, { method: 'DELETE' })
}

/** 恢复（POST /api/memories/{id}/restore） */
export async function restoreMemory(id: string): Promise<MemoryInfo> {
  return request<MemoryInfo>(`/api/memories/${id}/restore`, { method: 'POST' })
}

/** 彻底删除（POST /api/memories/{id}/purge，不可恢复，返回 204） */
export async function purgeMemory(id: string): Promise<void> {
  await request<void>(`/api/memories/${id}/purge`, { method: 'POST' })
}

/** 语义搜索（POST /api/memories/search） */
export async function searchMemories(req: SearchMemoryRequest): Promise<MemoryInfo[]> {
  console.log(`[MEMORY] 前端发起语义搜索: req=${JSON.stringify(req)}`)
  const result = await request<MemoryInfo[]>('/api/memories/search', {
    method: 'POST',
    body: JSON.stringify(req)
  })
  console.log(`[MEMORY] 前端语义搜索响应: 条数=${result.length}`, result.map((m) => m.id))
  return result
}

/** 类型元数据（GET /api/memories/meta，类型标签/描述的唯一下发来源） */
export async function fetchMemoryTypeMeta(): Promise<MemoryTypeMeta[]> {
  return request<MemoryTypeMeta[]>('/api/memories/meta')
}

/** 统计 + 蒸馏报告（GET /api/memories/stats） */
export async function getMemoryStats(): Promise<MemoryStats> {
  return request<MemoryStats>('/api/memories/stats')
}
