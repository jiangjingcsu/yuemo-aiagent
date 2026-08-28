// 会话文件变更 diff 行级合并纯函数：把某文件的有序 diffs 叠加到当前文件内容行上，
// 产出带内联标注（新增绿 / 删除红+删除线）的行序列，供 FilePreview diff 模式渲染。
import type { DiffHunk, FileChangeDiff } from '../types/tool-structured'

/** 内联 diff 行：plain 未变 / added 新增 / removed 删除（removed 无当前行号） */
export type DiffRow =
  | { type: 'plain'; text: string; lineNo: number }
  | { type: 'added'; text: string; lineNo: number | null }
  | { type: 'removed'; text: string; lineNo: number | null }

/** 该 diff 是否新建文件（内联叠加跳过，由 FilePreview banner 表达） */
export function isNewFileDiff(d: FileChangeDiff): boolean {
  return d.status === 'added'
}

/** 按 \n 切分文件内容，去掉末尾换行产生的空行（对齐后端 FileChangeDiff.splitLines 语义） */
export function splitFileLines(content: string): string[] {
  if (!content) return []
  const parts = content.split('\n')
  if (parts.length > 0 && parts[parts.length - 1] === '') parts.pop()
  return parts
}

/** 单个可叠加 hunk（已换算到当前文件坐标） */
interface PlacedHunk {
  /** 1-based 起始行（当前文件坐标） */
  start: number
  /** 净行变化（newLines - oldLines），用于给更早的 hunk 累计位移 */
  net: number
  /** hunk 行序列（后端仅产出 del/add，无 context） */
  lines: DiffHunk['lines']
}

/**
 * 把某文件的有序 diffs 合并到当前文件内容行，返回内联标注的行序列。
 *
 * 坐标修正：hunk.newStart 是"编辑时点"的行号，需换算到当前文件坐标。
 * 后续（时间上更晚）的编辑若位于本 hunk 之前（finalStart <= 本 hunk.newStart），其净行变化会使
 * 本 hunk 下移——故**逆向处理**，用"位于其前的后续 hunk 净变化之和"做位移。
 * 前向/逆向无条件累加在"后续编辑位于更前位置"或"两次插入"场景都会错位，本算法两例均正确。
 *
 * ponytail: 以 hunk.newStart 为边界近似"之前"，极少数交错编辑（后续 hunk 的最终位置落在
 * newStart 与最终位置之间）可能轻微漂移；升级路径：按行内容回溯对齐（成本高，暂不做）。
 */
export function buildFileDiffRows(currentLines: string[], diffs: FileChangeDiff[]): DiffRow[] {
  // 1. 展平可叠加 hunk（跳过新建文件与截断 diff）
  const rawHunks: { hunk: DiffHunk; net: number }[] = []
  for (const d of diffs) {
    if (isNewFileDiff(d) || !d.hunks) continue
    for (const h of d.hunks) {
      rawHunks.push({ hunk: h, net: h.newLines - h.oldLines })
    }
  }

  // 2. 逆向放置：先算时间上最后的一个 hunk（无后续位移），再逐个回推更早的
  const placed: PlacedHunk[] = []
  for (let i = rawHunks.length - 1; i >= 0; i--) {
    const { hunk, net } = rawHunks[i]
    let shift = 0
    // placed 里是"时间上更晚"的 hunk，仅当其最终位置在本 hunk.newStart 之前才贡献位移
    for (const later of placed) {
      if (later.start <= hunk.newStart) shift += later.net
    }
    placed.push({ start: hunk.newStart + shift, net, lines: hunk.lines })
  }
  placed.reverse() // 转回时间正序
  const sorted = [...placed].sort((a, b) => a.start - b.start) // 按起始位置合并

  // 3. 与当前文件行合并：add/context 消费当前文件行，del 插入 removed 标注
  const rows: DiffRow[] = []
  const len = currentLines.length
  let p = 0
  for (const hunk of sorted) {
    const startIdx = hunk.start - 1 // 转 0-based
    if (startIdx < 0) continue // 负位移导致起始位置非法（hunk 重叠/损坏），跳过该 hunk 防止污染行序列
    if (startIdx >= len) break // 越界：后续 hunk 更靠后，直接结束
    for (; p < startIdx; p++) {
      rows.push({ type: 'plain', text: currentLines[p], lineNo: p + 1 })
    }
    let cursor = p
    for (const line of hunk.lines) {
      if (line.type === 'del') {
        rows.push({ type: 'removed', text: line.text, lineNo: null })
      } else {
        // add / context：消费当前文件行（越界时用 hunk 自带文本兜底）
        const text = cursor < len ? currentLines[cursor] : line.text
        rows.push(
          line.type === 'context'
            // context 行必须映射到真实当前文件行，越界仅防御性兜底（正常输入不触发）
            ? { type: 'plain', text, lineNo: cursor + 1 }
            : { type: 'added', text, lineNo: cursor < len ? cursor + 1 : null }
        )
        cursor++
      }
    }
    p = cursor
    if (p > len) p = len
  }
  for (; p < len; p++) {
    rows.push({ type: 'plain', text: currentLines[p], lineNo: p + 1 })
  }
  return rows
}
