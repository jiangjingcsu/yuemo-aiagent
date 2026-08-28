// yuemo-frontend/src/renderer/src/shortcuts/normalizer.ts
// 键串规范化：KeyboardEvent / 存储键串 → 统一 Electron accelerator 语法键串。
//
// 约定（对应设计文档「仅组合键可改」）：
// - 修饰键固定顺序 Ctrl+Alt+Shift+Cmd，主键单字符大写归一（Space 等命名键除外）
// - 必须含至少一个非 Shift 修饰键，纯单键返回 null（拒绝录入）
// - ponytail: 主键取 event.key 而非 event.code，未做键盘布局无关映射；
//   若将来出现非 QWERTY 布局键位错乱，升级为 code 映射。

/** normalizeKeyEvent 依赖的修饰键状态（KeyboardEvent 的结构子集，便于测试构造） */
export interface ModifierState {
  ctrlKey: boolean
  altKey: boolean
  shiftKey: boolean
  metaKey: boolean
}

/** 修饰键在键串中的固定出现顺序 */
const MODIFIER_ORDER = ['Ctrl', 'Alt', 'Shift', 'Cmd'] as const

/** 修饰键别名归一表（小写输入 → 规范 token） */
const MODIFIER_ALIASES: Record<string, string> = {
  ctrl: 'Ctrl',
  control: 'Ctrl',
  alt: 'Alt',
  option: 'Alt',
  shift: 'Shift',
  cmd: 'Cmd',
  command: 'Cmd',
  commandorctrl: 'CmdOrCtrl',
  cmdorctrl: 'CmdOrCtrl'
}

/** 按下修饰键本身时 event.key 的取值（出现即视为「未按主键」） */
const MODIFIER_KEY_VALUES = new Set(['Control', 'Alt', 'Shift', 'Meta'])

/** 主键归一：单字符大写、空格转 Space，其余原样 */
function normalizeMainKey(key: string): string {
  if (key === ' ') return 'Space'
  return key.length === 1 ? key.toUpperCase() : key
}

/** 从键盘事件提取规范化键串；非法（纯单键/无主键）返回 null */
export function normalizeKeyEvent(e: ModifierState & { key: string }): string | null {
  // 未按主键（只按着修饰键）不可录
  if (MODIFIER_KEY_VALUES.has(e.key)) return null
  // 仅组合键可改：必须含至少一个非 Shift 修饰键
  if (!e.ctrlKey && !e.altKey && !e.metaKey) return null

  const parts: string[] = []
  if (e.ctrlKey) parts.push('Ctrl')
  if (e.altKey) parts.push('Alt')
  if (e.shiftKey) parts.push('Shift')
  if (e.metaKey) parts.push('Cmd')
  parts.push(normalizeMainKey(e.key))
  return parts.join('+')
}

/** 规范化存储键串：拆分 → 别名归一 → 按固定顺序重组（用于读取用户配置/冲突比对） */
export function normalizeAccelerator(keys: string): string {
  const tokens = keys.split('+').map((t) => t.trim()).filter(Boolean)
  const mainKeys: string[] = []
  const modifiers = new Set<string>()
  for (const token of tokens) {
    const alias = MODIFIER_ALIASES[token.toLowerCase()]
    if (alias) {
      modifiers.add(alias)
    } else {
      mainKeys.push(normalizeMainKey(token))
    }
  }
  const orderedModifiers = MODIFIER_ORDER.filter((m) => modifiers.has(m))
  // ponytail: CmdOrCtrl 视作 Cmd 参与排序（本项目渲染层不区分二者）
  if (modifiers.has('CmdOrCtrl') && !modifiers.has('Cmd')) {
    orderedModifiers.push('Cmd')
  }
  return [...orderedModifiers, ...mainKeys].join('+')
}

/** Mac 平台修饰键展示符号 */
const MAC_SYMBOLS: Record<string, string> = {
  Ctrl: '⌃',
  Alt: '⌥',
  Shift: '⇧',
  Cmd: '⌘'
}

/** 键串 → 键帽标签数组（展示用；Mac 上修饰键替换为符号，存储始终是 accelerator 串） */
export function keycapLabels(keys: string): string[] {
  const isMac = typeof navigator !== 'undefined' && /Mac/i.test(navigator.platform)
  return keys.split('+').map((token) => {
    if (isMac && token in MAC_SYMBOLS) return MAC_SYMBOLS[token]!
    return token
  })
}
