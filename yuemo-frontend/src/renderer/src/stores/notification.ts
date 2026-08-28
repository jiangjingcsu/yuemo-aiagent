// 通知 store：通知队列 + IPC 转发到主进程原生通知
import { defineStore } from 'pinia'
import { ref } from 'vue'

/** 通知项 */
export interface NotificationItem {
  id: string
  title: string
  body: string
  createdAt: string
}

export const useNotificationStore = defineStore('notification', () => {
  /** 通知队列（前端展示用） */
  const queue = ref<NotificationItem[]>([])

  /**
   * 发送通知
   *
   * 窗口失焦时通过 IPC 调用主进程原生 Notification；force=true 时强制发送
   * （用于 session.error 等需要始终提醒的场景）。同时入队前端通知列表。
   */
  async function notify(title: string, body: string, force = false): Promise<void> {
    queue.value.push({
      id: genId(),
      title,
      body,
      createdAt: new Date().toISOString()
    })
    try {
      const focused = force ? false : await window.electronAPI?.isWindowFocused()
      if (!focused) {
        window.electronAPI?.showNotification(title, body)
      }
    } catch {
      // electronAPI 不可用时静默忽略
    }
  }

  /** 错误通知便捷方法（标题固定"错误"，force=true 强制提醒） */
  async function error(body: string): Promise<void> {
    await notify('错误', body, true)
  }

  /** 成功通知便捷方法（标题固定"成功"） */
  async function success(body: string): Promise<void> {
    await notify('成功', body)
  }

  /** 清空通知队列 */
  function clear(): void {
    queue.value = []
  }

  return { queue, notify, error, success, clear }
})

/** 生成唯一 id */
function genId(): string {
  if (typeof crypto !== 'undefined' && 'randomUUID' in crypto) {
    return crypto.randomUUID()
  }
  return `id-${Date.now()}-${Math.random().toString(36).slice(2)}`
}
