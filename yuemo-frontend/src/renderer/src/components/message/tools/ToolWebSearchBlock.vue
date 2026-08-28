<!--
  WebSearch 工具渲染组件 —— 网络搜索结果列表。

  参考 opencode websearch：结果渲染为可点击链接列表。
  - 仅 completed/error 态有 structured；pending/running 态隐藏详情，只显示 header 加载状态。
  - results 为空时显示「无搜索结果」提示。
-->
<script lang="ts">
export const toolNames = ['WebSearch']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import type { WebSearchStructured } from '@renderer/types/tool-structured'
import ToolShell from './ToolShell.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), {
  compact: false
})

/** 结构化输出（仅 completed/error 态有，且 kind 校验通过才返回） */
const structured = computed<WebSearchStructured | null>(() => {
  if (props.tool.tool !== 'WebSearch') return null
  const s = props.tool.state
  if (s.status !== 'completed' && s.status !== 'error') return null
  const st = s.structured as WebSearchStructured | null | undefined
  if (!st || st.kind !== 'websearch') return null
  return st
})

/** 副标题：优先取 structured.query，回退到 input.query（pending/running 态用） */
const subtitle = computed(() => {
  if (structured.value?.query) return structured.value.query
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const q = (props.tool.input as Record<string, unknown> | null)?.query
  return typeof q === 'string' ? q : ''
})

/** 是否有可展开详情：有 structured 且结果非空才展开 */
const hasDetails = computed(() => structured.value !== null || hasFallback.value || hasInput.value)

/** 兜底输出：structured=null 时（如搜索失败/无结果），从 content/error 重建文本 */
const { fallbackText, hasFallback, hasInput } = useToolFallback(() => props.tool)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="structured" class="ts-results">
      <div v-for="(r, i) in structured.results" :key="i" class="ts-result">
        <a :href="r.url" target="_blank" rel="noopener" class="ts-result-title">{{ r.title }}</a>
        <div class="ts-result-url">{{ r.url }}</div>
        <div v-if="r.snippet" class="ts-result-snippet">{{ r.snippet }}</div>
      </div>
      <!-- 无结果兜底：provider 返回空列表时给出明确提示，避免渲染空白区域 -->
      <div v-if="structured.results.length === 0" class="ts-result-snippet">无搜索结果</div>
    </div>
    <!-- 兜底：structured=null 但有错误/输出文本时显示（如搜索失败/无结果等后端错误兜底场景） -->
    <div v-else-if="hasFallback" class="ts-section-body">
      <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ fallbackText }}</pre>
    </div>
  </ToolShell>
</template>
