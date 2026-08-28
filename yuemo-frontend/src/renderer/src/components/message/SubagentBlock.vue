<!--
  Subagent 折叠块组件：仿 TRAE Work 简约树状风格。

  - 无卡片边框/背景，仅一行可点击的 header
  - header：chevron + 状态图标 + agent 名 + 任务描述（截断）
  - 运行中自动展开（用户可手动折叠），完成后默认折叠
  - 展开后：左侧竖线 + 缩进，内部递归渲染子 Part（文本/推理/工具/嵌套 subagent）
  - 内部工具块/context 组以紧凑模式渲染（nested prop），避免盒子套盒子
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NIcon, NPopover, NTag } from 'naive-ui'
import {
  ChevronDownOutline,
  CheckmarkCircleOutline,
  CloseCircleOutline,
  SyncCircleOutline
} from '@vicons/ionicons5'
import MarkdownView from './MarkdownView.vue'
import ToolBlock from './ToolBlock.vue'
import ContextToolGroup from './ContextToolGroup.vue'
import ReasoningBlock from './ReasoningBlock.vue'
import type { Part, ReasoningPart, SubagentPart, TextPart, ToolPart } from '@renderer/types/part'
import { renderable } from '@renderer/composables/useRenderable'
import { isContextGroupTool } from '@renderer/composables/usePartGroup'
import { hasAskingInParts } from '@renderer/composables/useAskingDetection'
import { useSessionStore } from '@renderer/stores/session'

const props = defineProps<{
  subagent: SubagentPart
}>()

/** 透传 ToolBlock 的子会话跳转事件 */
defineEmits<{
  (e: 'navigate-subagent', sessionId: string): void
}>()

const sessionStore = useSessionStore()

/**
 * Agent 信息（displayName/avatar），通过 agentCache 反查。
 * 与 MessageItem.vue 的 main agent 显示机制完全一致：
 * 后端 listAgents API → session.ts ensureAgentsLoaded → agentCache[wsId][agentName]
 * agentCache 在 ensureRuntimeInitialized 时异步加载，computed 响应式自动刷新。
 */
const agentInfo = computed(() => sessionStore.getAgentInfo(props.subagent.agentName) ?? null)

/** Agent 显示名称：优先 displayName，回退到内部 name（与 MessageItem.vue 一致） */
const agentDisplayName = computed(() => {
  const info = agentInfo.value
  if (info?.displayName) return info.displayName
  return props.subagent.agentName
})

/** Agent 头像 emoji：优先 agent.avatar，回退到默认机器人 emoji（与 MessageItem.vue 一致） */
const agentAvatar = computed(() => {
  const info = agentInfo.value
  if (info?.avatar) return info.avatar
  return '🤖'
})

/** tooltip 显示任务描述全文（折叠态 task 被截断到 100 字符，hover 看全文） */
const tooltipText = computed(() => props.subagent.task?.trim() || '')

/** 当前 subagent（含嵌套 subagent）内是否有 asking 态工具 */
const hasAsking = computed(() => hasAskingInParts(props.subagent.children))

/**
 * 折叠状态：
 * - 运行中或有 asking 态工具时默认展开（用户可手动折叠）
 * - 完成/失败默认折叠
 */
const collapsed = ref(props.subagent.state === 'running' || hasAsking.value ? false : true)

/** 运行中自动展开（状态从非 running → running 时展开） */
watch(
  () => props.subagent.state,
  (state, prev) => {
    if (state === 'running' && prev !== 'running') {
      collapsed.value = false
    }
  }
)

/** hasAsking 变为 true 时强制展开（让用户看到内嵌询问对话框） */
watch(hasAsking, (asking) => {
  if (asking) collapsed.value = false
})

function toggle(): void {
  collapsed.value = !collapsed.value
}

/** 状态元信息（含 default 兜底，与 ToolBlock.vue 保持一致，避免非法状态导致组件崩溃） */
const stateMeta = computed(() => {
  switch (props.subagent.state) {
    case 'running':
      return { icon: SyncCircleOutline, color: 'var(--color-primary)', text: '执行中' }
    case 'completed':
      return { icon: CheckmarkCircleOutline, color: 'var(--color-success, #10b981)', text: '已完成' }
    case 'error':
      return { icon: CloseCircleOutline, color: 'var(--color-error, #ef4444)', text: '失败' }
    default:
      // 防御性兜底：未知状态按失败处理，避免 stateMeta.color 访问 undefined 引发崩溃。
      // ponytail: 治本由后端 ToolState @JsonTypeInfo 保证 status 字段被序列化，此处仅作前端容错。
      return { icon: CloseCircleOutline, color: 'var(--color-error, #ef4444)', text: '未知' }
  }
})

/** 任务描述截断（折叠状态下过长截断） */
const taskDisplay = computed(() => {
  const task = props.subagent.task?.trim()
  if (!task) return '执行任务'
  return task.length > 100 ? task.slice(0, 100) + '…' : task
})

