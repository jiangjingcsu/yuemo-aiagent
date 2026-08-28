// yuemo-frontend/src/renderer/src/shortcuts/registry.ts
// 快捷键注册表：生效表计算（默认+用户覆盖 merge）、冲突查询、差量持久化、handler 绑定与分发。
//
// 存储格式（localStorage，仅存差量——代码升级新默认值自动生效）：
//   yuemo.shortcuts = { overrides: {commandId: 键串}, enabled: {commandId: boolean} }
// 旧 key yuemo.voiceShortcutEnabled 在 reloadFromStorage 时迁移为 enabled['voice.toggle']。
import { computed, ref } from 'vue'
import { SHORTCUT_DEFINITIONS, VOICE_TOGGLE_COMMAND_ID } from './definitions'
import { normalizeAccelerator } from './normalizer'
import type { EffectiveShortcut, ShortcutDefinition } from './types'

/** 快捷键差量配置的 localStorage 键 */
export const SHORTCUTS_STORAGE_KEY = 'yuemo.shortcuts'

/** 旧版语音快捷键开关的 localStorage 键（迁移源） */
const LEGACY_VOICE_SHORTCUT_KEY = 'yuemo.voiceShortcutEnabled'

/** 差量存储结构 */
interface ShortcutStore {
  /** 用户自定义键串（commandId → accelerator） */
  overrides: Record<string, string>
  /** 用户显式设置的启用状态（commandId → boolean，仅与默认值不同的才落盘） */
  enabled: Record<string, boolean>
}

/** 从 localStorage 读取差量 store（含旧 key 迁移与容错降级） */
function loadStore(): ShortcutStore {
  const store: ShortcutStore = { overrides: {}, enabled: {} }
  try {
    // 旧 key 迁移：语音开关布尔值 → enabled 差量；迁移后清除旧 key
    const legacyVoice = localStorage.getItem(LEGACY_VOICE_SHORTCUT_KEY)
    if (legacyVoice !== null) {
      store.enabled[VOICE_TOGGLE_COMMAND_ID] = legacyVoice === 'true'
      localStorage.removeItem(LEGACY_VOICE_SHORTCUT_KEY)
    }
    const raw = localStorage.getItem(SHORTCUTS_STORAGE_KEY)
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<ShortcutStore>
      if (parsed.overrides) Object.assign(store.overrides, parsed.overrides)
      if (parsed.enabled) Object.assign(store.enabled, parsed.enabled)
    }
  } catch {
    // 损坏 JSON 容错降级：返回空 store（等价于全部默认）
  }
  return store
}

/** 模块级差量 store（ref 驱动 computed，设置页响应式更新） */
const store = ref<ShortcutStore>(loadStore())

/** 生效快捷键列表（默认+差量 merge，设置页/关于页直接消费） */
const effective = computed<EffectiveShortcut[]>(() =>
  SHORTCUT_DEFINITIONS.map((def) => ({
    ...def,
    keys: store.value.overrides[def.commandId] ?? def.defaultKeys,
    enabled: store.value.enabled[def.commandId] ?? def.defaultEnabled
  }))
)

/** 变更订阅者（mainBridge 重新同步主进程 / UI 刷新） */
const changeListeners = new Set<() => void>()

/** commandId → handler（组件 bindShortcut 注册，dispatchShortcut 分发） */
const handlers = new Map<string, (e: KeyboardEvent) => void>()

/** 持久化差量 store 到 localStorage */
function persist(): void {
  try {
    localStorage.setItem(SHORTCUTS_STORAGE_KEY, JSON.stringify(store.value))
  } catch {
    // 持久化失败忽略（仅影响下次启动恢复）
  }
}

/** 变更后统一收口：持久化 + 通知订阅者 */
function commitChange(): void {
  persist()
  for (const cb of changeListeners) {
    cb()
  }
}

/** 供测试/手动重载：清内存态并从 localStorage 重建（含旧 key 迁移） */
export const registry = {
  reloadFromStorage(): void {
    store.value = loadStore()
    commitChange()
  }
}

/** 生效快捷键列表（响应式） */
export function effectiveDefinitions(): EffectiveShortcut[] {
  return effective.value
}

/** 查命令定义（未注册返回 undefined） */
function findDefinition(commandId: string): ShortcutDefinition | undefined {
  return SHORTCUT_DEFINITIONS.find((d) => d.commandId === commandId)
}

/** 命令生效键串 */
export function effectiveKeys(commandId: string): string {
  return store.value.overrides[commandId] ?? findDefinition(commandId)?.defaultKeys ?? ''
}

/** 命令是否启用（用户显式设置优先，其次默认） */
export function isCommandEnabled(commandId: string): boolean {
  return store.value.enabled[commandId] ?? findDefinition(commandId)?.defaultEnabled ?? false
}

/**
 * 冲突查询：给定键串是否已被其他「启用中」命令占用。
 * 跨 scope 检测（global 与 app 互撞也要拦——系统层先拦截会导致 app 键永远失效）。
 * excludeCommandId 用于「改回自己的键」场景，排除自身。
 */
export function findConflict(keys: string, excludeCommandId?: string): ShortcutDefinition | null {
  const normalized = normalizeAccelerator(keys)
  for (const item of effective.value) {
    if (item.commandId === excludeCommandId) continue
    if (!item.enabled) continue
    if (normalizeAccelerator(item.keys) === normalized) {
      return item
    }
  }
  return null
}

/** 设置用户自定义键串；冲突时拒绝保存返回 false */
export function setOverride(commandId: string, keys: string): boolean {
  if (findConflict(keys, commandId)) {
    return false
  }
  store.value.overrides[commandId] = normalizeAccelerator(keys)
  commitChange()
  return true
}

/** 恢复单条命令默认键 */
export function resetOverride(commandId: string): void {
  delete store.value.overrides[commandId]
  commitChange()
}

/** 恢复全部默认（键串与启用状态，差量清空） */
export function resetAllOverrides(): void {
  store.value.overrides = {}
  store.value.enabled = {}
  commitChange()
}

/**
 * 设置命令启用/停用（全局键停用=主进程注销；app 键停用=分发器不再匹配）。
 * 启用时复查冲突：若与已启用命令撞键则拒绝——返回 false 且不改状态不落盘，
 * 避免「先占用某键再启用另一命令」造成跨 scope 运行时冲突（如 global 键劫持应用键）。
 * 显式启用/停用均会持久化；成功应用返回 true。
 */
export function setCommandEnabled(commandId: string, enabled: boolean): boolean {
  if (enabled && findConflict(effectiveKeys(commandId), commandId)) {
    return false
  }
  store.value.enabled[commandId] = enabled
  commitChange()
  return true
}

/** 订阅快捷键变更；返回取消订阅函数 */
export function onShortcutsChanged(cb: () => void): () => void {
  changeListeners.add(cb)
  return () => changeListeners.delete(cb)
}

/** 绑定命令 handler（组件 setup 时调用；重复绑定后者覆盖前者） */
export function bindShortcut(commandId: string, handler: (e: KeyboardEvent) => void): void {
  handlers.set(commandId, handler)
}

/** 解绑命令 handler（组件卸载时调用） */
export function unbindShortcut(commandId: string): void {
  handlers.delete(commandId)
}

/** 分发命令到已绑定 handler（keydown 路径与主进程回传路径的统一入口）；未绑定则忽略 */
export function dispatchShortcut(commandId: string, e?: KeyboardEvent): void {
  handlers.get(commandId)?.(e ?? ({ preventDefault: () => {} } as KeyboardEvent))
}
