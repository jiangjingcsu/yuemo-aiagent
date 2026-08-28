<!--
  推理块共用组件：TRAE 风格思考卡片。

  职责：
  - 渲染单个 ReasoningPart，独立卡片容器（背景色 + 圆角 + 边框）
  - 流式期间高亮边框 + 图标脉冲动画 + 闪烁光标，完成后回归中性色
  - 文案随流式状态切换：「思考中」→「已思考」
  - 默认折叠态：流式期间展开、完成后折叠；用户主动操作后以用户状态为准
  - 显示推理耗时（ms/s/分秒）

  复用方：
  - MessageGroups.vue（main agent 顶层 reasoning）
  - SubagentBlock.vue（subagent 内嵌 reasoning）

  抽取自 MessageGroups.vue 原 thinking-block 内联模板，消除 subagent 侧另起炉灶
  造成的文案/样式不一致（subagent 原固定显示「推理过程」，现统一为「思考中/已思考」）。
-->
<script setup lang="ts">
import { ref } from 'vue'
import { NIcon } from 'naive-ui'
import { BulbOutline, ChevronDownOutline, SparklesOutline } from '@vicons/ionicons5'
import MarkdownView from './MarkdownView.vue'
import type { ReasoningPart } from '@renderer/types/part'

const props = defineProps<{
  part: ReasoningPart
}>()

/**
 * 用户是否主动操作过本块的展开状态。
 * - undefined：未操作，按默认语义（流式展开、完成折叠）
 * - true/false：用户已切换，以此为准
 *
 * ponytail: 每个组件实例只绑定一个 part，用单个 ref 替代原 MessageGroups.vue 的
 * reactive Map（Map 是为一个实例渲染多个 reasoning 而设，此处无此需求）。
 */
const userToggled = ref<boolean | undefined>(undefined)

function isStreaming(): boolean {
  return !props.part.time?.end
}

function isExpanded(): boolean {
  if (userToggled.value !== undefined) return userToggled.value
  // 默认：流式期间展开，完成后折叠
  return !props.part.time?.end
}

function toggle(): void {
  userToggled.value = !isExpanded()
}

/**
 * 格式化推理耗时（ms → 可读文本）。
 * 完成时用 time.start..time.end 计算，流式期间用 time.start..now 实时计算。
 */
function formatDuration(): string {
  if (!props.part.time?.start) return ''
  const end = props.part.time.end ?? Date.now()
  const ms = end - props.part.time.start
  if (ms < 1000) return `${ms}ms`
  const sec = Math.floor(ms / 1000)
  if (sec < 60) return `${sec}s`
  return `${Math.floor(sec / 60)}分${sec % 60}s`
}
</script>

<template>
  <div
    class="thinking-block"
    :class="{
      'is-streaming': isStreaming(),
      'is-collapsed': !isExpanded()
    }"
  >
    <div class="thinking-header" @click="toggle">
      <NIcon :size="14" class="thinking-icon">
        <SparklesOutline v-if="isStreaming()" />
        <BulbOutline v-else />
      </NIcon>
      <span class="thinking-label">
        {{ isStreaming() ? '思考中' : '已思考' }}
      </span>
      <span v-if="formatDuration()" class="thinking-duration">
        {{ formatDuration() }}
      </span>
      <NIcon :size="12" class="thinking-chevron"><ChevronDownOutline /></NIcon>
    </div>
    <div v-show="isExpanded()" class="thinking-body">
      <MarkdownView :content="part.text" />
      <span v-if="isStreaming()" class="thinking-cursor">▊</span>
    </div>
  </div>
</template>

<style scoped>
/* ============ 推理块：TRAE 风格思考组件 ============
 * 设计要点：
 * - 独立卡片容器（背景色 + 圆角 + 边框），与正文明显分离
 * - 流式期间高亮边框 + 图标旋转动画，吸引用户注意
 * - 完成后回归中性色，避免长期占用视觉焦点
 * - 左侧色条作为辅助视觉锚点（流式=主色，完成=边框色）
 */
.thinking-block {
  margin: var(--spacing-sm) 0;
  background: var(--bg-hover);
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
  overflow: hidden;
  transition: border-color 0.2s ease, background 0.2s ease;
}

.thinking-block.is-streaming {
  border-color: var(--color-primary);
  background: var(--color-primary-bg, rgba(59, 130, 246, 0.04));
}

[data-theme='light'] .thinking-block.is-streaming {
  background: rgba(59, 130, 246, 0.04);
}

.thinking-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  cursor: pointer;
  user-select: none;
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  padding: var(--spacing-xs) var(--spacing-sm);
  transition: color 0.15s ease;
}

.thinking-header:hover {
  color: var(--text-secondary)
}

.thinking-block.is-streaming .thinking-header {
  color: var(--color-primary);
}

.thinking-icon {
  flex-shrink: 0;
}

.thinking-block.is-streaming .thinking-icon {
  animation: thinking-pulse 1.5s ease-in-out infinite;
}

@keyframes thinking-pulse {
  0%, 100% { opacity: 1; transform: scale(1); }
  50% { opacity: 0.6; transform: scale(0.9); }
}

.thinking-label {
  font-weight: 500;
  letter-spacing: 0.01em;
}

.thinking-duration {
  font-variant-numeric: tabular-nums;
  opacity: 0.7;
  font-size: 10px;
}

.thinking-chevron {
  margin-left: auto;
  transition: transform 0.15s ease;
}

.thinking-block.is-collapsed .thinking-chevron {
  transform: rotate(-90deg);
}

.thinking-body {
  padding: var(--spacing-xs) var(--spacing-sm) var(--spacing-sm);
  font-size: var(--font-size-sm);
  color: var(--text-secondary);
  line-height: var(--line-height-relaxed);
  border-top: 1px dashed var(--border-color);
}

.thinking-body :deep(p:last-child) {
  margin-bottom: 0;
}

/* 流式光标：闪烁的方块字符，紧跟文本末尾 */
.thinking-cursor {
  display: inline-block;
  color: var(--color-primary);
  animation: cursor-blink 1s steps(2) infinite;
  margin-left: 2px;
  font-size: 0.85em;
  vertical-align: baseline;
}

@keyframes cursor-blink {
  0%, 50% { opacity: 1; }
  50.01%, 100% { opacity: 0; }
}
</style>
