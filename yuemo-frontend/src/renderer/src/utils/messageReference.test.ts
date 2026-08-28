import { describe, expect, it } from 'vitest'
import { parseUserMessageSegments, stripReferenceMarkers } from './messageReference'

describe('messageReference', () => {
  it('解析 skill 标记（统一格式）', () => {
    const segs = parseUserMessageSegments('帮我 <yuemo_ref kind="skill" name="pdf-tools"/> 处理')
    expect(segs).toEqual([
      { type: 'text', content: '帮我 ' },
      { type: 'skill', name: 'pdf-tools' },
      { type: 'text', content: ' 处理' }
    ])
  })

  it('解析 file/directory 标记', () => {
    const segs = parseUserMessageSegments(
      '<yuemo_ref kind="file" path="src/Main.java"/> + <yuemo_ref kind="directory" path="docs"/>'
    )
    expect(segs[0]).toEqual({ type: 'file', kind: 'file', path: 'src/Main.java' })
    expect(segs[2]).toEqual({ type: 'directory', kind: 'directory', path: 'docs' })
  })

  it('旧格式 yuemo_slash_lable 兜底解析', () => {
    const segs = parseUserMessageSegments('<yuemo_slash_lable name="old-skill" /> hi')
    expect(segs[0]).toEqual({ type: 'skill', name: 'old-skill' })
  })

  it('stripReferenceMarkers 提取显示名', () => {
    expect(stripReferenceMarkers('<yuemo_ref kind="skill" name="x"/>')).toBe('x')
    expect(stripReferenceMarkers('<yuemo_ref kind="file" path="src/Main.java"/>')).toBe('src/Main.java')
  })
})
