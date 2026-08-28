<!--
  PlanExit 工具渲染组件 —— 退出计划模式，切回 coder 执行计划。

  plan agent 完成 5 阶段规划工作流后调用，用户同意后切换会话 agent 到 coder。
  input.planFile 可选（LLM 传入的 plan 文件名）。
  result 文本含计划文件路径（格式："已切回 coder agent。计划文件路径: <path>..."），
  解析出路径后用 .ts-meta-item 单独展示，便于一眼看到关键信息。

  渲染策略：
  - 副标题优先用 input.planFile，无则用"退出计划模式"
  - result 文本用 .ts-pre 完整展示（可折叠）
  - 若 result 中解析出路径，额外用 .ts-meta-item 高亮显示
-->
<script lang="ts">
export const toolNames = ['PlanExit']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import { toolContentText } from '@renderer/utils/toolContent'
import ToolShell from './ToolShell.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), { compact: false })

/** 从 input 提取 planFile（pending 态 input 为 string，其他态为对象） */
const planFile = computed<string>(() => {
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const v = (props.tool.input as Record<string, unknown> | null)?.planFile
  return typeof v === 'string' && v.length > 0 ? v : ''
})

/** 副标题：优先用 planFile，回退固定文案 */
const subtitle = computed(() => planFile.value || '退出计划模式')

/** 完成态提取 result 文本，错误态提取 error.message */
const resultText = computed(() => {
  const s = props.tool.state
  if (s.status === 'completed') return toolContentText(s.content, s.structured)
  if (s.status === 'error') return s.error.message
  return ''
})

/**
 * 从 result 文本中提取计划文件路径。
 * 后端格式固定为 "计划文件路径: <path>。"（见 PlanExitTool.doExecute），
 * ponytail: 用简单正则提取即可；若后端格式变更需同步调整此处。
 */
const planPath = computed<string>(() => {
  if (!resultText.value) return ''
  const m = resultText.value.match(/计划文件路径:\s*([^\s。]+)/)
  return m ? m[1] : ''
})

/** 无内容时隐藏折叠箭头 */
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
        <div v-if="planPath" class="ts-meta">
          <span class="ts-meta-item">{{ planPath }}</span>
        </div>
        <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ resultText }}</pre>
      </div>
    </div>
  </ToolShell>
</template>
