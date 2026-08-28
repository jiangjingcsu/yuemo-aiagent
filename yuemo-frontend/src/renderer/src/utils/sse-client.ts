// 通用 SSE 客户端：封装 EventSource 创建、自动重连（指数退避）、关闭句柄管理。
//
// 抽取自 api/event.ts 与 api/mcp-event.ts 的重复逻辑，统一指数退避算法：
//   实际延迟 = baseReconnectDelay * 2^(reconnectCount - 1)
//   即 1s → 2s → 4s → 8s → 16s（base=1000、max=5 时）。
//
// ponytail: 不引入第三方 SSE 库（如 eventsource-parser），原生 EventSource 已满足需求。
// 命名事件（如 mcp.tools.changed）通过 eventName 选项支持；默认走 onmessage。
//
// 重连策略：首次连接失败与连接后断线一视同仁，都走指数退避重连。
// 避免后端启动慢于前端时首次握手失败即放弃、需用户手动操作才能恢复的问题。

/** SSE 订阅句柄 */
export interface SseSubscription {
  /** 关闭 SSE 连接，清理重连定时器 */
  close(): void
}

/** 通用 SSE 订阅选项 */
export interface SseOptions {
  /** SSE 端点 URL，或动态 URL 构建函数（每次连接/重连都会调用，便于带游标重建） */
  url: string | (() => string)
  /** 收到消息时的回调（参数为 SSE data 字段的原始字符串） */
  onMessage: (data: string) => void
  /** SSE 命名事件名。指定后用 addEventListener 监听对应事件；默认使用 onmessage */
  eventName?: string
  /** 连接成功建立时的回调（重连成功也会触发） */
  onOpen?: () => void
  /** 连接错误时的回调（断线告警、达到重连上限都会调用；fatal=true 表示彻底失败） */
  onError?: (err: unknown) => void
  /** 最大重连次数，默认 5 */
  maxReconnect?: number
  /** 重连基础延迟（毫秒），实际延迟 = base * 2^(attempt-1)，默认 1000 */
  baseReconnectDelay?: number
}

/**
 * 订阅 SSE 事件流，返回关闭句柄。
 *
 * 重连逻辑（首次失败与断线后失败统一处理）：
 * 1. 任何 onerror（含 onOpen 之前的首次失败）都按指数退避重连，延迟 = base * 2^(attempt-1)
 * 2. 超过 maxReconnect 次后触发 onError（fatal=true）并停止重连
 *
 * 关闭语义：close() 后 closed=true，不再触发任何回调、不再重连。
 *
 * @param options 订阅选项
 * @returns 订阅句柄
 */
export function subscribeSse(options: SseOptions): SseSubscription {
  const {
    url,
    onMessage,
    eventName,
    onOpen,
    onError,
    maxReconnect = 5,
    baseReconnectDelay = 1000
  } = options

  let reconnectCount = 0
  let reconnectTimer: ReturnType<typeof setTimeout> | null = null
  let closed = false
  let es: EventSource | null = null

  const resolveFullUrl = (): string => (typeof url === 'function' ? url() : url)

  const connect = (): void => {
    if (closed) return
    const fullUrl = resolveFullUrl()
    es = new EventSource(fullUrl)

    es.onopen = () => {
      if (closed) return
      // 重连成功后重置计数器，下次断线重新从 1s 开始退避
      reconnectCount = 0
      onOpen?.()
    }

    if (eventName) {
      // 命名事件：有 event: 字段的 SSE 消息不会触发 onmessage，需 addEventListener
      es.addEventListener(eventName, (ev: MessageEvent) => {
        if (closed) return
        onMessage(ev.data)
      })
    } else {
      es.onmessage = (ev: MessageEvent) => {
        if (closed) return
        onMessage(ev.data)
      }
    }

    es.onerror = () => {
      if (closed) return
      // 关闭当前 EventSource（防止原生自动重连，统一由本客户端管理重连）
      es?.close()
      es = null

      // 首次连接失败与连接后断线统一走指数退避重连
      // ponytail: 旧实现首次失败即 closed=true 放弃，会导致后端启动慢于前端时
      // SSE 永不自动恢复（需用户切 session/发消息才触发 ensureGlobalSse 重建）。
      reconnectCount++
      if (reconnectCount > maxReconnect) {
        // fatal=true 标记不可恢复错误，调用方据此区分"重连中"与"彻底失败"
        const err = new Error(`SSE 连接失败：超过最大重连次数 ${maxReconnect}`)
        ;(err as { fatal?: boolean }).fatal = true
        onError?.(err)
        return
      }

      // 指数退避：1s, 2s, 4s, 8s, 16s（base=1000 时）
      const delay = baseReconnectDelay * Math.pow(2, reconnectCount - 1)
      onError?.(new Error(`SSE 断线，${delay}ms 后重连（第 ${reconnectCount}/${maxReconnect} 次）`))
      reconnectTimer = setTimeout(() => {
        reconnectTimer = null
        connect()
      }, delay)
    }
  }

  connect()

  return {
    close(): void {
      closed = true
      if (reconnectTimer) {
        clearTimeout(reconnectTimer)
        reconnectTimer = null
      }
      es?.close()
      es = null
    }
  }
}
