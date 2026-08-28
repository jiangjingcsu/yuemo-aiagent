import { contextBridge, ipcRenderer } from 'electron';
import { IpcChannel } from '../shared/ipc';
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
const electronAPI = {
    showNotification: (title, body) => {
        const payload = { title, body };
        ipcRenderer.send(IpcChannel.NOTIFICATION_SHOW, payload);
    },
    onTrayShowWindow: (callback) => {
        ipcRenderer.on(IpcChannel.TRAY_SHOW_WINDOW, () => callback());
    },
    focusWindow: () => {
        ipcRenderer.send(IpcChannel.WINDOW_FOCUS);
    },
    isWindowFocused: () => ipcRenderer.invoke(IpcChannel.WINDOW_IS_FOCUSED),
    /** 窗口最小化 */
    minimizeWindow: () => {
        ipcRenderer.send(IpcChannel.WINDOW_MINIMIZE);
    },
    /** 窗口最大化/还原切换 */
    toggleMaximizeWindow: () => {
        ipcRenderer.send(IpcChannel.WINDOW_MAXIMIZE_TOGGLE);
    },
    /** 窗口关闭（最小化到托盘） */
    closeWindow: () => {
        ipcRenderer.send(IpcChannel.WINDOW_CLOSE);
    },
    /** 监听窗口最大化状态变化 */
    onMaximizeChange: (callback) => {
        ipcRenderer.on(IpcChannel.WINDOW_MAXIMIZE_CHANGE, (_event, isMaximized) => callback(isMaximized));
    },
    /** 打开文件夹选择对话框，返回选择的路径，取消则返回 null */
    selectDirectory: () => ipcRenderer.invoke(IpcChannel.DIALOG_OPEN_DIRECTORY),
    /** 用系统默认应用打开文件（如点击代码引用链接在编辑器中打开），filePath 需为绝对路径 */
    openFile: (filePath) => ipcRenderer.invoke(IpcChannel.SHELL_OPEN_PATH, filePath),
    /** 在系统文件管理器中打开本应用数据存储目录（~/.yuemoagent） */
    openHomeDirectory: () => ipcRenderer.invoke(IpcChannel.SHELL_OPEN_HOME),
    /** 读取文件内容（用于右边栏文件预览），filePath 需为绝对路径 */
    readFileContent: (filePath) => ipcRenderer.invoke(IpcChannel.FILE_READ_CONTENT, filePath),
    /** 递归列出目录下的文件树（用于标题栏「文档管理」按钮），dirPath 需为绝对路径 */
    listFileTree: (dirPath) => ipcRenderer.invoke(IpcChannel.FILE_LIST_TREE, dirPath),
    /** 用系统默认浏览器打开 URL（点击右边栏网站 tab 中的 URL） */
    openExternalUrl: (url) => ipcRenderer.invoke(IpcChannel.SHELL_OPEN_URL, url),
    /** 抓取 URL 页面标题（主进程 fetch 绕过 CORS），失败返回 null */
    fetchUrlTitle: (url) => ipcRenderer.invoke(IpcChannel.URL_FETCH_TITLE, url)
};
contextBridge.exposeInMainWorld('electronAPI', electronAPI);
