// MCP 相关 REST API（对应后端 McpController）
//
// 端点：
//   GET    /api/mcp/servers                    — 列出所有 server 状态
//   GET    /api/mcp/servers/:name              — 查询单个 server 详情
//   POST   /api/mcp/servers                    — 新增 server
//   DELETE /api/mcp/servers/:name              — 删除 server
//   POST   /api/mcp/servers/:name/connect      — 连接 server
//   POST   /api/mcp/servers/:name/disconnect   — 断开 server
//   GET    /api/mcp/tools                      — 列出所有 MCP 工具（按 server 分组）
//   POST   /api/mcp/reload                     — 重新加载 mcp.json

import { request } from './client'

// ============ 类型定义 ============

/** MCP 连接状态 code（对齐后端 McpConnectionStatus 枚举） */
export type McpConnectionStatus =
  | 'disabled'
  | 'connecting'
  | 'connected'
  | 'failed'
  | 'needs_auth'
  | 'needs_client_registration'

/** 传输类型 code */
export type McpTransportType = 'local' | 'remote'

/** Local server 配置 */
export interface McpLocalServerConfig {
  type: 'local'
  name: string
  command: string[]
  cwd?: string | null
  environment?: Record<string, string>
  enabled: boolean
  timeout?: number | null
}

/** Remote server 配置 */
export interface McpRemoteServerConfig {
  type: 'remote'
  name: string
  url: string
  headers?: Record<string, string>
  oauth?: McpOAuthConfig | null
  enabled: boolean
  timeout?: number | null
}

export interface McpOAuthConfig {
  clientId: string
  clientSecret: string
  scope: string
  callbackPort: number
  redirectUri: string
}

/** MCP server 配置（多态联合类型） */
export type McpServerConfig = McpLocalServerConfig | McpRemoteServerConfig

/** server 状态响应 */
export interface McpServerStatusResponse {
  name: string
  status: McpConnectionStatus
  error: string | null
  toolCount: number
  enabled: boolean
  transport: McpTransportType | 'unknown'
}

/** server 详情响应（状态 + 配置） */
export interface McpServerDetailResponse {
  status: McpServerStatusResponse
  config: McpServerConfig
}

/** 工具信息响应 */
export interface McpToolInfoResponse {
  name: string
  originalName: string
  description: string
  serverName: string
}

/** 按 server 分组的工具列表 */
export interface McpServerToolsResponse {
  serverName: string
  tools: McpToolInfoResponse[]
}

/** 新增 server 请求体 */
export interface AddMcpServerRequest {
  server: McpServerConfig
}

// ============ API 函数 ============

/** 列出所有 server 状态 */
export function listMcpServers(): Promise<McpServerStatusResponse[]> {
  return request<McpServerStatusResponse[]>('/api/mcp/servers')
}

/** 查询单个 server 详情 */
export function getMcpServer(name: string): Promise<McpServerDetailResponse> {
  return request<McpServerDetailResponse>(`/api/mcp/servers/${encodeURIComponent(name)}`)
}

/** 新增 server */
export function addMcpServer(server: McpServerConfig): Promise<McpServerStatusResponse> {
  return request<McpServerStatusResponse>('/api/mcp/servers', {
    method: 'POST',
    body: JSON.stringify({ server })
  })
}

/** 删除 server */
export function deleteMcpServer(name: string): Promise<void> {
  return request<void>(`/api/mcp/servers/${encodeURIComponent(name)}`, {
    method: 'DELETE'
  })
}

/** 连接 server */
export function connectMcpServer(name: string): Promise<McpServerStatusResponse> {
  return request<McpServerStatusResponse>(`/api/mcp/servers/${encodeURIComponent(name)}/connect`, {
    method: 'POST'
  })
}

/** 断开 server */
export function disconnectMcpServer(name: string): Promise<McpServerStatusResponse> {
  return request<McpServerStatusResponse>(`/api/mcp/servers/${encodeURIComponent(name)}/disconnect`, {
    method: 'POST'
  })
}

/** 列出所有 MCP 工具（按 server 分组） */
export function listMcpTools(): Promise<McpServerToolsResponse[]> {
  return request<McpServerToolsResponse[]>('/api/mcp/tools')
}

/** 重新加载 mcp.json */
export function reloadMcpConfig(): Promise<void> {
  return request<void>('/api/mcp/reload', {
    method: 'POST'
  })
}
