// yuemo-frontend/src/renderer/src/shortcuts/types.ts
/** 快捷键作用域：global=主进程 globalShortcut 注册（系统级）；app=渲染进程 keydown 监听 */
export type ShortcutScope = 'global' | 'app'

/** 快捷键命令定义（注册表条目，代码中声明的唯一真相源） */
export interface ShortcutDefinition {
  /** 命令唯一标识（如 'app.showWindow'） */
  commandId: string
  /** 用户可见命令名（如「唤起主窗口」） */
  title: string
  /** 作用域：global 走主进程注册；app 走渲染进程分发 */
  scope: ShortcutScope
  /** 设置页分组名（如「全局」「对话」） */
  category: string
  /** 默认键串（Electron accelerator 语法，如 'Ctrl+Shift+Y'） */
  defaultKeys: string
  /** 默认是否启用（语音快捷键默认停用——避免默认抢占系统级 Ctrl+Space） */
  defaultEnabled: boolean
  /** 是否可修改（缺省 true）。false = 固定行为（如 Enter 发送/空格忽略输入/F12 开发者工具），
   *  纯单键且依赖输入上下文，设置页只读展示，不允许改键/启停 */
  configurable?: boolean
}

/** 生效快捷键：定义 + 计算后的键串与启用状态（UI 展示用） */
export type EffectiveShortcut = ShortcutDefinition & {
  /** 生效键串（用户覆盖优先，其次默认） */
  keys: string
  /** 是否启用（用户显式设置优先，其次默认） */
  enabled: boolean
}
