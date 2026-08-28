<!--
  Agent 工具组件 —— 渲染子 Agent 调用，提供子会话跳转链接。
  点击"查看子会话"触发 navigate-subagent 事件，由父组件处理路由。
  仅 completed/error 状态有 structured；running/pending 时只显示 header。
-->
<script lang="ts">
export const toolNames = ['Agent']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import type { AgentStructured } from '@renderer/types/tool-structured'
import ToolShell from './ToolShell.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), {
  compact: false
})

/** 点击子会话链接时触发，由父组件处理路由跳转 */
const emit = defineEmits<{
  (e: 'navigate-subagent', sessionId: string): void
}>()

/** 副标题：input.subagent_type */
const subtitle = computed(() => {
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const input = (props.tool.input ?? {}) as Record<string, unknown>
  return (input.subagent_type as string) ?? ''
})

/** Agent 结构化输出（仅 completed/error 态有，需含 childSessionId） */
const agentStructured = computed<AgentStructured | null>(() => {
  const s = props.tool.state
  if (s.status !== 'completed' && s.status !== 'error') return null
  const structured = s.structured as AgentStructured | null | undefined
  if (!structured || structured.kind !== 'agent' || !structured.childSessionId) return null
  return structured
})

/** running/pending 时无 structured，但有 input 即可展开查看输入参数 */
const hasDetails = computed(() => agentStructured.value !== null || hasFallback.value || hasInput.value)

/** 兜底输出：structured=null 时（如 Agent 不存在/递归超限），从 content/error 重建文本 */
const { fallbackText, hasFallback, hasInput } = useToolFallback(() => props.tool)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="agentStructured" class="ts-section">
      <div class="ts-section-head is-static">
        <span class="ts-section-label">{{ agentStructured.agentName }}</span>
      </div>
      <div class="ts-section-body">
        <button class="ts-link" @click="emit('navigate-subagent', agentStructured.childSessionId)">
          查看子会话
        </button>
      </div>
    </div>
    <!-- 兜底：structured=null 但有错误/输出文本时显示（如 Agent 不存在/递归超限等后端错误兜底场景） -->
    <div v-else-if="hasFallback" class="ts-section-body">
      <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ fallbackText }}</pre>
    </div>
  </ToolShell>
</template>
