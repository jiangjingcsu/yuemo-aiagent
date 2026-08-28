<!--
  Grep 工具组件 —— 渲染 grep 搜索匹配的文件列表。
  分区头显示匹配文件数，内容为文件路径列表。
-->
<script lang="ts">
export const toolNames = ['Grep']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import type { GrepStructured } from '@renderer/types/tool-structured'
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

/** Grep 结构化输出（仅 completed/error 态有） */
const grepStructured = computed<GrepStructured | null>(() => {
  const s = props.tool.state
  if (s.status !== 'completed' && s.status !== 'error') return null
  const structured = s.structured as GrepStructured | null | undefined
  if (!structured || structured.kind !== 'grep') return null
  return structured
})

/** 是否有文件列表可展示 */
const hasDetails = computed(() => grepStructured.value !== null || hasFallback.value || hasInput.value)

/** 兜底输出：structured=null 时（如未找到匹配/正则错误），从 content/error 重建文本 */
const { fallbackText, hasFallback, hasInput } = useToolFallback(() => props.tool)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="grepStructured" class="ts-section">
      <div class="ts-section-head is-static">
        <span class="ts-section-label">{{ grepStructured.files.length }} 个文件匹配</span>
      </div>
      <div class="ts-section-body">
        <div class="ts-files">
          <div v-for="(f, i) in grepStructured.files" :key="i" class="ts-file">{{ f }}</div>
        </div>
      </div>
    </div>
    <!-- 兜底：structured=null 但有错误/输出文本时显示（如未找到匹配/正则错误等后端错误兜底场景） -->
    <div v-else-if="hasFallback" class="ts-section-body">
      <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ fallbackText }}</pre>
    </div>
  </ToolShell>
</template>
