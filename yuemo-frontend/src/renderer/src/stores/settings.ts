// 设置 store：后端地址、主题、连接状态等配置
//
// SSOT 原则：theme 由后端 settings.json（ChatSettings.theme）统一管理，
// 本地 localStorage 仅作首屏缓存（避免白屏闪烁）。
// backendUrl 例外：这是"连哪个后端"的引导配置，是 SSOT 的前提，必须留在前端（鸡生蛋问题）。
import { defineStore } from 'pinia'
import { ref, watch } from 'vue'
import {
  BACKEND_URL_STORAGE_KEY,
  DEFAULT_BACKEND_URL,
  REQUEST_TIMEOUT_STORAGE_KEY,
  DEFAULT_REQUEST_TIMEOUT_MS,
  MIN_REQUEST_TIMEOUT_MS,
  MAX_REQUEST_TIMEOUT_MS,
  readRequestTimeoutMs
} from '@renderer/api/client'
import { healthCheck } from '@renderer/api/health'
import { useSettingsConfigStore } from './settings-config'
import type { ChatSettingsData } from '@renderer/types/api'

/** 主题的 localStorage 键（首屏缓存，真相在后端 settings.json） */
const THEME_STORAGE_KEY = 'yuemo.theme'
/** 常规健康检查间隔（毫秒） */
const HEALTH_CHECK_INTERVAL = 15000
/** 初始连接等待时的轮询间隔（毫秒），比常规检查更频繁以快速感知后端启动完成 */
const INITIAL_POLL_INTERVAL = 2000

/** 主题模式：system 跟随系统，light 强制浅色，dark 强制深色 */
export type ThemeMode = 'system' | 'light' | 'dark'

/** 实际生效的主题 */
export type ResolvedTheme = 'light' | 'dark'

/** 后端连接状态 */
export type ConnectionStatus = 'checking' | 'connected' | 'disconnected'

