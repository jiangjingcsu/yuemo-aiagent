// yuemo-frontend/src/renderer/src/shortcuts/registry.test.ts
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  SHORTCUTS_STORAGE_KEY,
  findConflict,
  isCommandEnabled,
  resetAllOverrides,
  resetOverride,
  setCommandEnabled,
  setOverride,
  effectiveKeys
} from './registry'
import { VOICE_TOGGLE_COMMAND_ID } from './definitions'

/** 每个用例前清空 localStorage 与全部覆盖，保证隔离 */
beforeEach(() => {
  localStorage.clear()
  resetAllOverrides()
})

describe('默认值与差量 merge', () => {
  it('未覆盖时返回代码默认键', () => {
    expect(effectiveKeys('app.showWindow')).toBe('Ctrl+Shift+Y')
    expect(effectiveKeys('chat.newline')).toBe('Ctrl+Enter')
  })

  it('覆盖后返回用户键，恢复默认后回到默认键', () => {
    expect(setOverride('chat.newline', 'Ctrl+Alt+N')).toBe(true)
    expect(effectiveKeys('chat.newline')).toBe('Ctrl+Alt+N')
    resetOverride('chat.newline')
    expect(effectiveKeys('chat.newline')).toBe('Ctrl+Enter')
  })

  it('语音快捷键默认停用（对齐旧版默认关闭）', () => {
    expect(isCommandEnabled(VOICE_TOGGLE_COMMAND_ID)).toBe(false)
    expect(isCommandEnabled('app.showWindow')).toBe(true)
  })

  it('启用/停用命令生效', () => {
    setCommandEnabled(VOICE_TOGGLE_COMMAND_ID, true)
    expect(isCommandEnabled(VOICE_TOGGLE_COMMAND_ID)).toBe(true)
    setCommandEnabled(VOICE_TOGGLE_COMMAND_ID, false)
    expect(isCommandEnabled(VOICE_TOGGLE_COMMAND_ID)).toBe(false)
  })
})

describe('冲突检测', () => {
  it('键串已被其他命令占用时拒绝保存并返回 false', () => {
    expect(setOverride('chat.newline', 'ctrl+shift+y')).toBe(false)
    expect(effectiveKeys('chat.newline')).toBe('Ctrl+Enter')
  })

  it('findConflict 返回占用者定义（乱序键串也能命中）', () => {
    const conflict = findConflict('shift+ctrl+y')
    expect(conflict?.commandId).toBe('app.showWindow')
  })

  it('排除自身后同键不冲突（改回自己的键）', () => {
    expect(findConflict('Ctrl+Enter', 'chat.newline')).toBeNull()
  })

  it('跨 scope 也检测：app 命令撞 global 默认键被拒', () => {
    setCommandEnabled(VOICE_TOGGLE_COMMAND_ID, true)
    expect(setOverride('chat.newline', 'Ctrl+Space')).toBe(false)
  })

  it('停用状态的命令不参与冲突检测（语音默认停用，Ctrl+Space 可被占用）', () => {
    expect(setOverride('chat.newline', 'Ctrl+Space')).toBe(true)
  })

  it('启用命令前复查冲突：占用他人键时拒绝启用，非冲突命令仍可启用', () => {
    // 语音停用期间，chat.newline 已占用其默认键 Ctrl+Space
    expect(setOverride('chat.newline', 'Ctrl+Space')).toBe(true)
    // 再启用语音会与已启用的 chat.newline 撞键 → 拒绝且状态不变
    expect(setCommandEnabled(VOICE_TOGGLE_COMMAND_ID, true)).toBe(false)
    expect(isCommandEnabled(VOICE_TOGGLE_COMMAND_ID)).toBe(false)
    // 非冲突命令（停用后重新启用）仍正常生效
    expect(setCommandEnabled('app.showWindow', false)).toBe(true)
    expect(setCommandEnabled('app.showWindow', true)).toBe(true)
    expect(isCommandEnabled('app.showWindow')).toBe(true)
  })
})

describe('持久化与迁移', () => {
  it('变更后写入 localStorage（仅差量）', () => {
    setOverride('chat.newline', 'Ctrl+Alt+N')
    const raw = localStorage.getItem(SHORTCUTS_STORAGE_KEY)
    expect(raw).toBeTruthy()
    const stored = JSON.parse(raw!) as { overrides: Record<string, string> }
    expect(stored.overrides['chat.newline']).toBe('Ctrl+Alt+N')
    expect(Object.keys(stored.overrides)).toHaveLength(1)
  })

  it('旧 key yuemo.voiceShortcutEnabled=true 迁移为语音命令启用', async () => {
    const { registry } = await import('./registry')
    localStorage.setItem('yuemo.voiceShortcutEnabled', 'true')
    registry.reloadFromStorage()
    expect(isCommandEnabled(VOICE_TOGGLE_COMMAND_ID)).toBe(true)
    // 旧 key 迁移后清除
    expect(localStorage.getItem('yuemo.voiceShortcutEnabled')).toBeNull()
  })

  it('损坏 JSON 容错降级为空 store', async () => {
    const { registry } = await import('./registry')
    localStorage.setItem(SHORTCUTS_STORAGE_KEY, '{oops')
    expect(() => registry.reloadFromStorage()).not.toThrow()
    expect(effectiveKeys('chat.newline')).toBe('Ctrl+Enter')
  })
})

describe('handler 绑定与分发', () => {
  it('dispatchShortcut 调用已绑定 handler 并透传事件', async () => {
    const { bindShortcut, dispatchShortcut, unbindShortcut } = await import('./registry')
    const handler = vi.fn()
    bindShortcut('chat.newline', handler)
    const fakeEvent = { preventDefault: vi.fn() } as unknown as KeyboardEvent
    dispatchShortcut('chat.newline', fakeEvent)
    expect(handler).toHaveBeenCalledWith(fakeEvent)
    unbindShortcut('chat.newline')
    dispatchShortcut('chat.newline', fakeEvent)
    expect(handler).toHaveBeenCalledTimes(1)
  })
})

describe('变更通知', () => {
  it('setOverride 触发 onShortcutsChanged 订阅者', async () => {
    const { onShortcutsChanged } = await import('./registry')
    const cb = vi.fn()
    const off = onShortcutsChanged(cb)
    setOverride('chat.newline', 'Ctrl+Alt+N')
    expect(cb).toHaveBeenCalled()
    off()
    setOverride('chat.newline', 'Ctrl+Alt+M')
    expect(cb).toHaveBeenCalledTimes(1)
  })
})

// afterEach 保持 store 干净（避免用例间污染）
afterEach(() => {
  localStorage.clear()
  resetAllOverrides()
})
