<!--
  Read 工具渲染组件 —— 文件读取结果。

  参考 opencode read：简洁显示文件路径，不展示文件内容（内容已进 LLM 上下文）。
  - 副标题：filePath（优先 structured.filePath，回退 input.file_path）。
  - 分区头（is-static 不可折叠）显示「已读取」+ filePath。
  - 若 input 携带 offset/limit，额外显示行范围元信息。
  - 仅 completed/error 态有 structured；pending/running 态隐藏详情。
  - 常出现在 ContextToolGroup 内以 compact 模式渲染，ToolShell 自动处理 compact 外观。
-->
<script lang="ts">
export const toolNames = ['Read']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import type { ReadStructured } from '@renderer/types/tool-structured'
import ToolShell from './ToolShell.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), {
  compact: false
})

/** 结构化输出（仅 completed/error 态有，且 kind 校验通过才返回） */
const structured = computed<ReadStructured | null>(() => {
  if (props.tool.tool !== 'Read') return null
  const s = props.tool.state
  if (s.status !== 'completed' && s.status !== 'error') return null
  const st = s.structured as ReadStructured | null | undefined
  if (!st || st.kind !== 'read') return null
  return st
})

/** 副标题：优先 structured.filePath，回退 input.file_path（pending/running 态用） */
const subtitle = computed(() => {
  if (structured.value?.filePath) return structured.value.filePath
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const p = (props.tool.input as Record<string, unknown> | null)?.file_path
  return typeof p === 'string' ? p : ''
})

/** input 中的 offset/limit 行范围元信息（可选，仅当用户指定时显示） */
const offset = computed<number | null>(() => {
  const s = props.tool.state
  if (s.status === 'pending') return null
  const v = (props.tool.input as Record<string, unknown> | null)?.offset
  return typeof v === 'number' ? v : null
})

const limit = computed<number | null>(() => {
  const s = props.tool.state
  if (s.status === 'pending') return null
  const v = (props.tool.input as Record<string, unknown> | null)?.limit
  return typeof v === 'number' ? v : null
})

/** 是否展示行范围 badge */
const hasRange = computed(() => offset.value !== null || limit.value !== null)

const hasDetails = computed(() => structured.value !== null || hasFallback.value || hasInput.value)

/** 兜底输出：structured=null 时（如文件不存在/IO 错误），从 content/error 重建文本 */
const { fallbackText, hasFallback, hasInput } = useToolFallback(() => props.tool)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="structured" class="ts-section">
      <!-- is-static：不可折叠的静态分区头，仅展示已读取的文件路径 -->
      <div class="ts-section-head is-static">
        <span class="ts-section-label">已读取</span>
        <span class="ts-section-label ts-file-path" style="font-weight: 400">{{ structured.filePath }}</span>
      </div>
      <!-- 行范围元信息（offset/limit 存在时才显示） -->
      <div v-if="hasRange" class="ts-section-body">
        <div class="ts-meta">
          <span v-if="offset !== null" class="ts-meta-item">起始行 {{ offset }}</span>
          <span v-if="limit !== null" class="ts-meta-item">读取 {{ limit }} 行</span>
        </div>
      </div>
    </div>
    <!-- 兜底：structured=null 但有错误/输出文本时显示（如文件不存在/IO 错误等后端错误兜底场景） -->
    <div v-else-if="hasFallback" class="ts-section-body">
      <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ fallbackText }}</pre>
    </div>
  </ToolShell>
</template>
