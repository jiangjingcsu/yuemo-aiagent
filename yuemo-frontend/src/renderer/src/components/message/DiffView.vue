<!--
  Diff 视图组件（unified diff 红绿渲染）。
  支持两种输入模式：
  1. hunks 模式（优先）：直接传入结构化 DiffHunk[]，由后端 EditStructured/WriteStructured.fileChangeDiff.hunks 提供。
  2. 字符串模式（fallback）：传入 oldString/newString，用 diff 包的 diffLines 现场计算。
     ToolEditBlock 仍使用此模式。

  渲染为 GitHub 风格的双列行号 unified diff。
-->
<script setup lang="ts">
import { computed } from 'vue'
import { diffLines } from 'diff'
import type { DiffHunk } from '@renderer/types/tool-structured'

const props = defineProps<{
  /** 原始文本（修改前）-- 字符串模式使用 */
  oldString?: string
  /** 新文本（修改后）-- 字符串模式使用 */
  newString?: string
  /** 结构化 hunks -- 优先于字符串模式 */
  hunks?: DiffHunk[] | null
}>()

/** 单行 diff 数据（渲染层统一类型，改名避免与 tool-structured.ts 的 DiffLine 重名） */
interface RenderDiffLine {
  /** 行类型：added 新增 / removed 删除 / unchanged 未变 */
  type: 'added' | 'removed' | 'unchanged'
  /** 行文本内容 */
  text: string
  /** 旧文件行号（removed/unchanged 行有，added 行为 null） */
  oldNumber: number | null
  /** 新文件行号（added/unchanged 行有，removed 行为 null） */
  newNumber: number | null
}

/**
 * 把结构化 hunks 展开为带双列行号的 RenderDiffLine[]。
 * 后端 DiffLine.type 为 'add'|'del'|'context'，需映射到渲染层的 'added'|'removed'|'unchanged'。
 * 行号从每个 hunk 的 oldStart/newStart 开始递增。
 */
function extractHunksToLines(hunks: DiffHunk[]): RenderDiffLine[] {
  const result: RenderDiffLine[] = []
  for (const hunk of hunks) {
    let oldNum = hunk.oldStart
    let newNum = hunk.newStart
    for (const line of hunk.lines) {
      if (line.type === 'add') {
        result.push({ type: 'added', text: line.text, oldNumber: null, newNumber: newNum })
        newNum++
      } else if (line.type === 'del') {
        result.push({ type: 'removed', text: line.text, oldNumber: oldNum, newNumber: null })
        oldNum++
      } else {
        result.push({ type: 'unchanged', text: line.text, oldNumber: oldNum, newNumber: newNum })
        oldNum++
        newNum++
      }
    }
  }
  return result
}

/**
 * 字符串模式：用 diffLines 现场计算行级 diff。
 * diffLines 返回的 change.value 末尾会带一个 \n，split 后会产生空串，需过滤。
 */
function computeFromStrings(oldString: string, newString: string): RenderDiffLine[] {
  const changes = diffLines(oldString, newString)
  const result: RenderDiffLine[] = []
  let oldNum = 1
  let newNum = 1
  for (const change of changes) {
    // 去掉末尾换行产生的空行
    const raw = change.value.endsWith('\n') ? change.value.slice(0, -1) : change.value
    const parts = raw.split('\n')
    for (const text of parts) {
      if (change.removed) {
        result.push({ type: 'removed', text, oldNumber: oldNum, newNumber: null })
        oldNum++
      } else if (change.added) {
        result.push({ type: 'added', text, oldNumber: null, newNumber: newNum })
        newNum++
      } else {
        result.push({ type: 'unchanged', text, oldNumber: oldNum, newNumber: newNum })
        oldNum++
        newNum++
      }
    }
  }
  return result
}

/**
 * 计算行级 diff。
 * 优先用 hunks 模式（结构化），fallback 到字符串模式。
 */
const lines = computed<RenderDiffLine[]>(() => {
  if (props.hunks && props.hunks.length > 0) {
    return extractHunksToLines(props.hunks)
  }
  // 两个内容都为空时不渲染 diff 行
  if (!props.oldString && !props.newString) return []
  return computeFromStrings(props.oldString ?? '', props.newString ?? '')
})

/** 变更统计：新增行数 / 删除行数 */
const stats = computed(() => {
  let added = 0
  let removed = 0
  for (const line of lines.value) {
    if (line.type === 'added') added++
    else if (line.type === 'removed') removed++
  }
  return { added, removed }
})
</script>

<template>
  <div class="diff-view">
    <div class="diff-header">
      <span class="diff-stat diff-stat-added">+{{ stats.added }}</span>
      <span class="diff-stat diff-stat-removed">-{{ stats.removed }}</span>
    </div>
    <div class="diff-body">
      <div
        v-for="(line, i) in lines"
        :key="i"
        class="diff-line"
        :class="`diff-${line.type}`"
      >
        <span class="diff-linenum diff-linenum-old">{{ line.oldNumber ?? '' }}</span>
        <span class="diff-linenum diff-linenum-new">{{ line.newNumber ?? '' }}</span>
        <span class="diff-gutter">{{ line.type === 'added' ? '+' : line.type === 'removed' ? '-' : ' ' }}</span>
        <span class="diff-text">{{ line.text }}</span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.diff-view {
  border: 1px solid var(--border-color);
  border-radius: var(--radius-sm);
  overflow: hidden;
  background: var(--bg-secondary, var(--bg-hover));
}

.diff-header {
  display: flex;
  gap: var(--spacing-sm);
  padding: 2px var(--spacing-sm);
  border-bottom: 1px solid var(--border-color);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  font-size: var(--font-size-xs);
}

.diff-stat {
  font-weight: 600;
}

.diff-stat-added {
  color: var(--color-success, #10b981);
}

.diff-stat-removed {
  color: var(--color-error, #ef4444);
}

.diff-body {
  max-height: 320px;
  overflow: auto;
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  font-size: var(--font-size-xs);
  line-height: 1.5;
}

.diff-line {
  display: flex;
  align-items: baseline;
  white-space: pre;
}

.diff-line.diff-added {
  background: var(--color-success-bg, rgba(16, 185, 129, 0.08));
}

.diff-line.diff-removed {
  background: var(--color-error-bg, rgba(239, 68, 68, 0.08));
}

.diff-linenum {
  flex-shrink: 0;
  width: 36px;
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

.diff-added .diff-gutter {
  color: var(--color-success, #10b981);
}

.diff-removed .diff-gutter {
  color: var(--color-error, #ef4444);
}

.diff-unchanged .diff-gutter {
  color: var(--text-quaternary);
}

.diff-text {
  flex: 1;
  min-width: 0;
  padding-left: 8px;
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--text-secondary);
}

.diff-added .diff-text {
  color: var(--text-primary);
}

.diff-removed .diff-text {
  color: var(--text-tertiary);
}
</style>
