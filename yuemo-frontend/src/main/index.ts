import { app, BrowserWindow, Menu, shell } from 'electron'
import { join } from 'path'
import { unregisterGlobalShortcut } from './globalShortcut'
import { registerIpc } from './ipc'

/**
 * Electron 主进程入口
 *
 * 职责：创建主窗口、隐藏菜单栏、初始化 IPC handler。
 *
 * <b>窗口生命周期</b>：
 * ```mermaid
 * flowchart TB
 *     A[app.whenReady] --> B[创建主窗口 1400x900]
 *     B --> C[隐藏菜单栏]
 *     C --> D[注册 IPC handler]
 *     D --> E[加载渲染进程 URL / file]
 *     E --> F{用户关闭窗口}
 *     F -->|X 按钮 / 系统关闭| G[app.quit 直接退出]
 * ```
 */

/** 主窗口默认尺寸 */
const DEFAULT_WIDTH = 1400
const DEFAULT_HEIGHT = 900
/** 主窗口最小尺寸 */
const MIN_WIDTH = 1000
const MIN_HEIGHT = 700

/**
 * 自定义背景图协议：已废弃。
 * 曾以 yuemo-img:// 特权协议对流式读回本地背景图，避免大 base64 塞 CSS url()。
 * 但自定义协议在真实渲染环境中跨 scheme 子资源（<img>/background-image）加载不稳定，
 * 且只随主进程重启生效。现改为渲染进程经 IPC（readFileContent，图片无大小上限）读回 data URL 直接渲染，
 * 更稳更简单。故不再注册自定义协议。
 */

let mainWindow: BrowserWindow | null = null

/** 创建主窗口 */
function createWindow(): BrowserWindow {
  const win = new BrowserWindow({
    width: DEFAULT_WIDTH,
    height: DEFAULT_HEIGHT,
    minWidth: MIN_WIDTH,
    minHeight: MIN_HEIGHT,
    title: 'Yuemo AI Agent',
    show: false,
    frame: false,
    autoHideMenuBar: true,
    webPreferences: {
      preload: join(__dirname, '../preload/index.js'),
      sandbox: false,
      contextIsolation: true,
      nodeIntegration: false,
      // 放宽 autoplay 策略：桌面应用场景下允许 <audio>.play() 无需用户手势即可出声。
      // 消除 useTtsAudioPlayer 从 AudioContext 重写为 <audio> 后引入的 autoplay policy 副作用
      // （await testTts 跨异步边界导致 audio.play() 被 NotAllowedError 拒绝且静默吞错）
      autoplayPolicy: 'no-user-gesture-required'
    }
  })

  // 隐藏 Windows 菜单栏
  Menu.setApplicationMenu(null)

  // 准备好后再显示，避免白屏闪烁
  win.on('ready-to-show', () => {
    win.show()
  })

  // 外部链接用系统浏览器打开（拦截 window.open 或 target="_blank" 的新窗口打开）
  win.webContents.setWindowOpenHandler(({ url }) => {
    shell.openExternal(url)
    return { action: 'deny' }
  })

  // 拦截渲染进程内的链接导航（无 target 的 <a> 点击走当前窗口导航）
  // ponytail: 兜底防御——应用自身导航（loadURL/loadFile/hash 路由）不触发 will-navigate，
  // 此拦截器只会被 <a> 链接点击触发，全部阻止是安全的；http/https 改用系统浏览器打开
  // 避免点击 markdown 中的链接（如 wttr.in、CLAUDE.md）导致应用窗口被外部页面覆盖
  win.webContents.on('will-navigate', (event, url) => {
    event.preventDefault()
    if (url.startsWith('http://') || url.startsWith('https://')) {
      shell.openExternal(url)
    }
  })

  // 加载渲染进程：开发环境走 dev server，生产环境加载打包文件
  // 需要排查时按 F12 手动打开 DevTools（见 AppLayout handleDevToolsKeydown）
  const devServerUrl = process.env['ELECTRON_RENDERER_URL']
  if (devServerUrl) {
    win.loadURL(devServerUrl)
  } else {
    win.loadFile(join(__dirname, '../renderer/index.html'))
  }

  return win
}

app.whenReady().then(() => {
  mainWindow = createWindow()
  registerIpc(mainWindow)
})

// 应用退出前注销全局快捷键
app.on('before-quit', () => {
  unregisterGlobalShortcut()
})

// Windows / Linux 关闭所有窗口即退出；macOS 由 dock 管理
app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') {
    app.quit()
  }
})

// macOS 激活应用时重建窗口
app.on('activate', () => {
  if (BrowserWindow.getAllWindows().length === 0) {
    mainWindow = createWindow()
  }
})
