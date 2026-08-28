import { app, BrowserWindow, dialog, ipcMain, shell, nativeImage } from 'electron'
import { join } from 'path'
import { readFile, readdir, stat, writeFile, mkdir, unlink } from 'fs/promises'
import { execFile } from 'child_process'
import { promisify } from 'util'
import {
  IpcChannel,
  FILE_READ_MAX_SIZE,
  URL_FETCH_TIMEOUT_MS,
  URL_FETCH_READ_LIMIT,
  isImagePath,
  type NotificationShowPayload,
  type FileReadResult,
  type FileTreeNode,
  type SaveBackgroundResult,
  type ShortcutSyncEntry,
  type UrlTitleResult
} from '../shared/ipc'
import { showNotification } from './notification'
import { syncGlobalShortcuts } from './globalShortcut'

/**
 * 图片扩展名 → MIME subtype（拼成 image/<subtype>）。
 * ponytail: 仅覆盖常见位图；svg 是文本格式但同样以图展示，MIME 特殊为 svg+xml，
 * 其余扩展名在 isImagePath 白名单内，这里兜底用原始扩展名。
 */
function extToMimeSubtype(path: string): string {
  const ext = path.split('.').pop()?.toLowerCase() ?? ''
  if (ext === 'svg') return 'svg+xml'
  return ext
}

/**
 * IPC handler 注册模块
 *
 * 集中注册主进程侧的 IPC 监听器，转发到具体模块：
 * <ul>
 *   <li>notification:show → 调用原生 Notification</li>
 *   <li>window:focus → 聚焦主窗口</li>
 *   <li>window:is-focused → 查询窗口聚焦状态（invoke）</li>
 *   <li>window:minimize → 最小化窗口</li>
 *   <li>window:maximize-toggle → 最大化/还原切换</li>
 *   <li>window:close → 直接退出应用（app.quit）</li>
 *   <li>shortcut:sync → 全量重注册全局快捷键</li>
 * </ul>
 */

/**
 * 单层列出目录下的文件/子目录（file:list-tree handler 内部使用）。
 *
 * - 用 readdir withFileTypes 一次性拿到 Dirent，避免对每个条目单独 stat
 * - 只读取当前层，不递归——深层节点由渲染进程展开时再逐层请求，与主流 IDE 的懒加载一致
 * - 目录优先于文件、各自按名称字母序排序，与 IDEA Project 视图一致
 * - 通过系统隐藏属性过滤：隐藏条目（如 Windows 下 .git）不展示，其余全量展示
 * - 目录节点返回 children: []（空数组表示「未加载」，前端据此标记可展开），
 *   文件节点无 children（叶子）
 *
 * ponytail: Node 原生 fs.stat 读不到 Windows 隐藏标志，因此按隐藏属性过滤时
 * 需对当前层调用一次 powershell 获取隐藏条目集合——每展开一层一次系统调用，
 * 层级深/大仓库时该处成为性能瓶颈。项目目录通常层级有限可接受；若后续遇到超深仓库，
 * 可改为在根层一次性递归收集隐藏路径并缓存，无需重构结构。
 */
const execFileAsync = promisify(execFile)

/**
 * 读取一个目录下所有「隐藏属性」条目名（仅 Windows 生效）。
 *
 * 通过 powershell 的 Get-ChildItem -Force 一次性拿到该层全部条目（含隐藏），
 * 再按 Attributes 中是否含 Hidden 过滤出隐藏项的名称集合，供文件树过滤使用。
 * 调用失败或非 Windows 平台时返回空集合——此时等价于不隐藏任何条目，
 * 保证文件树至少能显示全部内容（降级语义，不抛错）。
 */
async function listHiddenNames(dirPath: string): Promise<Set<string>> {
  if (process.platform !== 'win32') {
    return new Set()
  }
  try {
    const { stdout } = await execFileAsync('powershell.exe', [
      '-NoProfile',
      '-NonInteractive',
      '-Command',
      `Get-ChildItem -Force -LiteralPath ${JSON.stringify(dirPath)} | Where-Object { $_.Attributes -band [System.IO.FileAttributes]::Hidden } | ForEach-Object { $_.Name }`
    ])
    return new Set(stdout.split(/\r?\n/).filter((name) => name.length > 0))
  } catch (err) {
    // 读取失败时降级：不隐藏任何条目，避免文件树为空
    return new Set()
  }
}

