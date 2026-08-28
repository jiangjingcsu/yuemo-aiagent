// HTTP 客户端封装（原生 fetch，不引 axios）
// 桌面端本地部署：DEV/PROD 均直接请求后端 127.0.0.1:8080，后端已配置全局 CORS 放行，无需 Vite 代理

/** 默认后端地址 */
export const DEFAULT_BACKEND_URL = 'http://127.0.0.1:8080'

/** localStorage key（与 settings store 共享） */
export const BACKEND_URL_STORAGE_KEY = 'yuemo:backendUrl'

/** 请求超时 localStorage key（用户可配置，单位毫秒） */
export const REQUEST_TIMEOUT_STORAGE_KEY = 'yuemo:requestTimeoutMs'

/** 默认请求超时（30 秒，单位毫秒） */
export const DEFAULT_REQUEST_TIMEOUT_MS = 30000

/** 最小允许超时（5 秒，避免用户误配置导致所有请求失败） */
export const MIN_REQUEST_TIMEOUT_MS = 5000

/** 最大允许超时（5 分钟，避免无限挂起） */
export const MAX_REQUEST_TIMEOUT_MS = 300000

/** API 错误（携带 HTTP 状态码 + 业务 errorCode） */
export class ApiError extends Error {
  constructor(
    public readonly status: number,
    message: string,
    public readonly errorCode?: string
  ) {
    super(message)
    this.name = 'ApiError'
  }
}

/** 超时错误（fetch 被 AbortController 中止） */
export class TimeoutError extends Error {
  constructor(public readonly timeoutMs: number) {
    super(`请求超时（${timeoutMs}ms）`)
    this.name = 'TimeoutError'
  }
}

/** 读取 localStorage 中的后端地址，缺失回退默认值 */
function readStoredBackendUrl(): string {
  try {
    return localStorage.getItem(BACKEND_URL_STORAGE_KEY) || DEFAULT_BACKEND_URL
  } catch {
    return DEFAULT_BACKEND_URL
  }
}

/**
 * 读取并校验 localStorage 中的请求超时配置
 *
 * ponytail: 限制范围 [MIN, MAX] 避免用户误配置导致所有请求失败或无限挂起。
 * localStorage 损坏或值非法时回退默认值。
 */
export function readRequestTimeoutMs(): number {
  try {
    const raw = localStorage.getItem(REQUEST_TIMEOUT_STORAGE_KEY)
    if (raw === null) return DEFAULT_REQUEST_TIMEOUT_MS
    const num = Number(raw)
    if (!Number.isFinite(num)) return DEFAULT_REQUEST_TIMEOUT_MS
    return Math.min(Math.max(Math.floor(num), MIN_REQUEST_TIMEOUT_MS), MAX_REQUEST_TIMEOUT_MS)
  } catch {
    return DEFAULT_REQUEST_TIMEOUT_MS
  }
}

/**
 * 解析当前 baseURL
 *
 * 桌面端本地应用，DEV/PROD 统一直接请求后端地址，无代理中间层，消除环境差异。
 * 用户可在设置页配置自定义后端地址。
 */
export function resolveBaseURL(): string {
  return readStoredBackendUrl()
}

/** 拼接完整请求 URL */
export function resolveUrl(path: string): string {
  return resolveBaseURL() + path
}

/**
 * 通用请求函数：自动处理 JSON / 错误 / 204 空响应 / 超时
 *
 * @param path 请求路径（如 /api/session）
 * @param init fetch 配置
 * @param timeoutMs 超时毫秒，默认从 localStorage 读取用户配置
 */
export async function request<T>(path: string, init: RequestInit = {}, timeoutMs?: number): Promise<T> {
  const url = resolveUrl(path)
  const headers: Record<string, string> = {
    Accept: 'application/json',
    ...((init.headers as Record<string, string>) ?? {})
  }
  if (init.body !== undefined && init.body !== null && !headers['Content-Type']) {
    headers['Content-Type'] = 'application/json'
  }

  // 超时控制：AbortController + setTimeout
  // 调用方未传 timeoutMs 时从 localStorage 读取用户配置
  const effectiveTimeout = timeoutMs ?? readRequestTimeoutMs()
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), effectiveTimeout)

  try {
    const resp = await fetch(url, { ...init, headers, signal: controller.signal })
    if (!resp.ok) {
      let message = `HTTP ${resp.status}`
      let errorCode: string | undefined
      try {
        const text = await resp.text()
        if (text) {
          // 尝试解析 JSON 错误体提取 code/message（后端统一错误格式）
          try {
            const json = JSON.parse(text)
            message = json.message ?? text
            errorCode = json.code
          } catch {
            message = text
          }
        }
      } catch {
        // 忽略读取响应体失败
      }
      throw new ApiError(resp.status, message, errorCode)
    }
    // 204 No Content 无响应体
    if (resp.status === 204) {
      return undefined as T
    }
    return (await resp.json()) as T
  } catch (e) {
    // 区分超时 vs 其他错误：fetch abort 时 e.name === 'AbortError'
    if (e instanceof DOMException && e.name === 'AbortError') {
      throw new TimeoutError(effectiveTimeout)
    }
    throw e
  } finally {
    clearTimeout(timer)
  }
}
