import { request } from './client'
import type { CommandInfo, CommandResponse } from '@renderer/types/api'

/**
 * 获取所有已注册命令（GET /api/commands）。
 *
 * 命令为内置枚举，不分级、无 workspaceId 参数。
 * 前端 slash 菜单的「命令」分组数据源。
 */
export async function listCommands(): Promise<CommandInfo[]> {
  const raw = await request<CommandResponse>('/api/commands')
  return raw.commands ?? []
}
