import { contextBridge, ipcRenderer } from 'electron'
import {
  IpcChannel,
  type NotificationShowPayload,
  type FileReadResult,
  type FileTreeNode,
  type SaveBackgroundResult,
  type ShortcutSyncEntry,
  type ShortcutSyncResult,
  type UrlTitleResult
} from '../shared/ipc'

/**
 * 预加载脚本
 *
 * 通过 contextBridge 暴露受限的 electronAPI 到渲染进程，隔离 Node 能力。
 * 渲染进程只能调用此处显式暴露的方法，无法直接访问 ipcRenderer / Node API。
 *
 * 暴露的方法：
 * <ul>
 *   <li>showNotification(title, body) — 转发到主进程原生通知</li>
 *   <li>onTrayShowWindow(callback) — 监听托盘双击事件</li>
 *   <li>focusWindow() — 请求主进程聚焦窗口</li>
 *   <li>isWindowFocused() — 查询窗口是否聚焦（Promise）</li>
 * </ul>
 */
/** onShortcutTriggered 的原始回调 → 包装监听 注册表（off 按引用精确移除，避免引用不匹配导致监听累积） */
const shortcutTriggeredWrappers = new WeakMap<
  (commandId: string) => void,
  (_event: unknown, commandId: string) => void
>()

const electronAPI = {
  showNotification: (title: string, body: string): void => {
    const payload: NotificationShowPayload = { title, body }
    ipcRenderer.send(IpcChannel.NOTIFICATION_SHOW, payload)
  },
  onTrayShowWindow: (callback: () => void): void => {
    ipcRenderer.on(IpcChannel.TRAY_SHOW_WINDOW, () => callback())
  },
  focusWindow: (): void => {
    ipcRenderer.send(IpcChannel.WINDOW_FOCUS)
  },
  isWindowFocused: (): Promise<boolean> => ipcRenderer.invoke(IpcChannel.WINDOW_IS_FOCUSED),
  /** 窗口最小化 */
  minimizeWindow: (): void => {
    ipcRenderer.send(IpcChannel.WINDOW_MINIMIZE)
  },
  /** 窗口最大化/还原切换 */
  toggleMaximizeWindow: (): void => {
    ipcRenderer.send(IpcChannel.WINDOW_MAXIMIZE_TOGGLE)
  },
  /** 窗口关闭（最小化到托盘） */
  closeWindow: (): void => {
    ipcRenderer.send(IpcChannel.WINDOW_CLOSE)
  },
  /** 开关开发者工具（F12 固定行为快捷键转发到主进程） */
  toggleDevTools: (): void => {
    ipcRenderer.send(IpcChannel.APP_TOGGLE_DEVTOOLS)
  },
  /** 监听窗口最大化状态变化 */
  onMaximizeChange: (callback: (isMaximized: boolean) => void): void => {
    ipcRenderer.on(IpcChannel.WINDOW_MAXIMIZE_CHANGE, (_event, isMaximized: boolean) =>
      callback(isMaximized)
    )
  },
  /** 打开文件夹选择对话框，返回选择的路径，取消则返回 null */
  selectDirectory: (): Promise<string | null> =>
    ipcRenderer.invoke(IpcChannel.DIALOG_OPEN_DIRECTORY),
  /** 用系统默认应用打开文件（如点击代码引用链接在编辑器中打开），filePath 需为绝对路径 */
  openFile: (filePath: string): Promise<void> =>
    ipcRenderer.invoke(IpcChannel.SHELL_OPEN_PATH, filePath),
  /** 在系统文件管理器中定位并选中文件/目录，filePath 需为绝对路径 */
  showItemInFolder: (filePath: string): Promise<void> =>
    ipcRenderer.invoke(IpcChannel.SHELL_SHOW_ITEM_IN_FOLDER, filePath),
  /** 在系统文件管理器中打开本应用数据存储目录（~/.yuemoagent） */
  openHomeDirectory: (): Promise<void> =>
    ipcRenderer.invoke(IpcChannel.SHELL_OPEN_HOME),
  /** 读取文件内容（用于右边栏文件预览），filePath 需为绝对路径 */
  readFileContent: (filePath: string): Promise<FileReadResult | null> =>
    ipcRenderer.invoke(IpcChannel.FILE_READ_CONTENT, filePath),
  /** 保存自定义背景原图到应用数据目录并生成缩略图，返回 { originalPath, thumbPath }，失败返回 null */
  saveBackground: (dataUrl: string): Promise<SaveBackgroundResult | null> =>
    ipcRenderer.invoke(IpcChannel.FILE_SAVE_BACKGROUND, dataUrl),
  /** 读取自定义背景的小尺寸缩略图为 data URL（不存在则按原图懒生成），失败返回 null */
  readBackgroundThumb: (originalPath: string): Promise<string | null> =>
    ipcRenderer.invoke(IpcChannel.FILE_READ_BACKGROUND_THUMB, originalPath),
  /** 删除指定的自定义背景原图（含其缩略图；filePath 需为保存时返回的绝对路径），返回是否成功 */
  deleteBackground: (filePath: string): Promise<boolean> =>
    ipcRenderer.invoke(IpcChannel.FILE_DELETE_BACKGROUND, filePath),
  /** 递归列出目录下的文件树（用于标题栏「文档管理」按钮），dirPath 需为绝对路径 */
  listFileTree: (dirPath: string): Promise<FileTreeNode[]> =>
    ipcRenderer.invoke(IpcChannel.FILE_LIST_TREE, dirPath),
  /** 批量判断路径是否存在，返回真实存在的路径数组（正文路径转超链接用） */
  pathsExist: (paths: string[]): Promise<string[]> =>
    ipcRenderer.invoke(IpcChannel.FILE_PATHS_EXIST, paths),
  /** 列出某目录下全部图片文件绝对路径（图片查看器同目录相邻浏览），dirPath 需为绝对路径 */
  listImages: (dirPath: string): Promise<string[]> =>
    ipcRenderer.invoke(IpcChannel.FILE_LIST_IMAGES, dirPath),
  /** 用系统默认浏览器打开 URL（点击右边栏网站 tab 中的 URL） */
  openExternalUrl: (url: string): Promise<void> =>
    ipcRenderer.invoke(IpcChannel.SHELL_OPEN_URL, url),
  /** 抓取 URL 页面标题（主进程 fetch 绕过 CORS），失败返回 null */
  fetchUrlTitle: (url: string): Promise<UrlTitleResult | null> =>
    ipcRenderer.invoke(IpcChannel.URL_FETCH_TITLE, url),
  /** 全量同步全局快捷键绑定到主进程（注销旧+注册新），返回注册失败的 commandId 列表 */
  syncShortcuts: (bindings: ShortcutSyncEntry[]): Promise<ShortcutSyncResult> =>
    ipcRenderer.invoke(IpcChannel.SHORTCUT_SYNC, bindings),
  /** 监听全局快捷键被按下（主进程回传 commandId，渲染进程统一分发）；需保持引用稳定以便卸载时移除 */
  onShortcutTriggered: (callback: (commandId: string) => void): void => {
    const wrapper = (_event: unknown, commandId: string) => callback(commandId)
    shortcutTriggeredWrappers.set(callback, wrapper)
    ipcRenderer.on(IpcChannel.SHORTCUT_TRIGGERED, wrapper)
  },
  /** 移除 onShortcutTriggered 注册的监听（避免 HMR/重挂载导致监听累积、一次快捷键触发多次） */
  offShortcutTriggered: (callback: (commandId: string) => void): void => {
    const wrapper = shortcutTriggeredWrappers.get(callback)
    if (wrapper) {
      ipcRenderer.removeListener(IpcChannel.SHORTCUT_TRIGGERED, wrapper)
      shortcutTriggeredWrappers.delete(callback)
    }
  }
}

contextBridge.exposeInMainWorld('electronAPI', electronAPI)
