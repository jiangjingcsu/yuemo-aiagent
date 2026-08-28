// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest'
import { renderChipHTML, serializeContentEditable } from './chipDom'

describe('chipDom 泛化', () => {
  it('renderChipHTML 渲染 file chip（相对路径 + SVG 图标）', () => {
    const html = renderChipHTML('file', { kind: 'file', path: 'd:/w/src/Main.java', rel: 'src/Main.java' })
    expect(html).toContain('data-chip-type="file"')
    expect(html).toContain('data-kind="file"')
    expect(html).toContain('data-path="d:/w/src/Main.java"')
    expect(html).toContain('data-rel="src/Main.java"')
    expect(html).toContain('class="chip-icon"')
    expect(html).toContain('<svg')
    expect(html).toContain('src/Main.java')
  })

  it('renderChipHTML 渲染 directory chip（SVG 图标）', () => {
    const html = renderChipHTML('directory', { kind: 'directory', path: 'd:/w/docs', rel: 'docs' })
    expect(html).toContain('data-chip-type="directory"')
    expect(html).toContain('<svg')
  })

  it('renderChipHTML 渲染 skill chip 保持现状', () => {
    const html = renderChipHTML('skill', { name: 'pdf-tools', source: 'project' })
    expect(html).toContain('data-chip-type="skill"')
    expect(html).toContain('data-chip-name="pdf-tools"')
  })

  it('renderChipHTML 渲染内置 skill 也带「内置」scope 标签', () => {
    const html = renderChipHTML('skill', { name: 'builtin-tool', source: 'embedded' })
    expect(html).toContain('class="chip-scope n-tag--info-type"')
    expect(html).toContain('内置')
  })

  it('serializeContentEditable 混合顺序保序（text+file+skill）', () => {
    const div = document.createElement('div')
    div.innerHTML =
      '帮我 ' + renderChipHTML('file', { kind: 'file', path: 'd:/w/src/Main.java', rel: 'src/Main.java' }) +
      ' 和 ' + renderChipHTML('skill', { name: 'pdf-tools', source: 'project' })
    const parts = serializeContentEditable(div)
    expect(parts.map((p) => p.type)).toEqual(['text', 'file', 'text', 'skill'])
    const file = parts[1] as { type: 'file'; kind: string; path: string; rel: string }
    expect(file.kind).toBe('file')
    expect(file.path).toBe('d:/w/src/Main.java')
    expect(file.rel).toBe('src/Main.java')
  })
})
