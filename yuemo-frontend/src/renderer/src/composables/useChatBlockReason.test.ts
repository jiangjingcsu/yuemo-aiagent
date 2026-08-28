import { describe, expect, it } from 'vitest'
import { resolveChatBlockReason } from './useChatBlockReason'

describe('resolveChatBlockReason', () => {
  it('无 session → workspace 阻塞', () => {
    expect(resolveChatBlockReason({ hasSession: false, hasModel: false })).toEqual({
      kind: 'workspace',
      message: '请先选择工作区以开始聊天'
    })
    expect(resolveChatBlockReason({ hasSession: false, hasModel: true })).toEqual({
      kind: 'workspace',
      message: '请先选择工作区以开始聊天'
    })
  })

  it('有 session 但无模型 → model 阻塞', () => {
    expect(resolveChatBlockReason({ hasSession: true, hasModel: false })).toEqual({
      kind: 'model',
      message: '未配置对话模型，请先在设置中配置'
    })
  })

  it('前置条件满足 → null（可正常聊天）', () => {
    expect(resolveChatBlockReason({ hasSession: true, hasModel: true })).toBeNull()
  })
})
