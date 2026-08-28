import { describe, expect, it } from 'vitest'
import { toRelativePath } from './relPath'

describe('toRelativePath', () => {
  it('base 内相对化并统一 / 分隔符', () => {
    expect(toRelativePath('d:/w/src/Main.java', 'd:/w')).toBe('src/Main.java')
    expect(toRelativePath('d:\\w\\docs\\sub', 'd:/w')).toBe('docs/sub')
  })
  it('等于 base 返回 .', () => {
    expect(toRelativePath('d:/w', 'd:/w')).toBe('.')
  })
  it('不在 base 内返回 null', () => {
    expect(toRelativePath('e:/other/a.txt', 'd:/w')).toBeNull()
  })
})
