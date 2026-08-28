<!--
  上下文工具组组件：把连续的 context 类工具（Read/Glob/Grep）折叠为单个 UI 单元。

  支持两种模式：
  - 默认模式（卡片）：带边框/背景的卡片
  - compact 模式（行内简约）：无卡片边框/背景，仅折叠行+缩进，用于 subagent 内部

  - 折叠态（默认）：显示状态图标 + "正在收集上下文"/"已收集上下文" + 工具计数摘要
  - 展开态：列出组内每个工具的 ToolBlock

  折叠状态设计（模块级共享）：
  - contextGroupExpandState 为模块级 reactive Map，所有 ContextToolGroup 实例共享
  - 按 group 的首个 part.id 索引（稳定 key），每组独立，同层组互不影响
  - 组件实例重建后从共享 Map 读取上次状态，避免流式期间重渲染导致状态丢失
-->
<script lang="ts">
// 模块级折叠状态：所有 ContextToolGroup 实例共享，按组首个 part.id 索引
import { reactive } from 'vue'

const contextGroupExpandState = reactive(new Map<string, boolean>())
</script>

<script setup lang="ts">
import { computed } from 'vue'
import { NIcon } from 'naive-ui'
import { ChevronDownOutline, SyncCircleOutline, CheckmarkCircleOutline } from '@vicons/ionicons5'
import ToolBlock from './ToolBlock.vue'
import type { ToolPart } from '@renderer/types/part'

const props = withDefaults(defineProps<{
  parts: ToolPart[]
  /** 紧凑模式：无卡片边框/背景，折叠行风格，用于 subagent 内部 */
  compact?: boolean
}>(), {
  compact: false
})

/** 组唯一 key：用首个 part.id（组内第一个工具的 callId），稳定不变 */
const groupKey = computed(() => props.parts[0]?.id ?? '')

/** 组折叠状态（读写共享 Map，默认折叠） */
const expanded = computed<boolean>({
  get: () => contextGroupExpandState.get(groupKey.value) ?? false,
  set: (v) => contextGroupExpandState.set(groupKey.value, v)
})

function toggle(): void {
  expanded.value = !expanded.value
}

const pending = computed(() =>
  props.parts.some(
    (p) => p.state.status === 'pending' || p.state.status === 'running'
  )
)

const summary = computed(() => {
  const counts = new Map<string, number>()
  for (const p of props.parts) {
    counts.set(p.tool, (counts.get(p.tool) ?? 0) + 1)
  }
  return [...counts.entries()].map(([name, n]) => `${name} ${n}`).join(' · ')
})
</script>

<template>
  <!-- ========== 紧凑模式（subagent 内部） ========== -->
  <div v-if="compact" class="context-group context-compact">
    <div class="compact-header" @click="toggle">
      <NIcon :size="10" class="compact-chevron" :class="{ 'is-collapsed': !expanded }">
        <ChevronDownOutline />
      </NIcon>
      <NIcon :size="12" :color="pending ? 'var(--color-primary)' : 'var(--color-success, #10b981)'" class="compact-status-icon" :class="{ 'is-spinning': pending }">
        <component :is="pending ? SyncCircleOutline : CheckmarkCircleOutline" />
      </NIcon>
      <span class="compact-label">{{ pending ? '收集上下文' : '已收集上下文' }}</span>
      <span class="compact-summary">{{ summary }}</span>
    </div>
    <div v-show="expanded" class="compact-body">
      <ToolBlock v-for="part in parts" :key="part.id" :tool="part" compact />
    </div>
  </div>

  <!-- ========== 默认模式（卡片，主对话顶层） ========== -->
  <div v-else class="context-group context-card">
    <div class="card-header" @click="toggle">
      <NIcon :size="12" class="card-chevron" :class="{ 'is-expanded': expanded }">
        <ChevronDownOutline />
      </NIcon>
      <span class="card-label">{{ pending ? '正在收集上下文' : '已收集上下文' }}</span>
      <span class="card-summary">{{ summary }}</span>
    </div>
    <div v-show="expanded" class="card-body">
      <ToolBlock v-for="part in parts" :key="part.id" :tool="part" />
    </div>
  </div>
</template>

<style scoped>
/* ========== 紧凑模式（subagent 内部） ========== */
.context-compact {
  font-size: var(--font-size-xs);
  line-height: 1.4;
  margin: 1px 0;
}

.compact-header {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 2px 4px;
  margin: 0 -4px;
  cursor: pointer;
  user-select: none;
  border-radius: 4px;
  transition: background 0.12s ease;
  color: var(--text-secondary);
}

.compact-header:hover {
  background: var(--bg-hover);
}

.compact-chevron {
  color: var(--text-quaternary);
  transition: transform 0.15s ease;
  flex-shrink: 0;
}

.compact-chevron.is-collapsed {
  transform: rotate(-90deg);
}

.compact-status-icon {
  flex-shrink: 0;
}

.compact-status-icon.is-spinning {
  animation: spin 1.2s linear infinite;
}

.compact-label {
  font-weight: 500;
  color: var(--text-secondary);
  flex-shrink: 0;
}

.compact-summary {
  color: var(--text-tertiary);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}

.compact-body {
  margin-left: 8px;
  padding-left: 10px;
  border-left: 1.5px solid var(--border-color);
  display: flex;
  flex-direction: column;
  gap: 1px;
  margin-top: 1px;
}

/* ========== 卡片模式（主对话顶层） ========== */
.context-card {
  margin: var(--spacing-sm) 0;
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
  background: var(--bg-secondary, var(--bg-hover));
  overflow: hidden;
}

.card-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  padding: var(--spacing-xs) var(--spacing-md);
  cursor: pointer;
  user-select: none;
  font-size: var(--font-size-xs);
  color: var(--text-secondary);
}

.card-header:hover {
  background: var(--bg-hover);
}

.card-chevron {
  transition: transform 0.15s ease;
  flex-shrink: 0;
}

.card-chevron.is-expanded {
  transform: rotate(0deg);
}

.card-chevron:not(.is-expanded) {
  transform: rotate(-90deg);
}

.card-label {
  font-weight: 500;
}

.card-summary {
  color: var(--text-tertiary);
  font-variant-numeric: tabular-nums;
}

.card-body {
  border-top: 1px solid var(--border-color);
  padding: var(--spacing-xs) 0;
}

@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}
</style>
