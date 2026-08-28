// SSE 事件解析：将 data JSON 解析为类型安全的 EventEnvelope
import type { EventEnvelope } from '@renderer/types/event-envelope'

/**
 * 解析 SSE 事件 data 字段为 EventEnvelope。
 *
 * 后端 EventController SSE 格式：
 *   event: message
 *   data: {"id":"evt_xxx","type":"session.next.text.delta","data":{...},"seq":1,"workspaceId":"ws_xxx"}
 *
 * 心跳用 `: ping` 注释行，原生 EventSource 自动忽略，不触发 onmessage。
 *
 * 解析失败返回 null（避免单条坏数据中断流）。
 *
 * @param data SSE data 字段值（JSON 字符串）
 * @returns EventEnvelope 对象，解析失败返回 null
 */
export function parseEventEnvelope(data: string): EventEnvelope | null {
  if (!data) {
    console.warn('[DBG][parser] data 为空')
    return null
  }
  try {
    const parsed = JSON.parse(data) as Record<string, unknown>
    if (!parsed.id || typeof parsed.id !== 'string') {
      console.warn('[DBG][parser] 缺少 id 字段 | parsed=', parsed)
      return null
    }
    if (!parsed.type || typeof parsed.type !== 'string') {
      console.warn('[DBG][parser] 缺少 type 字段 | parsed=', parsed)
      return null
    }
    if (!parsed.data || typeof parsed.data !== 'object') {
      console.warn('[DBG][parser] 缺少 data 字段或非对象 | type=', parsed.type, '| data=', parsed.data)
      return null
    }
    return parsed as unknown as EventEnvelope
  } catch (e) {
    console.warn('[DBG][parser] JSON.parse 失败 | error=', e, '| data(前200字符)=', data.slice(0, 200))
    return null
  }
}
