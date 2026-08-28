// yuemo-frontend/src/renderer/src/shortcuts/mainBridge.ts
// 主进程桥：全局快捷键的「下行同步」与「上行触发」。
// - 下行：启动时与每次注册表变更后，把 global scope 且启用的绑定全量推给主进程重注册
// - 上行：主进程回传 commandId，经 dispatchShortcut 统一分发（与 keydown 路径同入口）
import { ref } from 'vue'
import type { ShortcutSyncEntry } from '@shared/ipc'
import { dispatchShortcut, effectiveDefinitions, onShortcutsChanged } from './registry'

/** 注册失败的 commandId 列表（accelerator 被系统/其他应用占用，设置页警示用） */
export const globalRegistrationFailures = ref<string[]>([])

/** 主进程回传 commandId 的回调（引用稳定，卸载时按引用移除） */
function handleTriggered(commandId: string): void {
  dispatchShortcut(commandId)
}

/** 是否已初始化（HMR/重挂载下重复 init 为幂等 no-op） */
let initialized = false
/** 注册表变更订阅的取消函数（teardown 时调用，避免监听累积） */
let unsubscribeShortcutsChanged: (() => void) | null = null

/** 计算当前应注册到主进程的绑定（global scope 且启用中） */
function globalBindings(): ShortcutSyncEntry[] {
  return effectiveDefinitions()
    .filter((d) => d.scope === 'global' && d.enabled)
    .map((d) => ({ commandId: d.commandId, accelerator: d.keys }))
}

/** 推送绑定到主进程并记录失败列表 */
async function syncToMain(): Promise<void> {
  try {
    const result = await window.electronAPI.syncShortcuts(globalBindings())
    globalRegistrationFailures.value = result?.failedCommandIds ?? []
  } catch (e) {
    console.warn('[Shortcuts] 同步主进程全局快捷键失败', e)
  }
}

/**
 * 初始化主进程桥（AppLayout onMounted 调用一次）：
 * 启动 sync + 订阅注册表变更重 sync + 监听主进程触发回传。
 * 幂等：重复调用（HMR/重挂载）为 no-op，避免监听累积导致一次快捷键多次分发。
 */
export async function initGlobalShortcuts(): Promise<void> {
  if (initialized) return
  initialized = true
  await syncToMain()
  unsubscribeShortcutsChanged = onShortcutsChanged(() => {
    void syncToMain()
  })
  window.electronAPI?.onShortcutTriggered(handleTriggered)
}

/**
 * 拆除主进程桥（AppLayout onBeforeUnmount 调用，与 init 配对）：
 * 取消注册表变更订阅 + 移除主进程触发监听（Fix 1 后按引用可精确移除）+ 重置幂等标记。
 */
export function teardownGlobalShortcuts(): void {
  if (!initialized) return
  unsubscribeShortcutsChanged?.()
  unsubscribeShortcutsChanged = null
  window.electronAPI?.offShortcutTriggered(handleTriggered)
  initialized = false
}