async function listDirTree(dirPath: string): Promise<FileTreeNode[]> {
  const entries = await readdir(dirPath, { withFileTypes: true })
  const hidden = await listHiddenNames(dirPath)
  const dirs = entries
    .filter((e) => e.isDirectory() && !hidden.has(e.name))
    .sort((a, b) => a.name.localeCompare(b.name))
  const files = entries
    .filter((e) => e.isFile() && !hidden.has(e.name))
    .sort((a, b) => a.name.localeCompare(b.name))

  // ponytail: 目录节点固定返回空数组（表示「尚未加载」），前端据此显示展开箭头，
  // 展开时再请求该子目录的子节点。空目录与未加载目录的区分点在于「再次 request 后返回空」，
  // 而非在此刻预判——避免为判断空目录而多读一层造成额外系统调用。
  const nodes: FileTreeNode[] = [
    ...dirs.map((d) => {
      const fullPath = join(dirPath, d.name)
      return { name: d.name, path: fullPath, type: 'directory', children: [] } as FileTreeNode
    }),
    ...files.map((f) => {
      const fullPath = join(dirPath, f.name)
      return { name: f.name, path: fullPath, type: 'file' } as FileTreeNode
    })
  ]
  return nodes
}

/**
 * 自定义背景缩略图尺寸上限（2x 缩略图窗口 72×48，保证高分屏清晰且文件极小）。
 * 设置页陈列只用缩略图，完整原图仅按需加载当前激活的那一张，避免多张大图全部驻留内存。
 */
const THUMB_MAX_WIDTH = 144
const THUMB_MAX_HEIGHT = 96

/** 自定义背景原图路径 → 缩略图路径（规则确定：同名前缀加 -thumb，统一 jpg 格式） */
function thumbPathFor(originalPath: string): string {
  const dot = originalPath.lastIndexOf('.')
  const base = dot > 0 ? originalPath.slice(0, dot) : originalPath
  return `${base}-thumb.jpg`
}

/** 自定义背景存放目录（~/.yuemoagent/backgrounds/），保存/删除/读缩略图三处共用 */
function backgroundsDir(): string {
  return join(app.getPath('home'), '.yuemoagent', 'backgrounds')
}

/** Buffer + MIME → base64 data URL（图片类 IPC 结果统一走此格式） */
function bufferToDataUrl(buffer: Buffer, mime: string): string {
  return `data:${mime};base64,${buffer.toString('base64')}`
}

/**
 * 确保指定自定义背景原图存在小尺寸缩略图：不存在则用 nativeImage 解码原图、
 * 等比缩放到 THUMB_MAX 尺寸内后写盘（jpg）。
 * 返回缩略图路径；生成失败返回 null（此时调用方按需回退读原图）。
 */
async function ensureThumb(originalPath: string): Promise<string | null> {
  const thumb = thumbPathFor(originalPath)
  try {
    await stat(thumb)
    return thumb
  } catch {
    // 缩略图不存在，走生成逻辑
  }
  try {
    const image = nativeImage.createFromPath(originalPath)
    if (image.isEmpty()) return null
    const { width, height } = image.getSize()
    if (!width || !height) return null
    const scale = Math.min(THUMB_MAX_WIDTH / width, THUMB_MAX_HEIGHT / height, 1)
    const resized = image.resize({
      width: Math.max(1, Math.round(width * scale)),
      height: Math.max(1, Math.round(height * scale))
    })
    await writeFile(thumb, resized.toJPEG(80))
    return thumb
  } catch {
    return null
  }
}

