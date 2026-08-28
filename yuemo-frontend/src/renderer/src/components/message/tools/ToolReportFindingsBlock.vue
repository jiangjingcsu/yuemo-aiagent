<!--
  ReportFindings 工具渲染组件 —— 代码审查发现上报。

  后端 ReportFindingsTool 返回 markdown 格式审查报告（已按 verdict 降序排序），
  每条 finding 包含文件、分类、失败场景、处理结果等字段。本组件用 MarkdownView 渲染 result，
  让 markdown 标题/列表/加粗正确呈现。
  - subtitle：N 项发现（N 来自 input.findings 数组长度），无 findings 时回退到 input.level
  - slot：completed 态用 MarkdownView 渲染 markdown；error 态标红显示错误；running 态用 .ts-pre 显示流式文本
-->
<script lang="ts">
export const toolNames = ['ReportFindings']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import { toolContentText } from '@renderer/utils/toolContent'
import ToolShell from './ToolShell.vue'
import MarkdownView from '../MarkdownView.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), {
  compact: false
})

/**
 * 副标题：优先显示 "N 项发现"（N 取 input.findings 数组长度）；
 * 无 findings 数组时回退显示 input.level（审查努力级别 code）。
 */
const subtitle = computed(() => {
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const input = (props.tool.input ?? {}) as Record<string, unknown>
  const findings = input.findings
  if (Array.isArray(findings)) {
    return `${findings.length} 项发现`
  }
  const level = input.level
  return typeof level === 'string' ? level : ''
})

/** 结果文本：completed 取 result；error 取错误信息；running 取流式累积文本 */
const resultText = computed(() => {
  const s = props.tool.state
  if (s.status === 'completed') return toolContentText(s.content, s.structured)
  if (s.status === 'error') return s.error.message
  if (s.status === 'running') {
    return toolContentText(s.content, s.structured)
  }
  return ''
})

/** 是否用 MarkdownView 渲染：仅 completed 态且 result 非空时走 markdown 路径 */
const useMarkdown = computed(() => props.tool.state.status === 'completed' && !!resultText.value)

const { hasInput } = useToolFallback(() => props.tool)
const hasDetails = computed(() => !!resultText.value || hasInput.value)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="hasDetails" class="ts-section">
      <div class="ts-section-head is-static">
        <span class="ts-section-label">审查报告</span>
      </div>
      <div class="ts-section-body">
        <!-- completed 态用 MarkdownView 渲染 markdown 报告；其他态用 .ts-pre 显示文本 -->
        <MarkdownView v-if="useMarkdown" :content="resultText" />
        <pre v-else class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ resultText }}</pre>
      </div>
    </div>
  </ToolShell>
</template>
