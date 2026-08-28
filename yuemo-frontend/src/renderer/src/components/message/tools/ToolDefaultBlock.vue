<!--
  兜底工具组件 —— 处理所有未注册专用组件的工具。

  渲染输入（JSON）+ 输出（文本）两个可折叠分区。
  副标题从 input 自动提取首个有值的关键字段（参考 opencode GenericTool.label）。
-->
<script setup lang="ts">
import { computed, ref } from 'vue'
import { NIcon, NCode } from 'naive-ui'
import { ChevronDownOutline } from '@vicons/ionicons5'
import type { ToolPart } from '@renderer/types/part'
import { toolContentText } from '@renderer/utils/toolContent'
import ToolShell from './ToolShell.vue'

const props = withDefaults(defineProps<{
  tool: ToolPart
  compact?: boolean
}>(), {
  compact: false
})

/** 从 input 提取首个有值的关键字段作为副标题（顺序参考 opencode GenericTool） */
const subtitle = computed(() => {
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const input = (props.tool.input ?? {}) as Record<string, unknown>
  const keys = ['description', 'query', 'url', 'filePath', 'file_path', 'path', 'pattern', 'name', 'command', 'skill', 'prompt', 'subagent_type']
  for (const key of keys) {
    const v = input[key]
    if (typeof v === 'string' && v.length > 0) return v.length > 80 ? v.slice(0, 80) : v
  }
  return ''
})

/** input 显示文本（JSON 序列化） */
const inputText = computed(() => {
  const s = props.tool.state
  if (s.status === 'pending') return s.input ?? ''
  try {
    return JSON.stringify(props.tool.input, null, 2)
  } catch {
    return String(props.tool.input)
  }
})

/** output 显示文本 */
const outputText = computed(() => {
  const s = props.tool.state
  if (s.status === 'completed') return toolContentText(s.content, s.structured)
  if (s.status === 'error') return s.error.message
  if (s.status === 'running') {
    return toolContentText(s.content, s.structured)
  }
  return ''
})

const hasInput = computed(() => {
  const s = props.tool.state
  if (s.status === 'pending') return !!s.input
  return props.tool.input && Object.keys(props.tool.input).length > 0
})

const hasOutput = computed(() => !!outputText.value)

const hasDetails = computed(() => hasInput.value || hasOutput.value)

const inputCollapsed = ref(true)
const outputCollapsed = ref(false)

function toggleInput(): void {
  inputCollapsed.value = !inputCollapsed.value
}
function toggleOutput(): void {
  outputCollapsed.value = !outputCollapsed.value
}
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <!-- 输入区 -->
    <div v-if="hasInput" class="ts-section">
      <div class="ts-section-head" @click="toggleInput">
        <span class="ts-section-label">输入</span>
        <NIcon :size="9" class="ts-section-toggle" :class="{ 'is-collapsed': inputCollapsed }">
          <ChevronDownOutline />
        </NIcon>
      </div>
      <div v-show="!inputCollapsed" class="ts-section-body">
        <!-- compact 模式用 pre，卡片模式用 NCode 高亮 -->
        <pre v-if="compact" class="ts-code">{{ inputText }}</pre>
        <NCode v-else :code="inputText" language="json" word-wrap />
      </div>
    </div>
    <!-- 输出区 -->
    <div v-if="hasOutput" class="ts-section">
      <div class="ts-section-head" @click="toggleOutput">
        <span class="ts-section-label">{{ tool.state.status === 'error' ? '错误' : '输出' }}</span>
        <NIcon :size="9" class="ts-section-toggle" :class="{ 'is-collapsed': outputCollapsed }">
          <ChevronDownOutline />
        </NIcon>
      </div>
      <div v-show="!outputCollapsed" class="ts-section-body">
        <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ outputText }}</pre>
      </div>
    </div>
  </ToolShell>
</template>
