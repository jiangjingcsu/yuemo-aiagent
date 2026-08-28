// MCP 全局事件 SSE 订阅
//
// 对应后端 GET /api/mcp/event（text/event-stream）
// 监听 mcp.tools.changed 事件，收到后通知 store 刷新工具列表。
//
// 与 session SSE 的区别：
//   - 无 afterSeq 游标（MCP 事件不持久化，无需重放）
//   - 无 sessionId/workspaceId 维度（全局事件）
//   - 事件类型固定为 mcp.tools.changed（命名事件，非默认 message）
//
// 重连策略由 utils/sse-client 统一实现（指数退避，首次失败不重连）。

import { resolveUrl } from './client'
import { subscribeSse } from '@renderer/utils/sse-client'

/** MCP SSE 订阅选项 */
export interface McpSseSubscribeOptions {
  /** 收到 mcp.tools.changed 事件时回调 */
  onToolsChanged: (serverName: string) => void
  /** 连接错误回调 */
  onError?: (err: unknown) => void
  /** 连接成功回调 */
  onOpen?: () => void
}

/** MCP SSE 订阅句柄 */
export interface McpSseSubscription {
  /** 关闭订阅 */
  close: () => void
}

/**
 * 订阅 MCP 全局事件流。
 *
 * 命名事件 `mcp.tools.changed` 由 sse-client 通过 addEventListener 监听，
 * 后端推送格式：
 *   event: mcp.tools.changed
 *   data: {"type":"mcp.tools.changed","serverName":"xxx","timestamp":"..."}
 *
 * @param options 订阅选项
 * @returns 订阅句柄
 */
export function subscribeMcpEvents(options: McpSseSubscribeOptions): McpSseSubscription {
  const { onToolsChanged, onError, onOpen } = options

  const stream = subscribeSse({
    url: resolveUrl('/api/mcp/event'),
    eventName: 'mcp.tools.changed',
    onMessage: (data) => {
      try {
        const parsed = JSON.parse(data) as { serverName?: string }
        if (parsed.serverName) {
          onToolsChanged(parsed.serverName)
        }
      } catch (e) {
        console.warn('[MCP-SSE] 解析事件失败:', e, 'raw:', data)
      }
    },
    onOpen: () => {
      console.log('[MCP-SSE] 连接成功')
      onOpen?.()
    },
    onError: (err) => {
      console.warn('[MCP-SSE] 订阅异常:', err)
      onError?.(err)
    }
  })

  return {
    close: () => stream.close()
  }
}
