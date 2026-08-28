import { describe, expect, it } from 'vitest'
import { isAbsolutePath, normalizePath, resolveLocalPath } from './resolveLocalPath'

describe('isAbsolutePath', () => {
  it('Windows 盘符与 POSIX 绝对路径', () => {
    expect(isAbsolutePath('d:/w/src/Main.java')).toBe(true)
    expect(isAbsolutePath('d:\\w\\src\\Main.java')).toBe(true)
    expect(isAbsolutePath('/home/u/a.ts')).toBe(true)
  })
  it('相对路径不是绝对路径', () => {
    expect(isAbsolutePath('src/Main.java')).toBe(false)
    expect(isAbsolutePath('./a.ts')).toBe(false)
    expect(isAbsolutePath('a.ts')).toBe(false)
  })
})

describe('normalizePath', () => {
  it('反斜杠归一化为正斜杠', () => {
    expect(normalizePath('D:\\anti_workspace\\a\\b.ts')).toBe('D:/anti_workspace/a/b.ts')
    expect(normalizePath('D:/anti_workspace/a/b.ts')).toBe('D:/anti_workspace/a/b.ts')
  })
})

describe('resolveLocalPath', () => {
  it('绝对路径原样返回（不加 cwd，分隔符归一化）', () => {
    expect(resolveLocalPath('d:/w/src/Main.java', 'd:/w')).toBe('d:/w/src/Main.java')
    expect(resolveLocalPath('d:\\w\\src\\Main.java', 'd:/w')).toBe('d:/w/src/Main.java')
  })
  it('相对路径拼接 cwd（去尾部斜杠 + 分隔符归一化）', () => {
    expect(resolveLocalPath('src/Main.java', 'd:/w')).toBe('d:/w/src/Main.java')
    expect(resolveLocalPath('src/Main.java', 'd:/w/')).toBe('d:/w/src/Main.java')
    // Windows 反斜杠 cwd 也归一化为正斜杠
    expect(resolveLocalPath('backend/a.java', 'D:\\anti_workspace\\yuemo-agenttest')).toBe(
      'D:/anti_workspace/yuemo-agenttest/backend/a.java'
    )
  })
  it('相对路径且无 cwd 时原样返回', () => {
    expect(resolveLocalPath('src/Main.java', null)).toBe('src/Main.java')
    expect(resolveLocalPath('src/Main.java', undefined)).toBe('src/Main.java')
  })
})
