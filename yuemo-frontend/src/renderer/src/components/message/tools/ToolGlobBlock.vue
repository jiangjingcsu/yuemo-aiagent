<!--
  Glob 工具组件 —— 渲染 glob 匹配的文件路径列表。
  分区头显示文件数，内容为文件路径列表。
-->
<script lang="ts">
export const toolNames = ['Glob']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import type { GlobStructured } from '@renderer/types/tool-structured'
import ToolShell from './ToolShell.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), {
  compact: false
})

/** 副标题：input.pattern */
const subtitle = computed(() => {
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const input = (props.tool.input ?? {}) as Record<string, unknown>
  return (input.pattern as string) ?? ''
})

/** Glob 结构化输出（仅 completed/error 态有） */
const globStructured = computed<GlobStructured | null>(() => {
  const s = props.tool.state
  if (s.status !== 'completed' && s.status !== 'error') return null
  const structured = s.structured as GlobStructured | null | undefined
  if (!structured || structured.kind !== 'glob') return null
  return structured
})

/** 是否有文件列表可展示 */
const hasDetails = computed(() => globStructured.value !== null || hasFallback.value || hasInput.value)

/** 兜底输出：structured=null 时（如未找到匹配文件），从 content/error 重建文本 */
const { fallbackText, hasFallback, hasInput } = useToolFallback(() => props.tool)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="globStructured" class="ts-section">
      <div class="ts-section-head is-static">
        <span class="ts-section-label">{{ globStructured.files.length }} 个文件</span>
      </div>
      <div class="ts-section-body">
        <div class="ts-files">
          <div v-for="(f, i) in globStructured.files" :key="i" class="ts-file">{{ f }}</div>
        </div>
      </div>
    </div>
    <!-- 兜底：structured=null 但有错误/输出文本时显示（如未找到匹配文件等后端错误兜底场景） -->
    <div v-else-if="hasFallback" class="ts-section-body">
      <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ fallbackText }}</pre>
    </div>
  </ToolShell>
</template>
