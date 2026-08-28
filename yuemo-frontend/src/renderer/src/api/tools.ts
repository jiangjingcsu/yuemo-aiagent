// Tool 列表 REST API（对应后端 ToolController）
// - GET /api/tools/details  返回 {tools: ToolDetail[]}（含描述，供设置页展示）
import { request } from './client'
import type { ToolDetail } from '@renderer/types/api'

/** 后端 /api/tools/details 响应的原始包装结构 */
interface ToolDetailResponseRaw {
  tools: ToolDetail[]
}

/** 列出所有工具详情（GET /api/tools/details，含 name + description） */
export async function listToolDetails(): Promise<ToolDetail[]> {
  const raw = await request<ToolDetailResponseRaw>('/api/tools/details')
  return raw.tools ?? []
}
