// Rules REST API（对应后端 RulesController）
// 后端返回 {rules: [...]} 包装对象，前端 api 层提取 .rules 字段拍平为 RuleInfo[]。
import { request } from './client'
import type { RuleInfo, RuleResponse } from '@renderer/types/api'

/** 列出所有规则文件（GET /api/rules?workspaceId=<id>） */
export async function listRules(workspaceId?: string): Promise<RuleInfo[]> {
  const query = workspaceId ? `?workspaceId=${encodeURIComponent(workspaceId)}` : ''
  const raw = await request<RuleResponse>(`/api/rules${query}`)
  return raw.rules ?? []
}