/** 可渲染的子 Part（过滤 step-start/step-finish/compaction） */
const children = computed<Part[]>(() => {
  return props.subagent.children.filter((p) => {
    if (p.type === 'step-start' || p.type === 'step-finish' || p.type === 'compaction') return false
    return renderable(p)
  })
})

/**
 * context 组 parts 数组引用稳定化缓存（同 MessageGroups.vue 口径）。
 *
 * subagent 事件到达时 refreshSubagentPart 会新建 SubagentPart（含新 children 浅拷贝数组），
 * 触发本组件重渲染 → childGroups 重算；若不缓存，context 组 parts 数组每次新建，
 * 导致 v-memo="[group.parts!]" 永不命中、ContextToolGroup 每次重渲染。
 * 缓存键为 ctx:${组首 tool.id}（组内稳定），随 SubagentBlock 实例卸载释放。
 */
const contextPartsCache = new Map<string, ToolPart[]>()

/** 把 children 按 context 工具分组，返回分组列表用于渲染 */
const childGroups = computed(() => {
  interface GroupItem {
    type: 'text' | 'reasoning' | 'tool' | 'subagent' | 'context'
    part?: Part
    parts?: ToolPart[]
    key: string
  }
  const result: GroupItem[] = []
  let contextStart = -1
  const flushContext = (endIdx: number) => {
    if (contextStart < 0) return
    const ctxParts = children.value
      .slice(contextStart, endIdx + 1)
      .filter((p): p is ToolPart => isContextGroupTool(p))
    if (ctxParts.length > 0) {
      // key 用组首 part.id（与 usePartGroup 主列表口径一致）：流式追加只扩展组尾，
      // 首 id 不变 → key 稳定 → ContextToolGroup 实例复用，避免 NPopover 触发器被卸载重建
      const key = `ctx:${ctxParts[0].id}`
      // 引用稳定化：组内工具引用集合未变时复用上次数组（配合 v-memo="[group.parts!]"，
      // 冻结已完成的 context 组；工具 running→completed 引用变化时自动失效重建）
      const prev = contextPartsCache.get(key)
      if (prev && prev.length === ctxParts.length && prev.every((p, i) => p === ctxParts[i])) {
        result.push({ type: 'context', parts: prev, key })
      } else {
        contextPartsCache.set(key, ctxParts)
        result.push({ type: 'context', parts: ctxParts, key })
      }
    }
    contextStart = -1
  }

  children.value.forEach((p, i) => {
    if (isContextGroupTool(p)) {
      if (contextStart < 0) contextStart = i
      return
    }
    flushContext(i - 1)
    if (p.type === 'subagent') {
      result.push({ type: 'subagent', part: p, key: p.id })
    } else if (p.type === 'text') {
      result.push({ type: 'text', part: p, key: p.id })
    } else if (p.type === 'reasoning') {
      result.push({ type: 'reasoning', part: p, key: p.id })
    } else if (p.type === 'tool') {
      result.push({ type: 'tool', part: p, key: p.id })
    }
  })
  flushContext(children.value.length - 1)
  return result
})
</script>

