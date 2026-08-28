// YuemoMd REST API（对应后端 YuemoMdController）
// 后端返回 {yuemoMd: [...]} 包装对象，前端 api 层提取 .yuemoMd 字段拍平为 YuemoMdInfo[]。
import { request } from './client'
import type { YuemoMdInfo, YuemoMdResponse } from '@renderer/types/api'

/** 列出 Yuemo.md 文件内容（GET /api/yuemo-md?workspaceId=<id>） */
export async function listYuemoMd(workspaceId?: string): Promise<YuemoMdInfo[]> {
  const query = workspaceId ? `?workspaceId=${encodeURIComponent(workspaceId)}` : ''
  const raw = await request<YuemoMdResponse>(`/api/yuemo-md${query}`)
  return raw.yuemoMd ?? []
}
