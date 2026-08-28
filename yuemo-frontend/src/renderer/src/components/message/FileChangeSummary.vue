<script setup lang="ts">
import { computed, inject, ref } from 'vue'
import { NIcon } from 'naive-ui'
import { ChevronDownOutline, ChevronForwardOutline, DocumentTextOutline } from '@vicons/ionicons5'
import { useSessionStore } from '@renderer/stores/session'
import { useFilePreviewStore } from '@renderer/stores/file-preview'
import { useWorkspaceStore } from '@renderer/stores/workspace'
import { isAbsolutePath, resolveLocalPath } from '@renderer/utils/resolveLocalPath'
import type { ToolPart } from '@renderer/types/part'
import type { FileChangeDiff, EditStructured, WriteStructured } from '@renderer/types/tool-structured'

const props = defineProps<{
  messageId: string
}>()

const sessionStore = useSessionStore()
const filePreviewStore = useFilePreviewStore()
const workspaceStore = useWorkspaceStore()
/** 文件列表是否展开（默认收缩，点击标题栏可展开） */
const expanded = ref(false)
/** 确保右边栏可见（由 AppLayout provide） */
const showRightSidebar = inject<() => void>('showRightSidebar', () => {})

/**
 * 从 parts 中收集 Write/Edit 工具的 fileChangeDiff（本消息块口径）。
 * 只统计 completed 的工具；同文件多次编辑取最后一个（最终状态）。
 */
const fileDiffs = computed<FileChangeDiff[]>(() => {
  void sessionStore.streamingTick
  const parts = sessionStore.getParts(props.messageId)
  const result: FileChangeDiff[] = []
  for (const p of parts) {
    if (p.type !== 'tool') continue
    const tool = p as ToolPart
    if (tool.tool !== 'Write' && tool.tool !== 'Edit') continue
    if (tool.state.status !== 'completed') continue
    const structured = tool.state.structured as EditStructured | WriteStructured | null
    if (structured?.fileChangeDiff) {
      result.push(structured.fileChangeDiff)
    }
  }
  // 同文件多次编辑 -> 取最后一个（最终状态）
  const byFile = new Map<string, FileChangeDiff>()
  for (const d of result) byFile.set(d.filePath, d)
  return [...byFile.values()]
})

/** 总新增行数 */
const totalAdditions = computed(() => fileDiffs.value.reduce((s, d) => s + d.additions, 0))
/** 总删除行数 */
const totalDeletions = computed(() => fileDiffs.value.reduce((s, d) => s + d.deletions, 0))

/** 文件变更状态对应的显示字符 */
function statusChar(status: FileChangeDiff['status']): string {
  if (status === 'added') return '+'
  if (status === 'deleted') return '-'
  return 'M'
}

/** 点击文件行：在右边栏打开该文件（diff 模式由 FilePreview 根据会话 diff 自动呈现） */
function openFile(filePath: string): void {
  // fileChangeDiff.filePath 是 LLM 原始入参（可能相对 cwd），打开前归一化为绝对路径；
  // 相对路径且无工作区 cwd 时无法定位，直接返回
  const abs = resolveLocalPath(filePath, workspaceStore.currentWorkspace?.cwd)
  if (!isAbsolutePath(abs)) return
  filePreviewStore.openFile(abs)
  showRightSidebar()
}
</script>

<template>
  <div v-if="fileDiffs.length > 0" class="file-change-summary">
    <button class="summary-header" @click="expanded = !expanded">
      <NIcon :size="12" class="summary-chevron"><ChevronDownOutline v-if="expanded" /><ChevronForwardOutline v-else /></NIcon>
      <NIcon :size="14"><DocumentTextOutline /></NIcon>
      <span class="summary-text">{{ fileDiffs.length }} 个文件已更改</span>
      <span class="summary-stats">
        <span class="stat-add">+{{ totalAdditions }}</span>
        <span class="stat-del">-{{ totalDeletions }}</span>
      </span>
    </button>
    <div v-show="expanded" class="file-list">
      <button v-for="d in fileDiffs" :key="d.filePath" class="file-item" @click="openFile(d.filePath)">
        <span class="file-status" :class="`status-${d.status}`">{{ statusChar(d.status) }}</span>
        <span class="file-path">{{ d.filePath }}</span>
        <span class="file-stats">
          <span class="stat-add">+{{ d.additions }}</span>
          <span class="stat-del">-{{ d.deletions }}</span>
        </span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.file-change-summary {
  margin-bottom: var(--spacing-xs);
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
  background: var(--bg-secondary, var(--bg-hover));
  overflow: hidden;
}

.summary-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  width: 100%;
  padding: var(--spacing-sm) var(--spacing-md);
  font-size: var(--font-size-sm);
  color: var(--text-secondary);
  text-align: left;
  background: none;
  border: none;
  cursor: pointer;
  transition: background var(--transition-fast);
}

.summary-header:hover {
  background: var(--bg-hover);
}

.summary-chevron {
  flex-shrink: 0;
  color: var(--text-quaternary);
  transition: transform var(--transition-fast);
}

.summary-text {
  font-weight: 500;
}

.summary-stats {
  margin-left: auto;
  display: flex;
  gap: var(--spacing-sm);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  font-size: var(--font-size-xs);
}

.stat-add {
  color: var(--color-success, #10b981);
  font-weight: 600;
}

.stat-del {
  color: var(--color-error, #ef4444);
  font-weight: 600;
}

.file-list {
  border-top: 1px solid var(--border-color);
  padding: var(--spacing-xs) 0;
}

.file-item {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  width: 100%;
  padding: var(--spacing-xs) var(--spacing-md);
  font-size: var(--font-size-sm);
  color: var(--text-secondary);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  transition: background var(--transition-fast);
  text-align: left;
}

.file-item:hover {
  background: var(--bg-hover);
}

.file-status {
  flex-shrink: 0;
  width: 14px;
  text-align: center;
  font-weight: 700;
}

.file-status.status-added {
  color: var(--color-success, #10b981);
}

.file-status.status-modified {
  color: var(--color-warning, #f59e0b);
}

.file-status.status-deleted {
  color: var(--color-error, #ef4444);
}

.file-path {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.file-stats {
  flex-shrink: 0;
  display: flex;
  gap: var(--spacing-sm);
  font-size: var(--font-size-xs);
}
</style>
