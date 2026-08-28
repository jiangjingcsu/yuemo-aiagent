// IPC 通道常量与载荷类型（主进程 / 渲染进程共享）
// 集中定义通道名，避免主进程与 preload 字符串硬编码不一致

export const IpcChannel = {
  /** 渲染进程 → 主进程：显示系统通知 */
  NOTIFICATION_SHOW: 'notification:show',
  /** 主进程 → 渲染进程：托盘双击 / 菜单触发显示主窗口 */
  TRAY_SHOW_WINDOW: 'tray:show-window',
  /** 渲染进程 → 主进程：请求聚焦主窗口 */
  WINDOW_FOCUS: 'window:focus',
  /** 渲染进程 → 主进程（invoke）：查询主窗口是否聚焦 */
  WINDOW_IS_FOCUSED: 'window:is-focused',
  /** 渲染进程 → 主进程：窗口最小化 */
  WINDOW_MINIMIZE: 'window:minimize',
  /** 渲染进程 → 主进程：窗口最大化/还原切换 */
  WINDOW_MAXIMIZE_TOGGLE: 'window:maximize-toggle',
  /** 渲染进程 → 主进程：窗口关闭（直接退出应用） */
  WINDOW_CLOSE: 'window:close',
  /** 主进程 → 渲染进程：窗口最大化状态变化 */
  WINDOW_MAXIMIZE_CHANGE: 'window:maximize-change',
  /** 渲染进程 → 主进程（invoke）：打开文件夹选择对话框 */
  DIALOG_OPEN_DIRECTORY: 'dialog:open-directory',
  /** 渲染进程 → 主进程（invoke）：用系统默认应用打开文件（如编辑器打开代码文件） */
  SHELL_OPEN_PATH: 'shell:open-path',
  /** 渲染进程 → 主进程（invoke）：在系统文件管理器中定位并选中文件/目录 */
  SHELL_SHOW_ITEM_IN_FOLDER: 'shell:show-item-in-folder',
  /** 渲染进程 → 主进程（invoke）：在系统文件管理器中打开本应用数据存储目录（~/.yuemoagent） */
  SHELL_OPEN_HOME: 'shell:open-home',
  /** 渲染进程 → 主进程（invoke）：读取文件内容（用于右边栏文件预览） */
  FILE_READ_CONTENT: 'file:read-content',
  /** 渲染进程 → 主进程（invoke）：递归列出目录下的文件树（用于标题栏「文档管理」按钮） */
  FILE_LIST_TREE: 'file:list-tree',
  /** 渲染进程 → 主进程（invoke）：用系统默认浏览器打开 URL（点击网站 tab 中的 URL） */
  SHELL_OPEN_URL: 'shell:open-url',
  /** 渲染进程 → 主进程（invoke）：抓取 URL 页面标题（绕过 CORS，用于右边栏网站列表展示） */
  URL_FETCH_TITLE: 'url:fetch-title',
  /** 渲染进程 → 主进程（invoke）：全量同步全局快捷键绑定（注销旧的+注册新的，返回注册失败列表） */
  SHORTCUT_SYNC: 'shortcut:sync',
  /** 主进程 → 渲染进程：全局快捷键被按下（回传 commandId，渲染进程统一分发） */
  SHORTCUT_TRIGGERED: 'shortcut:triggered',
  /** 渲染进程 → 主进程（invoke）：保存自定义背景原图到应用数据目录，返回原图与缩略图路径 */
  FILE_SAVE_BACKGROUND: 'file:save-background',
  /** 渲染进程 → 主进程（invoke）：删除已保存的自定义背景原图（含其缩略图），返回是否成功 */
  FILE_DELETE_BACKGROUND: 'file:delete-background',
  /** 渲染进程 → 主进程（invoke）：读取自定义背景的小尺寸缩略图（不存在则按原图生成），返回 data URL */
  FILE_READ_BACKGROUND_THUMB: 'file:read-background-thumb',
  /** 渲染进程 → 主进程（invoke）：批量判断路径是否存在，返回真实存在的路径数组（正文路径转超链接用） */
  FILE_PATHS_EXIST: 'file:paths-exist',
  /** 渲染进程 → 主进程（invoke）：列出某目录下全部图片文件绝对路径（用于图片查看器同目录相邻浏览） */
  FILE_LIST_IMAGES: 'file:list-images',
  /** 渲染进程 → 主进程：开关开发者工具（F12 固定行为快捷键调用） */
  APP_TOGGLE_DEVTOOLS: 'app:toggle-devtools'
} as const

/** notification:show 载荷 */
export interface NotificationShowPayload {
  title: string
  body: string
}

/** file:read-content 返回结果 */
export interface FileReadResult {
  /** 文本文件为 UTF-8 内容；图片文件为 base64 data URL（此时 isImage=true） */
  content: string
  size: number
  truncated: boolean
  /** 是否图片文件（用于前端决定用 <img> 展示而非文本高亮） */
  isImage?: boolean
}

/** file:save-background 返回结果：原图路径 + 缩略图路径（缩略图生成失败时为 null） */
export interface SaveBackgroundResult {
  /** 原图写盘绝对路径（localStorage 持久化凭据） */
  originalPath: string
  /** 小尺寸缩略图绝对路径（设置页陈列用；生成失败可为 null，前端按原图路径规则回退推导） */
  thumbPath: string | null
}

/** 图片扩展名集合，用于文件预览时区分「用 <img> 显示」与「作文本高亮」 */
export const IMAGE_EXTENSIONS = ['png', 'jpg', 'jpeg', 'gif', 'svg', 'webp', 'bmp', 'ico']

/** 判断路径是否为图片文件（忽略大小写） */
export function isImagePath(path: string): boolean {
  const ext = path.split('.').pop()?.toLowerCase() ?? ''
  return IMAGE_EXTENSIONS.includes(ext)
}

/** url:fetch-title 返回结果：成功返回 title，失败返回 null */
export interface UrlTitleResult {
  title: string
}

/** 文件读取大小上限（5MB），超过则截断 */
export const FILE_READ_MAX_SIZE = 5 * 1024 * 1024

/** URL 标题抓取超时（5s）与解析读取字节上限（64KB，<title> 通常在头部） */
export const URL_FETCH_TIMEOUT_MS = 5000
export const URL_FETCH_READ_LIMIT = 64 * 1024

/**
 * 文件树节点（file:list-tree 返回）。
 * 主进程递归读取目录后返回此结构的数组，前端在 DocumentTree 组件中转换为 NTree 所需格式。
 */
export interface FileTreeNode {
  /** 节点 basename（显示用） */
  name: string
  /** 绝对路径（点击后用于在右边栏打开 FilePreview） */
  path: string
  /** 节点类型：directory 目录 / file 文件 */
  type: 'directory' | 'file'
  /** 子节点（仅 directory 有，空目录为空数组，文件无此字段） */
  children?: FileTreeNode[]
}

/** shortcut:sync 单条绑定：commandId → accelerator（Electron accelerator 语法） */
export interface ShortcutSyncEntry {
  commandId: string
  accelerator: string
}

/** shortcut:sync 返回结果：注册失败的 commandId 列表（键被系统/其他应用占用） */
export interface ShortcutSyncResult {
  failedCommandIds: string[]
}
