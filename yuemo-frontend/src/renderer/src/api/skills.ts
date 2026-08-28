// Skill 列表 REST API（对应后端 SkillController）
// 后端返回 {skills: [...]} 包装对象，前端 api 层提取 .skills 字段拍平为 SkillInfo[]。
import { request } from './client'
import type { SkillInfo } from '@renderer/types/api'

/** 后端 /api/skills 响应的原始包装结构 */
interface SkillResponseRaw {
  skills: SkillInfo[]
}

/**
 * 列出所有已注册 Skill（GET /api/skills?workspaceId=<id>）。
 *
 * @param workspaceId 工作区 ID；传入时返回内置+全局级+该 workspace 的项目级 Skill；不传时仅返回内置+全局级
 */
export async function listSkills(workspaceId?: string): Promise<SkillInfo[]> {
  const query = workspaceId ? `?workspaceId=${encodeURIComponent(workspaceId)}` : ''
  const raw = await request<SkillResponseRaw>(`/api/skills${query}`)
  return raw.skills ?? []
}
