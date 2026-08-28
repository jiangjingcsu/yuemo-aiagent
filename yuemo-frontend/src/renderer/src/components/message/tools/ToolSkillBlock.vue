<!--
  Skill 工具渲染组件 —— 加载并展示 SKILL.md 内容。

  后端 SkillTool 返回 markdown 风格文本，含 <skill_content> 与 <skill_files> 结构化标签
  （对齐 opencode 的 Skill 工具输出格式）。本组件不解析 XML 标签，直接用 .ts-pre 原样展示，
  让用户能看到完整 skill 正文与附属文件清单。
  - subtitle：input.skill（skill 名）
  - slot：result 文本用 .ts-pre 显示；running 态显示流式累积内容；error 态标红显示错误
-->
<script lang="ts">
export const toolNames = ['Skill']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import { toolContentText } from '@renderer/utils/toolContent'
import ToolShell from './ToolShell.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), {
  compact: false
})

/** 副标题：取 input.skill（skill 名），pending 态无 input 结构返回空 */
const subtitle = computed(() => {
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const input = (props.tool.input ?? {}) as Record<string, unknown>
  const skill = input.skill
  return typeof skill === 'string' ? skill : ''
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

const { hasInput } = useToolFallback(() => props.tool)
const hasDetails = computed(() => !!resultText.value || hasInput.value)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="hasDetails" class="ts-section">
      <div class="ts-section-head is-static">
        <span class="ts-section-label">Skill 内容</span>
      </div>
      <div class="ts-section-body">
        <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ resultText }}</pre>
      </div>
    </div>
  </ToolShell>
</template>
