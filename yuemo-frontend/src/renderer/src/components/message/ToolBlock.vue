<!--
  工具调用块组件 —— 薄分发器。
  根据 tool.tool 名称从注册表（./tools）选择对应的子组件渲染，
  未注册的工具走 ToolDefaultBlock 兜底。
  对外接口保持不变：props (tool, compact) + emit (navigate-subagent)。
-->
<script setup lang="ts">
import { computed } from 'vue'
import type { Component } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import { TOOL_COMPONENTS, DEFAULT_TOOL_COMPONENT } from './tools'

const props = withDefaults(defineProps<{
  tool: ToolPart
  /** 紧凑模式：无卡片边框/背景，折叠行风格，用于 subagent 内部 */
  compact?: boolean
}>(), {
  compact: false
})

/** Agent 工具点击子会话跳转时触发，由父组件处理路由 */
const emit = defineEmits<{
  (e: 'navigate-subagent', sessionId: string): void
}>()

/** 根据工具名选择渲染组件，未命中走兜底 */
const ActiveComponent = computed<Component | null>(() => {
  return TOOL_COMPONENTS[props.tool.tool] ?? DEFAULT_TOOL_COMPONENT
})
</script>

<template>
  <component
    v-if="ActiveComponent"
    :is="ActiveComponent"
    :tool="tool"
    :compact="compact"
    @navigate-subagent="emit('navigate-subagent', $event)"
  />
</template>