export function registerIpc(win: BrowserWindow): void {
  ipcMain.on(IpcChannel.NOTIFICATION_SHOW, (_event, payload: NotificationShowPayload) => {
    showNotification(win, payload.title, payload.body)
  })

  ipcMain.on(IpcChannel.WINDOW_FOCUS, () => {
    if (win.isMinimized()) {
      win.restore()
    }
    win.show()
    win.focus()
  })

  ipcMain.handle(IpcChannel.WINDOW_IS_FOCUSED, () => win.isFocused())

  // 全量同步全局快捷键绑定（启动恢复 + 改键后推送；返回注册失败列表供设置页警示）
  ipcMain.handle(
    IpcChannel.SHORTCUT_SYNC,
    (_event, bindings: ShortcutSyncEntry[]) => syncGlobalShortcuts(win, bindings)
  )

  // 窗口最小化
  ipcMain.on(IpcChannel.WINDOW_MINIMIZE, () => {
    win.minimize()
  })

  // 窗口最大化/还原切换
  ipcMain.on(IpcChannel.WINDOW_MAXIMIZE_TOGGLE, () => {
    if (win.isMaximized()) {
      win.unmaximize()
    } else {
      win.maximize()
    }
  })

  // 窗口关闭（直接退出应用）
  ipcMain.on(IpcChannel.WINDOW_CLOSE, () => {
    app.quit()
  })

  // 最大化状态变化时通知渲染进程
  win.on('maximize', () => {
    win.webContents.send(IpcChannel.WINDOW_MAXIMIZE_CHANGE, true)
  })
  win.on('unmaximize', () => {
    win.webContents.send(IpcChannel.WINDOW_MAXIMIZE_CHANGE, false)
  })

  // 开关开发者工具（F12 固定行为快捷键；生产环境也生效，便于排查渲染进程问题）
  ipcMain.on(IpcChannel.APP_TOGGLE_DEVTOOLS, () => {
    if (win.webContents.isDevToolsOpened()) {
      win.webContents.closeDevTools()
    } else {
      win.webContents.openDevTools({ mode: 'right' })
    }
  })

  // 打开文件夹选择对话框
  ipcMain.handle(IpcChannel.DIALOG_OPEN_DIRECTORY, async () => {
    const result = await dialog.showOpenDialog(win, {
      title: '选择工作目录',
      properties: ['openDirectory'],
      buttonLabel: '选择此文件夹'
    })
    if (result.canceled || result.filePaths.length === 0) {
      return null
    }
    return result.filePaths[0]
  })

  // 用系统默认应用打开文件（如点击 markdown 中的 file_path:line_number 链接在编辑器中打开）
  // ponytail: shell.openPath 跨平台用系统默认应用打开；路径由渲染进程解析为绝对路径后传入
  ipcMain.handle(IpcChannel.SHELL_OPEN_PATH, async (_event, filePath: string) => {
    if (!filePath) {
      return
    }
    await shell.openPath(filePath)
  })

  // 在系统文件管理器中定位并选中文件/目录（右键菜单「在文件管理器中显示」）
  ipcMain.handle(IpcChannel.SHELL_SHOW_ITEM_IN_FOLDER, async (_event, filePath: string) => {
    if (!filePath) return
    shell.showItemInFolder(filePath)
  })

  // 在系统文件管理器中打开本应用数据存储目录（~/.yuemoagent）
  // ponytail: 渲染进程沙箱内无法访问 os.homedir()，由主进程用 app.getPath('home') 拼接 .yuemoagent 后打开。
  // 路径约定与后端 WorkspaceLayout.resolveBaseDir() 一致（~/.yuemoagent），后端的 yuemoagent.baseDir 重定向
  // 仅用于自检隔离，生产环境不设置，前端无需感知。
  ipcMain.handle(IpcChannel.SHELL_OPEN_HOME, async () => {
    const targetPath = join(app.getPath('home'), '.yuemoagent')
    console.log('[ipc] SHELL_OPEN_HOME 收到调用，目标路径:', targetPath)
    const err = await shell.openPath(targetPath)
    if (err) {
      console.error('[ipc] SHELL_OPEN_HOME 打开失败:', err)
    } else {
      console.log('[ipc] SHELL_OPEN_HOME 打开成功')
    }
  })

  // 读取文件内容（用于右边栏文件预览 tab）
  // ponytail: 文本文件 5MB 上限防止撑爆渲染进程内存；图片读取为 base64 data URL 由前端 <img> 原图显示，
  // 图片不做文本截断（截断会破坏 data URL），体积展示交给 <img> 穿容器自适应，避免像文本那样卡死渲染进程
  ipcMain.handle(
    IpcChannel.FILE_READ_CONTENT,
    async (_event, filePath: string): Promise<FileReadResult | null> => {
      if (!filePath) {
        return null
      }
      try {
        const stats = await stat(filePath)
        const size = stats.size
        if (isImagePath(filePath)) {
          // 图片：读取为 base64 data URL，type 由扩展名映射 MIME
          const buffer = await readFile(filePath)
          const mime = `image/${extToMimeSubtype(filePath)}`
          const content = bufferToDataUrl(buffer, mime)
          return { content, size, truncated: false, isImage: true }
        }
        const truncated = size > FILE_READ_MAX_SIZE
        const buffer = await readFile(filePath, { encoding: 'utf-8' })
        const content = truncated ? buffer.slice(0, FILE_READ_MAX_SIZE) : buffer
        return { content, size, truncated, isImage: false }
      } catch {
        return null
      }
    }
  )

  // 列出某目录下全部图片文件绝对路径（图片查看器「同目录相邻浏览」用），按文件名字母序返回。
  // ponytail: 复用 readdir + isImagePath，不递归；单层目录图片遍历足够，与文件树懒加载层级一致。
  // 顺序与 listDirTree 的文件排序一致（名称字母序），保证「上一张/下一张」环游顺序可预期。
  ipcMain.handle(
    IpcChannel.FILE_LIST_IMAGES,
    async (_event, dirPath: string): Promise<string[]> => {
      if (!dirPath) {
        return []
      }
      try {
        const entries = await readdir(dirPath, { withFileTypes: true })
        return entries
          .filter((e) => e.isFile() && isImagePath(e.name))
          .map((e) => e.name)
          .sort((a, b) => a.localeCompare(b))
          .map((name) => join(dirPath, name))
      } catch {
        // 目录不存在/无权限时返回空列表，查看器退化为单图
        return []
      }
    }
  )

  // 保存自定义背景原图到应用数据目录（~/.yuemoagent/backgrounds/），并同步生成小尺寸缩略图
  // ponytail: 背景图写盘后仅存绝对路径到 localStorage，避免超大 base64 撑爆 localStorage 配额。
  // 渲染时完整原图只按需读取「当前激活」的那一张；设置页陈列统一走缩略图（几 KB），不把多张大图读进内存。
  // 文件名带时间戳保证唯一，支持用户添加多张自定义背景而不互相覆盖。
  // 输入为完整 data URL（data:<mime>;base64,<data>），主进程剥离前缀后把二进制写盘。
  ipcMain.handle(
    IpcChannel.FILE_SAVE_BACKGROUND,
    async (_event, dataUrl: string): Promise<SaveBackgroundResult | null> => {
      if (!dataUrl || !dataUrl.startsWith('data:image/')) {
        return null
      }
      try {
        const comma = dataUrl.indexOf(',')
        if (comma < 0) return null
        // header 形如 "image/png;base64"，取 mime 的 subtype 作扩展名
        const mime = dataUrl.slice(5, comma).split(';')[0]
        const ext = mime.split('/')[1] ?? 'png'
        const base64 = dataUrl.slice(comma + 1)
        const buffer = Buffer.from(base64, 'base64')
        const dir = backgroundsDir()
        await mkdir(dir, { recursive: true })
        const target = join(dir, `custom-${Date.now()}.${ext}`)
        await writeFile(target, buffer)
        const thumbPath = await ensureThumb(target)
        return { originalPath: target, thumbPath }
      } catch {
        return null
      }
    }
  )

  // 删除指定的自定义背景原图及其缩略图（设置页预览框右上角 ×；每个文件独立删除）
  // ponytail: 边界校验文件必须位于 backgrounds 目录内，防止渲染进程误传任意路径删文件；目录不存在/失败返回 false
  ipcMain.handle(IpcChannel.FILE_DELETE_BACKGROUND, async (_event, filePath: string): Promise<boolean> => {
    try {
      const dir = backgroundsDir()
      if (!filePath || !filePath.startsWith(dir)) return false
      try {
        await unlink(filePath)
      } catch (err) {
        // 原图已被外部删除（ENOENT）：视为删除成功，让渲染进程据此清理 localStorage 残留条目
        if ((err as { code?: string }).code !== 'ENOENT') throw err
      }
      // 一并删除缩略图（无则忽略）
      try {
        await unlink(thumbPathFor(filePath))
      } catch {
        // 无缩略图文件，忽略
      }
      return true
    } catch {
      return false
    }
  })

  // 读取自定义背景的小尺寸缩略图为 data URL（设置页陈列用）。
  // 缩略图不存在时按原图懒生成（兼容升级前已上传、没有缩略图的旧图），避免渲染进程读回完整原图。
  ipcMain.handle(IpcChannel.FILE_READ_BACKGROUND_THUMB, async (_event, originalPath: string): Promise<string | null> => {
    if (!originalPath) return null
    try {
      const dir = backgroundsDir()
      if (!originalPath.startsWith(dir)) return null
      const thumb = await ensureThumb(originalPath)
      if (!thumb) return null
      const buffer = await readFile(thumb)
      return bufferToDataUrl(buffer, 'image/jpeg')
    } catch {
      return null
    }
  })

  // 批量判断路径是否存在（正文本地路径转超链接用，存在才显示为可点击链接）。
  // ponytail: 用 Promise.all 并发 stat 一次 IPC 判一批，避免渲染进程逐条往返；
  // 单个路径 stat 失败(权限/不存在)计为不存在，不上抛错误。无去重需求——渲染进程已按 key 去重。
  ipcMain.handle(IpcChannel.FILE_PATHS_EXIST, async (_event, paths: string[]): Promise<string[]> => {
    if (!Array.isArray(paths) || paths.length === 0) {
      return []
    }
    const results = await Promise.all(
      paths.map(async (p): Promise<string> => {
        if (!p) return ''
        try {
          await stat(p)
          return p
        } catch {
          return ''
        }
      })
    )
    return results.filter((p): p is string => p !== '')
  })

  // 递归列出目录下的文件树（用于标题栏「文档管理」按钮弹出的文件树）
  // ponytail: 失败统一返回空数组，渲染进程自行处理空态；权限/不存在等错误细节不上抛给 UI
  ipcMain.handle(
    IpcChannel.FILE_LIST_TREE,
    async (_event, dirPath: string): Promise<FileTreeNode[]> => {
      if (!dirPath) {
        return []
      }
      try {
        return await listDirTree(dirPath)
      } catch {
        return []
      }
    }
  )

  // 用系统默认浏览器打开 URL（点击右边栏网站 tab 中的 URL）
  // ponytail: 不做协议白名单——shell.openExternal 自身已拒绝非 http/https/file 协议
  ipcMain.handle(IpcChannel.SHELL_OPEN_URL, async (_event, url: string): Promise<void> => {
    if (!url) {
      return
    }
    await shell.openExternal(url)
  })

  // 抓取 URL 页面标题：主进程 fetch 绕过 CORS，正则解析 <title>
  // ponytail: AbortController 控制 5s 超时；只读前 64KB（<title> 通常在头部）；
  // 不解析 HTML 实体（&amp; 等）——多数网站标题已是纯文本，可接受天花板。
  ipcMain.handle(
    IpcChannel.URL_FETCH_TITLE,
    async (_event, url: string): Promise<UrlTitleResult | null> => {
      if (!url || !/^https?:\/\//i.test(url)) {
        return null
      }
      try {
        const controller = new AbortController()
        const timer = setTimeout(() => controller.abort(), URL_FETCH_TIMEOUT_MS)
        const res = await fetch(url, {
          signal: controller.signal,
          redirect: 'follow',
          headers: { 'User-Agent': 'Mozilla/5.0 (compatible; YuemoAgent/1.0)' }
        })
        clearTimeout(timer)
        if (!res.ok || !res.body) {
          return null
        }
        const reader = res.body.getReader()
        const decoder = new TextDecoder('utf-8')
        let text = ''
        let bytes = 0
        while (bytes < URL_FETCH_READ_LIMIT) {
          const { done, value } = await reader.read()
          if (done) break
          text += decoder.decode(value, { stream: true })
          bytes += value.byteLength
          // 提前命中 </title> 即停止，避免读取完整 64KB
          if (/<\/title>/i.test(text)) break
        }
        const match = text.match(/<title[^>]*>([^<]+)<\/title>/i)
        const title = match?.[1]?.trim()
        return title ? { title } : null
      } catch {
        return null
      }
    }
  )
}
