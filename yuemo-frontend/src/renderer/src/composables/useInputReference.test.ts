import { afterEach, describe, expect, it } from 'vitest'
import { insertInputReference, registerInputInsert } from './useInputReference'

describe('useInputReference', () => {
  afterEach(() => registerInputInsert(null))

  it('注册后 insertInputReference 调用处理器', () => {
    let received: unknown = null
    registerInputInsert((p) => {
      received = p
      return true
    })
    const payload = { kind: 'file' as const, path: 'd:/w/a.java', rel: 'a.java' }
    expect(insertInputReference(payload)).toBe(true)
    expect(received).toEqual(payload)
  })

  it('未注册处理器返回 false', () => {
    expect(insertInputReference({ kind: 'file', path: 'x', rel: 'x' })).toBe(false)
  })
})