export const useSettingsStore = defineStore('settings', () => {
  /** 后端地址（默认 127.0.0.1:8080） */
  const backendUrl = ref<string>(DEFAULT_BACKEND_URL)
  /** 请求超时（毫秒，默认 30s，用户可在设置页修改） */
  const requestTimeoutMs = ref<number>(DEFAULT_REQUEST_TIMEOUT_MS)
  /** 主题模式：system / light / dark，默认深色 */
  const theme = ref<ThemeMode>('dark')
  /** 测试连接中 */
  const testing = ref(false)
  /** 测试连接结果文本 */
  const testResult = ref<string | null>(null)
  /** 后端连接状态（标题栏绿点数据源） */
  const connectionStatus = ref<ConnectionStatus>('checking')
  /** 后端首次连接成功标志（门控 AppLayout 初始化，连接成功前不渲染主界面） */
  const serverReady = ref(false)

  /** 实际生效的主题（system 模式下根据 prefers-color-scheme 解析） */
  const resolvedTheme = ref<ResolvedTheme>('dark')

  /** 健康检查定时器句柄 */
  let healthTimer: ReturnType<typeof setInterval> | null = null

  /** 将 ThemeMode 解析为实际主题 */
  function resolveTheme(mode: ThemeMode): ResolvedTheme {
    if (mode === 'system') {
      return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
    }
    return mode
  }

  // 初始化：从 localStorage 读取（首屏缓存，真相在后端 settings.json）
  try {
    const stored = localStorage.getItem(BACKEND_URL_STORAGE_KEY)
    if (stored) {
      backendUrl.value = stored
    }
    requestTimeoutMs.value = readRequestTimeoutMs()
    const storedTheme = localStorage.getItem(THEME_STORAGE_KEY) as ThemeMode | null
    if (storedTheme === 'system' || storedTheme === 'light' || storedTheme === 'dark') {
      theme.value = storedTheme
    }
  } catch {
    // localStorage 不可用时忽略
  }

  // 应用主题到 document
  function applyTheme(resolved: ResolvedTheme): void {
    document.documentElement.setAttribute('data-theme', resolved)
    resolvedTheme.value = resolved
  }

  // 初始化时应用主题
  applyTheme(resolveTheme(theme.value))

  // 监听系统主题变化（system 模式下自动切换）
  const mediaQuery = window.matchMedia('(prefers-color-scheme: dark)')
  mediaQuery.addEventListener('change', (e) => {
    if (theme.value === 'system') {
      applyTheme(e.matches ? 'dark' : 'light')
    }
  })

  // 监听主题模式变化，自动持久化并应用
  watch(theme, (newTheme) => {
    const resolved = resolveTheme(newTheme)
    applyTheme(resolved)
    try {
      localStorage.setItem(THEME_STORAGE_KEY, newTheme)
    } catch {
      // 持久化失败忽略
    }
  })

  /** 执行一次健康检查并更新 connectionStatus */
  async function checkConnection(): Promise<void> {
    try {
      await healthCheck(backendUrl.value)
      connectionStatus.value = 'connected'
    } catch {
      connectionStatus.value = 'disconnected'
    }
  }

  /**
   * 启动健康检查。
   *
   * 两阶段策略：
   *   1. 初始阶段：以 INITIAL_POLL_INTERVAL 高频轮询直到首次连接成功，
   *      连接成功后设置 serverReady=true，AppLayout 才开始初始化。
   *      这是为了支持"前端启动后 fork 后端 Spring Boot"场景——后端启动需要数秒，
   *      此期间前端必须等待而非盲目初始化。
   *   2. 常规阶段：连接成功后切换到 HEALTH_CHECK_INTERVAL 常规间隔，
   *      持续监控后端连接状态。
   */
  function startHealthCheck(): void {
    checkConnection().then(() => {
      if (connectionStatus.value === 'connected') {
        serverReady.value = true
        healthTimer = setInterval(checkConnection, HEALTH_CHECK_INTERVAL)
      } else {
        // 后端未就绪，高频轮询直到连接成功
        healthTimer = setInterval(async () => {
          await checkConnection()
          if (connectionStatus.value === 'connected') {
            serverReady.value = true
            if (healthTimer) {
              clearInterval(healthTimer)
              healthTimer = setInterval(checkConnection, HEALTH_CHECK_INTERVAL)
            }
          }
        }, INITIAL_POLL_INTERVAL)
      }
    })
  }

  /** 停止定时健康检查 */
  function stopHealthCheck(): void {
    if (healthTimer) {
      clearInterval(healthTimer)
      healthTimer = null
    }
  }

  /** 更新后端地址并持久化 */
  function setBackendUrl(url: string): void {
    const trimmed = url.trim()
    backendUrl.value = trimmed || DEFAULT_BACKEND_URL
    try {
      localStorage.setItem(BACKEND_URL_STORAGE_KEY, backendUrl.value)
    } catch {
      // 持久化失败忽略
    }
    // 地址变更后立即重新检查连接
    connectionStatus.value = 'checking'
    checkConnection()
  }

  /**
   * 更新请求超时并持久化
   *
   * ponytail: 限制范围 [MIN, MAX] 避免用户误配置（如 0 或极大值）导致所有请求失败或无限挂起。
   * 与 client.ts 的 readRequestTimeoutMs 保持一致的校验逻辑。
   */
  function setRequestTimeoutMs(ms: number): void {
    const num = Number(ms)
    if (!Number.isFinite(num)) return
    const clamped = Math.min(Math.max(Math.floor(num), MIN_REQUEST_TIMEOUT_MS), MAX_REQUEST_TIMEOUT_MS)
    requestTimeoutMs.value = clamped
    try {
      localStorage.setItem(REQUEST_TIMEOUT_STORAGE_KEY, String(clamped))
    } catch {
      // 持久化失败忽略
    }
  }

  /** 设置主题模式（同步更新 UI，异步持久化到后端 settings.json 的 ChatSettings.theme） */
  function setTheme(mode: ThemeMode): void {
    theme.value = mode
    // 异步持久化到后端，失败仅记录（下次启动从后端加载会纠正）
    const settingsConfigStore = useSettingsConfigStore()
    settingsConfigStore.patchField('theme', mode).catch((e) => {
      console.error('[SETTINGS] 持久化 theme 到后端失败', e)
    })
  }

  /**
   * 应用后端 ChatSettings 加载的 theme
   *
   * 启动时由 AppLayout 调用，用后端 SSOT 值覆盖本地首屏缓存。
   * 仅当后端字段非 null 且为合法值时覆盖（null 表示用户未设置，保留本地默认）。
   */
  function applyServerChatSettings(values: ChatSettingsData): void {
    if (values.theme === 'system' || values.theme === 'light' || values.theme === 'dark') {
      theme.value = values.theme
    }
  }

  /** 测试连接（GET /health），返回是否成功 */
  async function testConnection(): Promise<boolean> {
    testing.value = true
    testResult.value = null
    try {
      const resp = await healthCheck(backendUrl.value)
      testResult.value = `连接成功（status=${resp.status}）`
      connectionStatus.value = 'connected'
      return true
    } catch (e) {
      testResult.value = e instanceof Error ? `连接失败：${e.message}` : String(e)
      connectionStatus.value = 'disconnected'
      return false
    } finally {
      testing.value = false
    }
  }

  return {
    backendUrl,
    requestTimeoutMs,
    theme,
    resolvedTheme,
    testing,
    testResult,
    connectionStatus,
    serverReady,
    setBackendUrl,
    setRequestTimeoutMs,
    setTheme,
    testConnection,
    checkConnection,
    startHealthCheck,
    stopHealthCheck,
    applyServerChatSettings
  }
})
