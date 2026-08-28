<!--
  Edit 工具组件 —— 渲染文件编辑的 diff 视图。
  通过 DiffView 展示 oldString → newString 的行级差异，分区头显示新建/替换统计。
-->
<script lang="ts">
export const toolNames = ['Edit']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import type { EditStructured } from '@renderer/types/tool-structured'
import ToolShell from './ToolShell.vue'
import DiffView from '../DiffView.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), {
  compact: false
})

/** 副标题：input.file_path */
const subtitle = computed(() => {
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const input = (props.tool.input ?? {}) as Record<string, unknown>
  return (input.file_path as string) ?? ''
})

/** Edit 结构化输出（仅 completed/error 态有） */
const editStructured = computed<EditStructured | null>(() => {
  const s = props.tool.state
  if (s.status !== 'completed' && s.status !== 'error') return null
  const structured = s.structured as EditStructured | null | undefined
  if (!structured || structured.kind !== 'edit') return null
  return structured
})

/** 是否有 diff 可展示 */
const hasDetails = computed(() => editStructured.value !== null || hasFallback.value || hasInput.value)

/** 兜底输出：structured=null 时（如文件不存在/未找到匹配），从 content/error 重建文本 */
const { fallbackText, hasFallback, hasInput } = useToolFallback(() => props.tool)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="editStructured" class="ts-section">
      <div class="ts-section-head is-static">
        <span class="ts-section-label">替换 {{ editStructured.matchCount }} 处</span>
      </div>
      <div class="ts-section-body">
        <DiffView :old-string="editStructured.oldString" :new-string="editStructured.newString" />
      </div>
    </div>
    <!-- 兜底：structured=null 但有错误/输出文本时显示（如文件不存在/未找到匹配等后端错误兜底场景） -->
    <div v-else-if="hasFallback" class="ts-section-body">
      <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ fallbackText }}</pre>
    </div>
  </ToolShell>
</template>
