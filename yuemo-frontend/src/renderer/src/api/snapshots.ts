// 文件快照 REST API（对应后端 FileSnapshotController）
//
// 对齐后端端点：
//   - GET  /api/session/{sessionId}/snapshots?workspaceId=&filePath=  列出某 session 内某文件的所有快照（按时间倒序）
//   - POST /api/snapshots/{snapshotId}/rollback?workspaceId=          回滚到指定快照（快照是全局资源，不需 sessionId）
//
// 快照由 FileEditTool / FileWriteTool 在修改文件前自动创建，无需前端主动触发。
import { request } from './client'

/** 后端 SnapshotResponse 响应（record 镜像） */
export interface SnapshotResponse {
  /** 快照 ID */
  id: string
  /** 原始文件路径 */
  originalPath: string
  /** 快照时间戳（毫秒） */
  timestamp: number
  /** 原文件大小（字节，deleted=true 时为 0） */
  size: number
  /** 关联的 turn ID（创建该快照的 turn，子 session 时为子 session 自己的 turnId） */
  turnId: string
  /** 根 turn ID（主 session 的 turnId，用于级联回滚标识；与 turnId 相同表示主 session 创建） */
  rootTurnId: string
  /** 原文件是否不存在（true 表示新建文件场景的快照，回滚时删除文件还原"turn 开始前不存在"状态） */
  deleted: boolean
}

/** 列出某 session 内文件的所有快照（GET /api/session/{sessionId}/snapshots?workspaceId=&filePath=） */
export function listSnapshots(
  sessionId: string,
  workspaceId: string,
  filePath: string
): Promise<SnapshotResponse[]> {
  const params = new URLSearchParams({ workspaceId, filePath })
  return request<SnapshotResponse[]>(`/api/session/${sessionId}/snapshots?${params.toString()}`)
}

/** 回滚到指定快照（POST /api/snapshots/{snapshotId}/rollback?workspaceId=） */
export function rollbackSnapshot(workspaceId: string, snapshotId: string): Promise<void> {
  const params = new URLSearchParams({ workspaceId })
  return request<void>(`/api/snapshots/${snapshotId}/rollback?${params.toString()}`, {
    method: 'POST'
  })
}
