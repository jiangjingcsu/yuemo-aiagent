// Agent 列表 REST API（对应后端 AgentController）
// 后端返回 {agents: [...]} 包装对象，前端 api 层提取 .agents 字段拍平为 Agent[]。
import { request } from './client'
import type { Agent } from '@renderer/types/session'

/** 后端 /api/agents 响应的原始包装结构 */
interface AgentResponseRaw {
  agents: Agent[]
}

/** 后端 /api/agents/template 响应的原始包装结构 */
interface AgentTemplateResponseRaw {
  template: string
}

/**
 * 列出所有可用 Agent（GET /api/agents?includeHidden=<bool>&workspaceId=<id>）。
 *
 * @param includeHidden 是否包含 hidden Agent（默认 false，仅返回 selectableAsPrimary 的 Agent）
 *                      设置页传 true 以展示隐藏 Agent并打"隐藏"标签。
 * @param workspaceId   工作区 ID；传入时返回内置+全局级+该 workspace 的项目级 Agent；不传时仅返回内置+全局级
 */
export async function listAgents(includeHidden: boolean = false, workspaceId?: string): Promise<Agent[]> {
  const params = new URLSearchParams()
  params.set('includeHidden', String(includeHidden))
  if (workspaceId) params.set('workspaceId', workspaceId)
  const raw = await request<AgentResponseRaw>(`/api/agents?${params.toString()}`)
  return raw.agents ?? []
}

/**
 * 获取 Agent 定义模板（GET /api/agents/template）。
 *
 * 返回骨架字符串（YAML frontmatter + Markdown body），含全字段示例与中文注释，
 * 供设置页 Agents tab 在弹窗中展示，指导用户如何手写 agent.md。
 */
export async function getAgentTemplate(): Promise<string> {
  const raw = await request<AgentTemplateResponseRaw>('/api/agents/template')
  return raw.template ?? ''
}