<template>
  <div class="subagent-block" :class="`state-${subagent.state}`">
    <!-- 折叠头部行（简约单行，无卡片）。NPopover 包裹提供 task 全文 tooltip -->
    <NPopover trigger="hover" placement="top" :delay="300" :disabled="!tooltipText" :show-arrow="true">
      <template #trigger>
        <div class="subagent-header" @click="toggle">
          <NIcon :size="11" class="subagent-chevron" :class="{ 'is-collapsed': collapsed }">
            <ChevronDownOutline />
          </NIcon>
          <NIcon :size="13" :color="stateMeta.color" class="subagent-status-icon">
            <component :is="stateMeta.icon" />
          </NIcon>
          <span class="subagent-avatar">{{ agentAvatar }}</span>
          <span class="subagent-name">{{ agentDisplayName }}</span>
          <span class="subagent-type-suffix">Agent</span>
          <NTag v-if="hasAsking" type="warning" size="tiny" :bordered="false" class="ask-badge">待确认</NTag>
          <span class="subagent-sep">·</span>
          <span class="subagent-task">{{ taskDisplay }}</span>
        </div>
      </template>
      <pre class="subagent-tooltip-task selectable">{{ tooltipText }}</pre>
    </NPopover>

    <!-- 展开内容区：左侧竖线 + 缩进，无背景 -->
    <div v-show="!collapsed" class="subagent-body">
      <template v-for="group in childGroups" :key="group.key">
        <!--
          v-memo 流式重渲染优化（同 MessageGroups.vue）：subagent 事件每到达 → SubagentPart
          新建 → 本组件重渲染 → childGroups 重算；对引用稳定的已完成子 Part 冻结整个子树，
          只让实际变化的分支更新。文本分支必须 memo 在 text 值（SubagentPartBuilder.onTextDelta
          原地 tp.text += delta 修改，part 引用不变，memo 在 [part] 会冻住流式文本）。
        -->
        <!-- 嵌套 subagent（递归）：part 引用随 refreshSubagentPart 变化，完成后稳定 → 冻结 -->
        <SubagentBlock v-if="group.type === 'subagent'" v-memo="[group.part as SubagentPart]" :subagent="group.part as SubagentPart" @navigate-subagent="$emit('navigate-subagent', $event)" />

        <!-- 文本块：memo 挂在 text 值（流式原地修改，text 每次 delta 变化才更新） -->
        <div v-else-if="group.type === 'text'" v-memo="[(group.part as TextPart).text]" class="child-text">
          <MarkdownView :content="(group.part as TextPart).text" />
        </div>

        <!-- 推理块：ReasoningBlock 共用组件（与 main agent 渲染一致）；推理 delta 不可变替换，引用变化才更新 -->
        <ReasoningBlock v-else-if="group.type === 'reasoning'" v-memo="[group.part as ReasoningPart]" :part="group.part as ReasoningPart" />

        <!-- 单个工具块（紧凑模式）：running→completed 引用变化自动失效，完成后稳定 → 冻结 -->
        <ToolBlock v-else-if="group.type === 'tool'" v-memo="[group.part as ToolPart]" :tool="group.part as ToolPart" compact @navigate-subagent="$emit('navigate-subagent', $event)" />

        <!-- Context 工具组（紧凑模式）：parts 数组已做引用稳定化 -->
        <ContextToolGroup v-else-if="group.type === 'context'" v-memo="[group.parts!]" :parts="group.parts!" compact />
      </template>

      <!-- 错误信息 -->
      <div v-if="subagent.state === 'error' && subagent.error" class="subagent-error">
        {{ subagent.error.message }}
      </div>
    </div>
  </div>
</template>

<style scoped>
.subagent-block {
  margin: 2px 0;
  font-size: var(--font-size-sm);
  line-height: 1.5;
}

/* ============ 头部行（简约风格，无卡片边框/背景） ============ */
.subagent-header {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 2px 4px;
  margin: 0 -4px;
  cursor: pointer;
  user-select: none;
  border-radius: 4px;
  transition: background 0.12s ease;
  color: var(--text-secondary);
}

.subagent-header:hover {
  background: var(--bg-hover);
}

.subagent-chevron {
  color: var(--text-quaternary);
  transition: transform 0.15s ease;
  flex-shrink: 0;
}

.subagent-chevron.is-collapsed {
  transform: rotate(-90deg);
}

.subagent-status-icon {
  flex-shrink: 0;
}

.state-running .subagent-status-icon {
  animation: subagent-spin 1.2s linear infinite;
}

.subagent-avatar {
  font-size: var(--font-size-sm);
  line-height: 1;
  flex-shrink: 0;
}

.subagent-name {
  font-weight: 600;
  color: var(--text-primary);
  font-size: var(--font-size-xs);
  flex-shrink: 0;
}

/* "Agent" 类型后缀：弱化样式，作为类型标记与普通工具区分 */
.subagent-type-suffix {
  color: var(--text-quaternary);
  font-size: var(--font-size-xs);
  font-weight: 400;
  flex-shrink: 0;
}

/* asking 态"待确认"标签 */
.ask-badge {
  margin-left: 2px;
  flex-shrink: 0;
}

.subagent-sep {
  color: var(--text-quaternary);
  font-size: var(--font-size-xs);
  flex-shrink: 0;
}

.subagent-task {
  color: var(--text-tertiary);
  font-size: var(--font-size-xs);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}

/* ============ 展开内容区（竖线 + 缩进，无背景） ============ */
.subagent-body {
  margin-left: 8px;
  padding-left: 10px;
  border-left: 1.5px solid var(--border-color);
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.child-text {
  font-size: var(--font-size-sm);
  line-height: var(--line-height-relaxed);
  color: var(--text-primary);
  padding: 2px 0;
}

/* 错误信息（行内提示，无卡片） */
.subagent-error {
  padding: 3px 6px;
  margin: 2px 0;
  border-radius: 4px;
  background: var(--color-error-bg, rgba(239, 68, 68, 0.06));
  color: var(--color-error, #ef4444);
  font-size: var(--font-size-xs);
}

@keyframes subagent-spin {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}

/* ========== tooltip 任务描述全文样式（对齐 ToolShell.ts-tooltip-input） ========== */
.subagent-tooltip-task {
  margin: 0;
  padding: var(--spacing-xs) var(--spacing-sm);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  font-size: var(--font-size-xs);
  white-space: pre-wrap;
  word-break: break-all;
  max-width: 420px;
  max-height: 280px;
  overflow-y: auto;
}
</style>
