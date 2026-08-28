import { describe, expect, it } from 'vitest'
import { buildFileDiffRows, splitFileLines } from './file-diff-rows'
import type { DiffHunk, FileChangeDiff } from '../types/tool-structured'

/** 构造 modified 状态 diff（additions/deletions 字段不参与算法，占位即可） */
function modified(hunks: DiffHunk[]): FileChangeDiff {
  return { filePath: 'f.txt', status: 'modified', additions: 0, deletions: 0, hunks }
}

describe('splitFileLines', () => {
  it('去除末尾换行产生的空行（对齐后端 splitLines）', () => {
    expect(splitFileLines('a\nb\n')).toEqual(['a', 'b'])
    expect(splitFileLines('a\nb')).toEqual(['a', 'b'])
    expect(splitFileLines('')).toEqual([])
  })
})

describe('buildFileDiffRows', () => {
  it('单 hunk：del 后 add，add 映射到当前文件行', () => {
    // 原 [line1,line2,line3,line4]：把 line2 替换为 NEW2 → 当前 [line1,NEW2,line3,line4]
    const diffs = [modified([{
      oldStart: 2, oldLines: 1, newStart: 2, newLines: 1,
      lines: [{ type: 'del', text: 'line2' }, { type: 'add', text: 'NEW2' }]
    }])]
    const rows = buildFileDiffRows(['line1', 'NEW2', 'line3', 'line4'], diffs)
    expect(rows).toEqual([
      { type: 'plain', text: 'line1', lineNo: 1 },
      { type: 'removed', text: 'line2', lineNo: null },
      { type: 'added', text: 'NEW2', lineNo: 2 },
      { type: 'plain', text: 'line3', lineNo: 3 },
      { type: 'plain', text: 'line4', lineNo: 4 }
    ])
  })

  it('两次插入（后续 hunk 在更后位置）：坐标不漂移', () => {
    // 原 [a,b,c]：编辑1 在行1 插入 X（a→a,X）；编辑2 在行3 插入 Y（b→b,Y）→ 当前 [a,X,b,Y,c]
    const h1: DiffHunk = {
      oldStart: 1, oldLines: 1, newStart: 1, newLines: 2,
      lines: [{ type: 'del', text: 'a' }, { type: 'add', text: 'a' }, { type: 'add', text: 'X' }]
    }
    const h2: DiffHunk = {
      oldStart: 3, oldLines: 1, newStart: 3, newLines: 2,
      lines: [{ type: 'del', text: 'b' }, { type: 'add', text: 'b' }, { type: 'add', text: 'Y' }]
    }
    const rows = buildFileDiffRows(['a', 'X', 'b', 'Y', 'c'], [modified([h1]), modified([h2])])
    expect(rows).toEqual([
      { type: 'removed', text: 'a', lineNo: null },
      { type: 'added', text: 'a', lineNo: 1 },
      { type: 'added', text: 'X', lineNo: 2 },
      { type: 'removed', text: 'b', lineNo: null },
      { type: 'added', text: 'b', lineNo: 3 },
      { type: 'added', text: 'Y', lineNo: 4 },
      { type: 'plain', text: 'c', lineNo: 5 }
    ])
  })

  it('后续编辑在前面的位置：早期 hunk 被位移', () => {
    // 原 [a,b,c,d,e,f]：编辑1 在行5 替换 e→E（净变化0）；编辑2 在行1 替换 a→a,X（净变化+1）
    // → 当前 [a,X,b,c,d,E,f]，编辑1 的 E 被位移到行6
    const h1: DiffHunk = {
      oldStart: 5, oldLines: 1, newStart: 5, newLines: 1,
      lines: [{ type: 'del', text: 'e' }, { type: 'add', text: 'E' }]
    }
    const h2: DiffHunk = {
      oldStart: 1, oldLines: 1, newStart: 1, newLines: 2,
      lines: [{ type: 'del', text: 'a' }, { type: 'add', text: 'a' }, { type: 'add', text: 'X' }]
    }
    const rows = buildFileDiffRows(['a', 'X', 'b', 'c', 'd', 'E', 'f'], [modified([h1]), modified([h2])])
    expect(rows.filter((r) => r.type === 'added').map((r) => [r.text, r.lineNo])).toEqual([
      ['a', 1], ['X', 2], ['E', 6]
    ])
  })

  it('跳过新建文件与截断 diff（只叠加 modified 且有 hunks 的）', () => {
    const newFile: FileChangeDiff = {
      filePath: 'n.txt', status: 'added', additions: 1, deletions: 0,
      hunks: [{ oldStart: 0, oldLines: 0, newStart: 1, newLines: 1, lines: [{ type: 'add', text: 'NEW' }] }]
    }
    const truncated: FileChangeDiff = { filePath: 't.txt', status: 'modified', additions: 1, deletions: 1, hunks: null }
    const rows = buildFileDiffRows(['NEW'], [newFile, truncated])
    expect(rows).toEqual([{ type: 'plain', text: 'NEW', lineNo: 1 }])
  })

  it('负位移：后续删除把更早的 hunk 上移', () => {
    // 原 [a,b,c,d]：编辑1(h1) 行2 替换 b→B（净变化0）；编辑2(h2) 行1 删除 a（净变化-1）
    // → 当前 [B,c,d]，h1 被 h2 的 -1 位移到行1
    const h1: DiffHunk = {
      oldStart: 2, oldLines: 1, newStart: 2, newLines: 1,
      lines: [{ type: 'del', text: 'b' }, { type: 'add', text: 'B' }]
    }
    const h2: DiffHunk = {
      oldStart: 1, oldLines: 1, newStart: 1, newLines: 0,
      lines: [{ type: 'del', text: 'a' }]
    }
    const rows = buildFileDiffRows(['B', 'c', 'd'], [modified([h1]), modified([h2])])
    expect(rows).toEqual([
      { type: 'removed', text: 'b', lineNo: null },
      { type: 'added', text: 'B', lineNo: 1 },
      { type: 'removed', text: 'a', lineNo: null },
      { type: 'plain', text: 'c', lineNo: 2 },
      { type: 'plain', text: 'd', lineNo: 3 }
    ])
  })

  it('越界保护：hunk 起始超出文件末尾不抛错、不输出', () => {
    const diffs = [modified([{
      oldStart: 10, oldLines: 1, newStart: 10, newLines: 1,
      lines: [{ type: 'del', text: 'x' }, { type: 'add', text: 'y' }]
    }])]
    const rows = buildFileDiffRows(['a', 'b'], diffs)
    expect(rows).toEqual([
      { type: 'plain', text: 'a', lineNo: 1 },
      { type: 'plain', text: 'b', lineNo: 2 }
    ])
  })
})
