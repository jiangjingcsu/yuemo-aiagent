import { BrowserWindow, Notification } from 'electron'

/**
 * 系统通知模块
 *
 * 主进程使用 Electron 原生 Notification 发送系统通知。
 * 点击通知会聚焦主窗口，便于用户在失焦时被唤回。
 *
 * 触发场景（由渲染进程通过 IPC 调用）：
 * <ul>
 *   <li>权限询问事件到达且窗口失焦</li>
 *   <li>会话完成事件到达且窗口失焦</li>
 *   <li>会话错误事件到达</li>
 * </ul>
 */

/** 显示系统通知；点击通知时聚焦主窗口 */
export function showNotification(win: BrowserWindow, title: string, body: string): void {
  if (!Notification.isSupported()) {
    return
  }
  const notification = new Notification({ title, body })
  notification.on('click', () => {
    if (win.isMinimized()) {
      win.restore()
    }
    win.show()
    win.focus()
  })
  notification.show()
}
