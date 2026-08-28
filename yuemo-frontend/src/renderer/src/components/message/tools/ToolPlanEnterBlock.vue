<!--
  PlanEnter 工具渲染组件 —— 进入计划模式。

  简单状态切换工具：coder agent 调用后弹出确认询问，用户同意后会话切换到 plan agent。
  无输入参数，无 structured 结果。result 文本为后端返回的提示语（如"已切换到 plan agent..."）。

  渲染策略：
  - header 固定显示工具名 + 副标题"进入计划模式" + 状态
  - result 有内容时用 .ts-pre 显示（hasDetails 动态判定）
-->
<script lang="ts">
export const toolNames = ['PlanEnter']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import { toolContentText } from '@renderer/utils/toolContent'
import ToolShell from './ToolShell.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), { compact: false })

/** 固定副标题 */
const subtitle = computed(() => '进入计划模式')

/** 完成态提取 result 文本，错误态提取 error.message */
const resultText = computed(() => {
  const s = props.tool.state
  if (s.status === 'completed') return toolContentText(s.content, s.structured)
  if (s.status === 'error') return s.error.message
  return ''
})

/** 无 result 时隐藏折叠箭头，有内容或有 input 时才允许展开 */
const { hasInput } = useToolFallback(() => props.tool)
const hasDetails = computed(() => !!resultText.value || hasInput.value)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="resultText" class="ts-section">
      <div class="ts-section-head is-static">
        <span class="ts-section-label">结果</span>
      </div>
      <div class="ts-section-body">
        <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ resultText }}</pre>
      </div>
    </div>
  </ToolShell>
</template>
