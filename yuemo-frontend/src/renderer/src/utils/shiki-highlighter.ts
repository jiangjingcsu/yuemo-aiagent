/**
 * Shiki 高亮主线程门面：语法高亮在 Web Worker（shiki-highlighter.worker.ts）内执行，
 * 主线程只做消息转发 + 结果缓存，避免大代码块同步阻塞 UI（点击/滚动/输入卡死）。
 *
 * 对外暴露异步 {@link highlightCode}，命中缓存时同步 resolve。
 */
let worker: Worker | null = null
let nextId = 1
/** id -> 待响应回调（resolve 时同时写入结果缓存） */
type PendingCallbacks = {
  resolve: (html: string) => void
  reject: (e: unknown) => void
}
const pending = new Map<number, PendingCallbacks>()
/** 轻量结果缓存：同一段代码在重渲染（切换 session/滚动）时直接命中，避免重复请求 worker */
const cache = new Map<string, string>()
const CACHE_LIMIT = 200

/** 惰性创建 worker（首次 highlight 调用时才创建，避免应用启动即常驻一条线程） */
function getWorker(): Worker {
  if (!worker) {
    worker = new Worker(new URL('./shiki-highlighter.worker.ts', import.meta.url), {
      type: 'module'
    })
    worker.onmessage = (e: MessageEvent<{ id: number; html: string | null }>) => {
      const { id, html } = e.data
      const p = pending.get(id)
      if (!p) return
      pending.delete(id)
      if (html == null) p.reject(new Error('shiki 高亮失败'))
      else p.resolve(html)
    }
    worker.onerror = (e) => {
      // worker 崩溃：拒绝所有 pending 避免永远挂起，随后重启 worker
      for (const [, p] of pending) p.reject(e instanceof Error ? e : new Error(String(e)))
      pending.clear()
      worker?.terminate()
      worker = null
    }
  }
  return worker
}

/** 写入缓存（带上限，超限丢弃最旧的） */
function cacheSet(key: string, html: string): void {
  if (cache.size >= CACHE_LIMIT) {
    const firstKey = cache.keys().next().value
    if (firstKey !== undefined) cache.delete(firstKey)
  }
  cache.set(key, html)
}

/**
 * 异步高亮代码块。
 * @param code 代码原文
 * @param lang 语言名（缺省按 plaintext 处理）
 * @returns 高亮后的 HTML 字符串
 */
export function highlightCode(code: string, lang: string): Promise<string> {
  const normalizedLang = (lang || 'plaintext').toLowerCase()
  const key = `${normalizedLang}\u0000${code}`
  const cached = cache.get(key)
  if (cached !== undefined) {
    return Promise.resolve(cached)
  }
  return new Promise<string>((resolve, reject) => {
    const id = nextId++
    pending.set(id, {
      resolve: (html) => {
        cacheSet(key, html)
        resolve(html)
      },
      reject
    })
    getWorker().postMessage({ id, code, lang: normalizedLang })
  })
}