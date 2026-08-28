import { describe, expect, it } from 'vitest'
import { REFERENCE_REGISTRY, type ReferenceType } from './registry'

const TYPES: ReferenceType[] = ['skill', 'command', 'file', 'directory']

describe('registry', () => {
  it('覆盖全部 4 种引用类型', () => {
    for (const t of TYPES) {
      expect(REFERENCE_REGISTRY[t]).toBeDefined()
      expect(REFERENCE_REGISTRY[t].icon).toBeTruthy()
      expect(REFERENCE_REGISTRY[t].icon).toContain('<svg')
    }
  })

  it('file/directory 为路径类，skill/command 非路径类', () => {
    expect(REFERENCE_REGISTRY.file.needsPath).toBe(true)
    expect(REFERENCE_REGISTRY.directory.needsPath).toBe(true)
    expect(REFERENCE_REGISTRY.skill.needsPath).toBe(false)
    expect(REFERENCE_REGISTRY.command.needsPath).toBe(false)
  })

  it('LLM 前缀正确', () => {
    expect(REFERENCE_REGISTRY.skill.llmPrefix).toBe('技能')
    expect(REFERENCE_REGISTRY.file.llmPrefix).toBe('文件')
    expect(REFERENCE_REGISTRY.directory.llmPrefix).toBe('目录')
  })
})
