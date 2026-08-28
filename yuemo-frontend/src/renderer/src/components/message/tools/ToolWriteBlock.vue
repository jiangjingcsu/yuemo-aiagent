<!--
  Write 工具组件 —— 渲染文件写入的代码内容。
  通过 CodeBlock 展示写入的代码，语言从文件扩展名推断，分区头显示字符数。
-->
<script lang="ts">
export const toolNames = ['Write']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import type { WriteStructured } from '@renderer/types/tool-structured'
import ToolShell from './ToolShell.vue'
import CodeBlock from '../CodeBlock.vue'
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

/** Write 结构化输出（仅 completed/error 态有） */
const writeStructured = computed<WriteStructured | null>(() => {
  const s = props.tool.state
  if (s.status !== 'completed' && s.status !== 'error') return null
  const structured = s.structured as WriteStructured | null | undefined
  if (!structured || structured.kind !== 'write') return null
  return structured
})

/** 从文件扩展名推断代码语言（供 CodeBlock 使用） */
function languageFromPath(filePath: string): string {
  const ext = filePath.split('.').pop()?.toLowerCase() ?? ''
  const map: Record<string, string> = {
    js: 'javascript', ts: 'typescript', vue: 'vue', java: 'java',
    py: 'python', go: 'go', rs: 'rust', c: 'c', cpp: 'cpp', cs: 'csharp',
    html: 'html', css: 'css', scss: 'scss', json: 'json', md: 'markdown',
    xml: 'xml', yml: 'yaml', yaml: 'yaml', sh: 'bash', ps1: 'powershell',
    kt: 'kotlin', rb: 'ruby', php: 'php', swift: 'swift', sql: 'sql'
  }
  return map[ext] ?? 'text'
}

/** Write 工具的代码语言 */
const writeLanguage = computed(() => {
  const w = writeStructured.value
  return w ? languageFromPath(w.filePath) : 'text'
})

/** 是否有代码内容可展示 */
const hasDetails = computed(() => writeStructured.value !== null || hasFallback.value || hasInput.value)

/** 兜底输出：structured=null 时（如文件过大/IO 错误），从 content/error 重建文本 */
const { fallbackText, hasFallback, hasInput } = useToolFallback(() => props.tool)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="writeStructured" class="ts-section">
      <div class="ts-section-head is-static">
        <span class="ts-section-label">{{ writeStructured.chars }} 字符</span>
      </div>
      <div class="ts-section-body">
        <CodeBlock :code="writeStructured.content" :language="writeLanguage" />
      </div>
    </div>
    <!-- 兜底：structured=null 但有错误/输出文本时显示（如文件过大/IO 错误等后端错误兜底场景） -->
    <div v-else-if="hasFallback" class="ts-section-body">
      <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ fallbackText }}</pre>
    </div>
  </ToolShell>
</template>
