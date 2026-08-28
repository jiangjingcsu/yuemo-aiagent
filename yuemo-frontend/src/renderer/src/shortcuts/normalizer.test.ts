// yuemo-frontend/src/renderer/src/shortcuts/normalizer.test.ts
import { describe, expect, it } from 'vitest'
import type { ModifierState } from './normalizer'
import { keycapLabels, normalizeAccelerator, normalizeKeyEvent } from './normalizer'

/** 构造最小键盘事件对象（normalizeKeyEvent 只读这五个字段） */
function ke(over: Partial<ModifierState & { key: string }> = {}): ModifierState & { key: string } {
  return { ctrlKey: false, altKey: false, shiftKey: false, metaKey: false, key: 'K', ...over }
}

describe('normalizeKeyEvent', () => {
  it('Ctrl+主键 → Ctrl+K（主键大写归一）', () => {
    expect(normalizeKeyEvent(ke({ ctrlKey: true, key: 'k' }))).toBe('Ctrl+K')
  })

  it('修饰键固定顺序 Ctrl+Alt+Shift+Cmd（乱序输入按序输出）', () => {
    expect(
      normalizeKeyEvent(ke({ metaKey: true, shiftKey: true, altKey: true, ctrlKey: true, key: 'y' }))
    ).toBe('Ctrl+Alt+Shift+Cmd+Y')
  })

  it('纯单键（无修饰键）返回 null——仅组合键可改', () => {
    expect(normalizeKeyEvent(ke({ key: 'A' }))).toBeNull()
    expect(normalizeKeyEvent(ke({ shiftKey: true, key: 'A' }))).toBeNull()
  })

  it('仅按修饰键本身（未按主键）返回 null', () => {
    expect(normalizeKeyEvent(ke({ ctrlKey: true, key: 'Control' }))).toBeNull()
  })

  it('Space 主键保留为 Space', () => {
    expect(normalizeKeyEvent(ke({ ctrlKey: true, key: ' ' }))).toBe('Ctrl+Space')
  })

  it('数字键原样保留', () => {
    expect(normalizeKeyEvent(ke({ ctrlKey: true, key: '1' }))).toBe('Ctrl+1')
  })
})

describe('normalizeAccelerator', () => {
  it('统一修饰键顺序与主键大小写', () => {
    expect(normalizeAccelerator('Cmd+shift+ctrl+alt+y')).toBe('Ctrl+Alt+Shift+Cmd+Y')
  })

  it('已是规范形式则原样返回', () => {
    expect(normalizeAccelerator('Ctrl+Shift+Y')).toBe('Ctrl+Shift+Y')
  })
})

describe('keycapLabels', () => {
  it('按 + 拆分为键帽数组（非 Mac 平台直接拆）', () => {
    expect(keycapLabels('Ctrl+Shift+Y')).toEqual(['Ctrl', 'Shift', 'Y'])
  })
})
