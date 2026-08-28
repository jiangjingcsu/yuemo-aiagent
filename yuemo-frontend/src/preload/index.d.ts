// window.electronAPI 类型声明（主进程 / 渲染进程共享）
// 通过 contextBridge 暴露的 API 形状，供渲染进程 TypeScript 识别 window.electronAPI

import type {
  FileReadResult,
  FileTreeNode,
  SaveBackgroundResult,
  ShortcutSyncEntry,
  ShortcutSyncResult,
  UrlTitleResult
} from '../shared/ipc'

export interface ElectronAPI {
  /** 显示系统通知（转发到主进程原生 Notification） */
  showNotification: (title: string, body: string) => void
  /** 监听托盘双击 / 菜单显示窗口事件 */
  onTrayShowWindow: (callback: () => void) => void
  /** 请求主进程聚焦主窗口 */
  focusWindow: () => void
  /** 查询主窗口是否聚焦 */
  isWindowFocused: () => Promise<boolean>
  /** 窗口最小化 */
  minimizeWindow: () => void
  /** 窗口最大化/还原切换 */
  toggleMaximizeWindow: () => void
  /** 窗口关闭（直接退出应用） */
  closeWindow: () => void
  /** 开关开发者工具（F12 固定行为快捷键转发到主进程） */
  toggleDevTools: () => void
  /** 监听窗口最大化状态变化 */
  onMaximizeChange: (callback: (isMaximized: boolean) => void) => void
  /** 打开文件夹选择对话框，返回选择的路径，取消则返回 null */
  selectDirectory: () => Promise<string | null>
  /** 用系统默认应用打开文件（如点击代码引用链接在编辑器中打开），filePath 需为绝对路径 */
  openFile: (filePath: string) => Promise<void>
  /** 在系统文件管理器中定位并选中文件/目录，filePath 需为绝对路径 */
  showItemInFolder: (filePath: string) => Promise<void>
  /** 在系统文件管理器中打开本应用数据存储目录（~/.yuemoagent） */
  openHomeDirectory: () => Promise<void>
  /** 读取文件内容（用于右边栏文件预览），filePath 需为绝对路径 */
  readFileContent: (filePath: string) => Promise<FileReadResult | null>
  /** 保存自定义背景原图到应用数据目录并生成缩略图，返回 { originalPath, thumbPath }，失败返回 null */
  saveBackground: (dataUrl: string) => Promise<SaveBackgroundResult | null>
  /** 读取自定义背景的小尺寸缩略图为 data URL（不存在则按原图懒生成），失败返回 null */
  readBackgroundThumb: (originalPath: string) => Promise<string | null>
  /** 删除指定的自定义背景原图（含其缩略图；filePath 需为保存时返回的绝对路径），返回是否成功 */
  deleteBackground: (filePath: string) => Promise<boolean>
  /** 递归列出目录下的文件树（用于标题栏「文档管理」按钮），dirPath 需为绝对路径 */
  listFileTree: (dirPath: string) => Promise<FileTreeNode[]>
  /** 批量判断路径是否存在，返回真实存在的路径数组（正文路径转超链接用） */
  pathsExist: (paths: string[]) => Promise<string[]>
  /** 列出某目录下全部图片文件绝对路径（图片查看器同目录相邻浏览），dirPath 需为绝对路径 */
  listImages: (dirPath: string) => Promise<string[]>
  /** 用系统默认浏览器打开 URL（点击网站 tab 中的 URL） */
  openExternalUrl: (url: string) => Promise<void>
  /** 抓取 URL 页面标题（主进程 fetch 绕过 CORS），失败返回 null */
  fetchUrlTitle: (url: string) => Promise<UrlTitleResult | null>
  /** 全量同步全局快捷键绑定到主进程（注销旧+注册新），返回注册失败的 commandId 列表 */
  syncShortcuts: (bindings: ShortcutSyncEntry[]) => Promise<ShortcutSyncResult>
  /** 监听全局快捷键被按下（主进程回传 commandId，渲染进程统一分发） */
  onShortcutTriggered: (callback: (commandId: string) => void) => void
  /** 移除 onShortcutTriggered 注册的监听（AppLayout 卸载时调用，防止监听累积） */
  offShortcutTriggered: (callback: (commandId: string) => void) => void
}

declare global {
  interface Window {
    electronAPI: ElectronAPI
  }
}
