// yuemo-frontend/src/renderer/src/shortcuts/definitions.ts
// 快捷键命令注册表——新增快捷键 = 在此加一行定义 + 在组件里 bindShortcut 挂 handler。
import type { ShortcutDefinition } from './types'

/** 语音对话开关命令 ID（迁移旧 localStorage key 时引用，导出以便测试） */
export const VOICE_TOGGLE_COMMAND_ID = 'voice.toggle'

/** 全部快捷键命令定义（顺序即设置页展示顺序，按 category 分组展示） */
export const SHORTCUT_DEFINITIONS: ShortcutDefinition[] = [
  {
    commandId: 'app.showWindow',
    title: '唤起主窗口',
    scope: 'global',
    category: '全局',
    defaultKeys: 'Ctrl+Shift+Y',
    defaultEnabled: true
  },
  {
    commandId: VOICE_TOGGLE_COMMAND_ID,
    title: '语音对话开关',
    scope: 'global',
    category: '全局',
    defaultKeys: 'Ctrl+Space',
    defaultEnabled: false
  },
  {
    commandId: 'chat.newline',
    title: '输入框插入换行',
    scope: 'app',
    category: '对话',
    defaultKeys: 'Ctrl+Enter',
    defaultEnabled: true
  },
  // ===== 固定行为（configurable: false，只读展示，不可改键）=====
  // 纯单键 + 强输入上下文依赖（Enter 发送仅输入框内、空格忽略输入仅语音模式下），
  // 无法安全改键，故不进入「仅组合键可改」的录制流程；实际逻辑仍由原硬编码入口处理。
  {
    commandId: 'chat.send',
    title: '发送消息',
    scope: 'app',
    category: '对话',
    defaultKeys: 'Enter',
    defaultEnabled: true,
    configurable: false
  },
  {
    commandId: 'voice.ignoreToggle',
    title: '忽略语音输入切换',
    scope: 'app',
    category: '语音',
    defaultKeys: 'Space',
    defaultEnabled: true,
    configurable: false
  },
  {
    commandId: 'app.toggleDevTools',
    title: '开发者工具开关',
    scope: 'app',
    category: '开发',
    defaultKeys: 'F12',
    defaultEnabled: true,
    configurable: false
  }
]
