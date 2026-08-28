// 健康检查 REST API（对应后端 HealthController）
import type { HealthResponse } from '@renderer/types/api'
import { readRequestTimeoutMs, TimeoutError } from './client'

/**
 * 健康检查（GET /health）
 *
 * 使用显式 backendUrl，不经过 client 的 baseURL 解析，
 * 供设置页"测试连接"按钮直接验证用户输入的地址。
 *
 * 健康检查超时使用全局用户配置（与普通 request 一致）。
 */
export async function healthCheck(backendUrl: string): Promise<HealthResponse> {
  const controller = new AbortController()
  const timeoutMs = readRequestTimeoutMs()
  const timer = setTimeout(() => controller.abort(), timeoutMs)
  try {
    const resp = await fetch(`${backendUrl}/health`, { signal: controller.signal })
    if (!resp.ok) {
      throw new Error(`HTTP ${resp.status}`)
    }
    return (await resp.json()) as HealthResponse
  } catch (e) {
    if (e instanceof DOMException && e.name === 'AbortError') {
      throw new TimeoutError(timeoutMs)
    }
    throw e
  } finally {
    clearTimeout(timer)
  }
}
