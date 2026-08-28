<!--
  耗时折叠标签：任务完成后在消息顶部生成，包裹除 mainagent 最终输出文本外的所有内容。

  - 折叠态（默认）：只显示「⏱ 耗时 Xs」一行
  - 展开态：内部用 MessageGroups 渲染所有被包裹的 PartGroup
  - bare 裸模式（流式期间/纯文本消息）：不渲染折叠头、内容恒展开，等效原位渲染 MessageGroups
  - 仿 ToolBlock 卡片风格，但更轻量（无头像、无状态图标）

  设计意图：把工具调用、推理过程、子 Agent 等中间过程折叠到顶部，
  外部只保留 mainagent 的最终输出文本，保持对话流清爽。

  组件树恒定设计：bare 与非 bare 两种模式共用同一棵树（header 条件渲染、
  MessageGroups 位置固定），切换时组件实例全部复用不卸载——避免流式→完成
  切换瞬间 ToolShell/SubagentBlock 内 hover 中的 NPopover 触发器被卸载，
  引发 naive-ui 竞态报错（getBoundingClientRect/contains of null）。
-->
<script setup lang="ts">
import { ref } from 'vue'
import { NIcon } from 'naive-ui'
import { ChevronDownOutline } from '@vicons/ionicons5'
import MessageGroups from './MessageGroups.vue'
import type { PartGroup } from '@renderer/types/part'

withDefaults(defineProps<{
  /** 耗时文本（如 "12s"、"1分30s"），bare 模式下可为空字符串 */
  durationText: string
  /** 被包裹的 PartGroup 列表 */
  groups: PartGroup[]
  /** 所属消息 ID（用于从 sessionStore 获取 Part 数据） */
  messageId: string
  /** 裸模式：不渲染折叠头、内容恒展开（流式期间/纯文本消息由 MessageItem 传入） */
  bare?: boolean
}>(), { bare: false })

/** 透传子会话跳转事件 */
defineEmits<{
  (e: 'navigate-subagent', sessionId: string): void
}>()

/** 默认折叠 */
const collapsed = ref(true)

function toggle(): void {
  collapsed.value = !collapsed.value
}
</script>

<template>
  <div class="activity-collapsible" :class="{ 'is-bare': bare }">
    <!-- 折叠头部行（bare 模式不渲染；header 自身不含 popover，可安全条件渲染） -->
    <div v-if="!bare" class="activity-header" @click="toggle">
      <span class="activity-label">任务耗时 {{ durationText }}</span>
      <NIcon :size="12" class="activity-chevron" :class="{ 'is-collapsed': collapsed }">
        <ChevronDownOutline />
      </NIcon>
    </div>

    <!-- 展开内容区：bare 模式恒显示。MessageGroups 位置恒定，跨 bare 切换实例复用 -->
    <div v-show="bare || !collapsed" class="activity-body">
      <MessageGroups :groups="groups" :message-id="messageId" @navigate-subagent="$emit('navigate-subagent', $event)" />
    </div>
  </div>
</template>

<style scoped>
.activity-collapsible {
  margin-bottom: var(--spacing-sm);
}

.activity-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  padding-bottom: var(--spacing-sm);
  margin-bottom: var(--spacing-sm);
  border-bottom: 1px solid var(--border-color);
  cursor: pointer;
  user-select: none;
  font-size: var(--font-size-sm);
  color: var(--text-secondary);
  transition: color var(--transition-fast);
  width: fit-content;
}

.activity-header:hover {
  color: var(--text-primary);
}

.activity-chevron {
  color: var(--text-tertiary);
  transition: transform 0.15s ease;
  flex-shrink: 0;
}

.activity-chevron.is-collapsed {
  transform: rotate(-90deg);
}

.activity-label {
  font-weight: 400;
  font-variant-numeric: tabular-nums;
}

.activity-body {
  padding-bottom: var(--spacing-sm);
}

/* ========== 裸模式（流式期间原位渲染，去除折叠态专属间距） ========== */
.activity-collapsible.is-bare {
  margin-bottom: 0;
}

.activity-collapsible.is-bare .activity-body {
  padding-bottom: 0;
}
</style>
