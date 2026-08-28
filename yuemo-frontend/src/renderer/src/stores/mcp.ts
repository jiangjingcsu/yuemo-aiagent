// MCP store：MCP server 管理 + 工具列表 + SSE 事件刷新
//
// 核心职责：
//   1. server 列表 CRUD（GET/POST/DELETE /api/mcp/servers）
//   2. server 连接管理（connect/disconnect）
//   3. 工具列表查询（GET /api/mcp/tools，按 server 分组）
//   4. SSE 事件订阅：监听 mcp.tools.changed 事件后自动刷新 server 状态和工具列表
//
// MCP 是全局配置（~/.yuemoagent/mcp.json），无 workspace 维度。

import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import {
  listMcpServers as apiListServers,
  getMcpServer as apiGetServer,
  addMcpServer as apiAddServer,
  deleteMcpServer as apiDeleteServer,
  connectMcpServer as apiConnectServer,
  disconnectMcpServer as apiDisconnectServer,
  listMcpTools as apiListTools,
  reloadMcpConfig as apiReloadConfig,
  type McpServerStatusResponse,
  type McpServerDetailResponse,
  type McpServerConfig,
  type McpServerToolsResponse
} from '@renderer/api/mcp'
import { subscribeMcpEvents, type McpSseSubscription } from '@renderer/api/mcp-event'
import { useNotificationStore } from './notification'

export const useMcpStore = defineStore('mcp', () => {
  const notification = useNotificationStore()

  /** server 状态列表 */
  const servers = ref<McpServerStatusResponse[]>([])

  /** 工具列表（按 server 分组） */
  const tools = ref<McpServerToolsResponse[]>([])

  /** 加载状态 */
  const loading = ref(false)

  /** SSE 订阅句柄 */
  let sseSubscription: McpSseSubscription | null = null

  /** 已连接 server 数量 */
  const connectedCount = computed(() => servers.value.filter(s => s.status === 'connected').length)

  /** 总工具数 */
  const totalToolCount = computed(() => tools.value.reduce((sum, g) => sum + g.tools.length, 0))

  /** 加载 server 列表 */
  async function fetchServers(): Promise<void> {
    loading.value = true
    try {
      servers.value = await apiListServers()
    } catch (e) {
      notification.error(`加载 MCP server 列表失败: ${(e as Error).message}`)
    } finally {
      loading.value = false
    }
  }

  /** 加载工具列表 */
  async function fetchTools(): Promise<void> {
    try {
      tools.value = await apiListTools()
    } catch (e) {
      notification.error(`加载 MCP 工具列表失败: ${(e as Error).message}`)
    }
  }

  /** 刷新所有数据 */
  async function refreshAll(): Promise<void> {
    await Promise.all([fetchServers(), fetchTools()])
  }

  /** 查询单个 server 详情 */
  async function getServerDetail(name: string): Promise<McpServerDetailResponse | null> {
    try {
      return await apiGetServer(name)
    } catch (e) {
      notification.error(`查询 server 详情失败: ${(e as Error).message}`)
      return null
    }
  }

  /** 新增 server */
  async function addServer(config: McpServerConfig): Promise<boolean> {
    try {
      await apiAddServer(config)
      await refreshAll()
      notification.success(`已添加 MCP server: ${config.name}`)
      return true
    } catch (e) {
      notification.error(`添加 server 失败: ${(e as Error).message}`)
      return false
    }
  }

  /** 删除 server */
  async function removeServer(name: string): Promise<boolean> {
    try {
      await apiDeleteServer(name)
      await refreshAll()
      notification.success(`已删除 MCP server: ${name}`)
      return true
    } catch (e) {
      notification.error(`删除 server 失败: ${(e as Error).message}`)
      return false
    }
  }

  /** 连接 server */
  async function connectServer(name: string): Promise<boolean> {
    try {
      await apiConnectServer(name)
      await refreshAll()
      notification.success(`已连接: ${name}`)
      return true
    } catch (e) {
      notification.error(`连接 server 失败: ${(e as Error).message}`)
      return false
    }
  }

  /** 断开 server */
  async function disconnectServer(name: string): Promise<boolean> {
    try {
      await apiDisconnectServer(name)
      await refreshAll()
      notification.success(`已断开: ${name}`)
      return true
    } catch (e) {
      notification.error(`断开 server 失败: ${(e as Error).message}`)
      return false
    }
  }

  /** 重新加载配置 */
  async function reloadConfig(): Promise<boolean> {
    try {
      await apiReloadConfig()
      await refreshAll()
      notification.success('MCP 配置已重新加载')
      return true
    } catch (e) {
      notification.error(`重载配置失败: ${(e as Error).message}`)
      return false
    }
  }

  /**
   * 启动 SSE 订阅，监听 mcp.tools.changed 事件后自动刷新。
   * ponytail: 复用 session SSE 的断线重连模式，但无 afterSeq 游标（MCP 事件不持久化）。
   */
  function startEventSubscription(): void {
    if (sseSubscription) {
      return
    }
    sseSubscription = subscribeMcpEvents({
      onToolsChanged: () => {
        // 收到工具变更事件后刷新 server 状态 + 工具列表
        refreshAll()
      },
      onError: (err) => {
        console.warn('[MCP-SSE] 订阅异常:', err)
      }
    })
  }

  /** 停止 SSE 订阅 */
  function stopEventSubscription(): void {
    if (sseSubscription) {
      sseSubscription.close()
      sseSubscription = null
    }
  }

  return {
    servers,
    tools,
    loading,
    connectedCount,
    totalToolCount,
    fetchServers,
    fetchTools,
    refreshAll,
    getServerDetail,
    addServer,
    removeServer,
    connectServer,
    disconnectServer,
    reloadConfig,
    startEventSubscription,
    stopEventSubscription
  }
})
