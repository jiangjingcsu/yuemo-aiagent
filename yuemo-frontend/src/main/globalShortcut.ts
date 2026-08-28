import { BrowserWindow, globalShortcut } from 'electron'
import { IpcChannel, type ShortcutSyncEntry, type ShortcutSyncResult } from '../shared/ipc'

/**
 * 全局快捷键模块（sync 模型）
 *
 * 渲染进程注册表是唯一真相源：启动时与每次改键后经 SHORTCUT_SYNC 全量推送绑定，
 * 主进程逐个注销旧注册、按新绑定重新注册；按下时经 SHORTCUT_TRIGGERED 回传 commandId，
 * 由渲染进程 dispatcher 统一分发（handler 不感知来源）。
 *
 * 注册失败（accelerator 被系统/其他应用占用）不抛错，收集失败列表回传，
 * 设置页对应行显示「被系统占用」警示。
 *
 * ponytail: 渲染进程加载完成前（SYNC 到达前）无全局快捷键可用——启动瞬间窗口未被
 * 快捷键唤起可接受；若将来要求启动即可用，可在主进程内置一份默认绑定作引导注册。
 */

/** 当前已注册的全局快捷键（accelerator → commandId） */
const registeredAccelerators = new Map<string, string>()

/**
 * 全量同步全局快捷键：注销全部旧注册，按 bindings 重新注册。
 * 返回注册失败的 commandId 列表（不抛错，调用方按需提示）。
 */
export function syncGlobalShortcuts(win: BrowserWindow, bindings: ShortcutSyncEntry[]): ShortcutSyncResult {
  // 逐个注销自己注册的键（不用 unregisterAll，避免波及第三方注册）
  for (const accelerator of registeredAccelerators.keys()) {
    globalShortcut.unregister(accelerator)
  }
  registeredAccelerators.clear()

  const failedCommandIds: string[] = []
  for (const { commandId, accelerator } of bindings) {
    const ok = globalShortcut.register(accelerator, () => {
      if (!win.isDestroyed()) {
        win.webContents.send(IpcChannel.SHORTCUT_TRIGGERED, commandId)
      }
    })
    if (ok) {
      registeredAccelerators.set(accelerator, commandId)
    } else {
      failedCommandIds.push(commandId)
    }
  }
  return { failedCommandIds }
}

/** 注销全部已注册全局快捷键（应用退出前调用） */
export function unregisterGlobalShortcut(): void {
  for (const accelerator of registeredAccelerators.keys()) {
    globalShortcut.unregister(accelerator)
  }
  registeredAccelerators.clear()
}
