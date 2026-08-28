// 会话文件变更 diff 聚合 store：聚合当前会话所有消息里 Write/Edit 完成态的 fileChangeDiff，
// 按消息顺序保序到每个文件，供 FilePreview diff 模式与 FileChangeSummary 计数使用。
import { defineStore } from 'pinia'
import { computed } from 'vue'
import { useSessionStore } from './session'
import { useWorkspaceStore } from './workspace'
import { normalizePath, resolveLocalPath } from '../utils/resolveLocalPath'
import type { ToolPart } from '../types/part'
import type { EditStructured, FileChangeDiff, WriteStructured } from '../types/tool-structured'

export const useFileDiffsStore = defineStore('fileDiffs', () => {
  const sessionStore = useSessionStore()
  const workspaceStore = useWorkspaceStore()

  /** 每文件 → 按时间序的 FileChangeDiff[]（当前会话，响应式依赖 streamingTick） */
  const diffsByFile = computed<Map<string, FileChangeDiff[]>>(() => {
    void sessionStore.streamingTick // 流式更新时重算（同 FileChangeSummary 现有做法）
    const cwd = workspaceStore.currentWorkspace?.cwd
    const map = new Map<string, FileChangeDiff[]>()
    for (const m of sessionStore.messages) {
      for (const p of sessionStore.getParts(m.id)) {
        if (p.type !== 'tool') continue
        const tool = p as ToolPart
        if (tool.tool !== 'Write' && tool.tool !== 'Edit') continue
        if (tool.state.status !== 'completed') continue
        const structured = tool.state.structured as EditStructured | WriteStructured | null
        if (!structured?.fileChangeDiff) continue
        const d = structured.fileChangeDiff
        // key 归一化为绝对路径：fileChangeDiff.filePath 是 LLM 原始入参（可能相对 cwd），
        // 与右侧栏 FilePreview 打开文件的绝对路径口径对齐（对齐 MarkdownView resolveFilePath 语义）
        const abs = resolveLocalPath(d.filePath, cwd)
        const arr = map.get(abs)
        if (arr) arr.push(d)
        else map.set(abs, [d])
      }
    }
    return map
  })

  /** 指定文件按时间序的所有 diffs（无则空数组；查询路径先归一化分隔符，兼容文档树反斜杠路径） */
  function diffsForFile(filePath: string): FileChangeDiff[] {
    return diffsByFile.value.get(normalizePath(filePath)) ?? []
  }

  /** 当前会话内该文件是否有变更（决定 FilePreview 是否进入 diff 模式） */
  function hasDiffs(filePath: string): boolean {
    return diffsForFile(filePath).length > 0
  }

  return { diffsByFile, diffsForFile, hasDiffs }
})
