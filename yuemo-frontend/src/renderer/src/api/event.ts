// SSE 事件流订阅（基于原生 EventSource，GET 请求）。
//
// 全局 SSE 架构（1 条全局连接）：
//   后端 EventController：
//     GET /api/events — 全局事件流（SSE，durable + live 全量推送，跨所有 workspace/session）
//   前端用 HTTP 快照做首屏基线：
//     GET /api/session/:id/events?workspaceId=&after= — 拿 cutoff seq
//
// 1 条全局 SSE 连接承载所有 workspace、所有 session 的 durable + live 事件，
// 按 (envelope.workspaceId, envelope.data.sessionId) 路由到对应 session store。
// 彻底绕过浏览器同源 SSE 连接数限制（HTTP/1.1 每 origin 最多 6 条 TCP），
// 无论开多少 workspace/session 都只占 1 条连接。
//
// SSE wire 格式：
//   event: message
//   data: {"id":"evt_xxx","type":"session.next.text.delta","data":{...},"seq":null,"workspaceId":"ws_xxx"}
//
// 心跳用 `: ping` 注释行（30秒间隔），原生 EventSource 自动忽略。
//
// 断线重连策略（由 utils/sse-client 统一实现）：
//   - 首次连接失败与连接后断线一视同仁，都走指数退避重连，最多 5 次
//   - 重连后对当前 session 补一次 HTTP 拉取（seq 不用于续传）
//
// ponytail: 全局 SSE 不需要 lastSeq 追踪——seq 只用于和 HTTP 快照对齐去重，
// 断线重连后对当前 session 补一次 HTTP 即可。投影器按事件 id 去重，重复事件安全。

import { resolveUrl } from './client'
import { parseEventEnvelope } from '@renderer/utils/sse-parser'
import { subscribeSse as subscribeSseStream } from '@renderer/utils/sse-client'
import type { EventEnvelope } from '@renderer/types/event-envelope'

/** 全局 SSE 订阅选项 */
export interface GlobalSseSubscribeOptions {
  /** 事件回调（envelope.workspaceId + envelope.data.sessionId 标识事件所属） */
  onEvent: (envelope: EventEnvelope) => void
  /** 错误回调（连接错误 / 非 200 响应 / 重连上限，每次错误都会调用；fatal=true 表示彻底失败） */
  onError?: (err: unknown) => void
  /** 连接打开回调 */
  onOpen?: () => void
}

/** SSE 订阅句柄（用于关闭连接） */
export interface SseSubscription {
  /** 关闭 SSE 连接（含重连定时器） */
  close: () => void
}

/**
 * 订阅全局事件流（SSE，durable + live 全量推送，跨所有 workspace/session）。
 *
 * 全局 SSE 架构：1 条全局 SSE 连接承载所有事件，envelope 顶层带 workspaceId 供前端按
 * (workspaceId, sessionId) 路由。 前端用 HTTP 快照做首屏基线（拿 cutoff seq），SSE 中
 * seq > cutoff 的 durable 事件增量 apply，按 seq 去重。
 *
 * 前端应用启动即订阅，切换 session/workspace 不断开 SSE。 断线重连后对当前 session 补一次
 * HTTP 拉取即可（seq 不用于续传）。
 *
 * 连接失败处理：首次失败与断线后失败统一走指数退避重连，最多 5 次（由 sse-client 默认值控制）。
 *
 * @param options 订阅选项
 * @returns 订阅句柄
 */
export function subscribeGlobalEvents(options: GlobalSseSubscribeOptions): SseSubscription {
  const { onEvent, onError, onOpen } = options

  const buildUrl = (): string => {
    // 全局 SSE 无 after 游标（seq 只用于和 HTTP 快照对齐去重，不用于续传）
    return resolveUrl('/api/events')
  }

  // 委托通用 SSE 客户端：EventSource 创建、onopen/onerror、指数退避重连均由其管理。
  // 这里只保留全局维度的逻辑：URL 构建、envelope 解析、事件分发。
  const stream = subscribeSseStream({
    url: buildUrl,
    onMessage: (raw) => {
      const envelope = parseEventEnvelope(raw)
      if (envelope) {
        onEvent(envelope)
      } else {
        console.warn('[SSE] parseEventEnvelope 返回 null，原始数据(前500字符)=', String(raw).slice(0, 500))
      }
    },
    onOpen: () => {
      onOpen?.()
    },
    onError: (err) => {
      console.error('[SSE] onerror | globalSSE | err=', err)
      onError?.(err)
    }
  })

  return {
    close: () => stream.close()
  }
}
