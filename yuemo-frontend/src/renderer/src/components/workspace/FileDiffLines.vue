<!--
  内联 diff 行渲染组件：把 buildFileDiffRows 产出的 DiffRow[] 渲染为等宽行序列。
  added 行绿底、removed 行红底 + 删除线（行号留空）、plain 行普通。视觉变量复用 DiffView。
-->
<script setup lang="ts">
import type { DiffRow } from '@renderer/utils/file-diff-rows'

defineProps<{ rows: DiffRow[] }>()
</script>

<template>
  <div class="file-diff-lines">
    <div v-for="(row, i) in rows" :key="i" class="diff-row" :class="`row-${row.type}`">
      <span class="diff-lineno">{{ row.type === 'removed' ? '' : row.lineNo ?? '' }}</span>
      <span class="diff-gutter">{{ row.type === 'added' ? '+' : row.type === 'removed' ? '-' : '' }}</span>
      <span class="diff-text">{{ row.text }}</span>
    </div>
  </div>
</template>

<style scoped>
.file-diff-lines {
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  font-size: var(--font-size-xs);
  line-height: 1.5;
}

.diff-row {
  display: flex;
  align-items: baseline;
  white-space: pre;
}

.diff-row.row-added {
  background: var(--color-success-bg, rgba(16, 185, 129, 0.08));
}

.diff-row.row-removed {
  background: var(--color-error-bg, rgba(239, 68, 68, 0.08));
  text-decoration: line-through;
  color: var(--text-tertiary);
}

.diff-lineno {
  flex-shrink: 0;
  width: 40px;
  text-align: right;
  padding: 0 6px;
  color: var(--text-quaternary);
  user-select: none;
  border-right: 1px solid var(--border-color);
}

.diff-gutter {
  flex-shrink: 0;
  width: 20px;
  text-align: center;
  user-select: none;
  font-weight: 700;
}

.diff-row.row-added .diff-gutter {
  color: var(--color-success, #10b981);
}

.diff-row.row-removed .diff-gutter {
  color: var(--color-error, #ef4444);
}

.diff-text {
  flex: 1;
  min-width: 0;
  padding-left: 8px;
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--text-secondary);
}

.diff-row.row-added .diff-text {
  color: var(--text-primary);
}
</style>
