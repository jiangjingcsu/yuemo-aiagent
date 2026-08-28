<!--
  工具统一容器组件 —— 所有工具子组件的渲染外壳。

  职责（参考 opencode BasicTool）：
  - 渲染标准化 header：折叠箭头 + 工具名首字母头像 + 工具名 + 副标题 + 退出码 badge + 状态图标/文字
  - 管理折叠状态（running 默认展开，其他默认折叠）
  - 切换 compact（subagent 内部行内风格）/ 卡片（主对话顶层卡片风格）两种外观
  - 提供 default slot 供子组件填充定制内容

  子组件契约：
    <ToolShell :tool="tool" :compact="compact" :subtitle="..." :exit-badge="..." :has-details="...">
      <div class="ts-section">...</div>
    </ToolShell>
  slot 内使用 tool-common.css 提供的语义化 class（.ts-section / .ts-pre / .ts-files 等），
  样式会自动适应 compact/卡片两种模式。

  折叠状态设计（模块级共享）：
  - toolCollapseState 为模块级 reactive Map，所有 ToolShell 实例共享同一份状态
  - 按 tool.id（callId）索引，每个工具独立折叠状态，同层工具互不影响
  - 组件实例重建后从共享 Map 读取上次状态，避免流式期间 streamingTick 触发重渲染导致状态丢失
  - 上层容器（如 ContextToolGroup）折叠时通过 v-show 隐藏内部 ToolBlock，
    但 ToolBlock 自己的折叠状态保留在共享 Map 中，上层展开后恢复
-->
<script lang="ts">
// 模块级折叠状态：所有 ToolShell 实例共享，按 tool.id 索引
// 避免组件实例重建时丢失用户的折叠状态（流式期间 streamingTick 高频递增可能触发重渲染）
import { reactive } from 'vue'

const toolCollapseState = reactive(new Map<string, boolean>())
</script>

<script setup lang="ts">
import { computed, watch } from 'vue'
import { NIcon, NPopover, NTag } from 'naive-ui'
import {
  CheckmarkCircleOutline,
  CloseCircleOutline,
  HelpCircleOutline,
  TimeOutline,
  SyncCircleOutline,
  ChevronDownOutline
} from '@vicons/ionicons5'
import type { ToolPart } from '@renderer/types/part'
import './tool-common.css'

const props = withDefaults(defineProps<{
  /** 工具 Part（完整数据，用于读取状态/工具名） */
  tool: ToolPart
  /** 紧凑模式：无卡片边框/背景，折叠行风格，用于 subagent 内部 */
  compact?: boolean
  /** 副标题：显示在工具名旁的关键信息（如文件路径、命令、查询词） */
  subtitle?: string
  /** 退出码 badge（shell 工具用）：null 表示不显示 */
  exitBadge?: { text: string; isError: boolean } | null
  /** 是否有可展开详情（控制折叠箭头显示），默认 true */
  hasDetails?: boolean
  /** 默认展开状态；不传则 running 态展开、其他态折叠 */
  defaultExpanded?: boolean
}>(), {
  compact: false,
  subtitle: '',
  exitBadge: null,
  hasDetails: true,
  defaultExpanded: undefined
})

/** 工具状态元信息：图标 + 颜色 + 文字 */
const stateMeta = computed<{ icon: typeof CheckmarkCircleOutline; color: string; text: string }>(() => {
  switch (props.tool.state.status) {
    case 'pending':
      return { icon: TimeOutline, color: 'var(--text-quaternary)', text: '待执行' }
    case 'running':
      return { icon: SyncCircleOutline, color: 'var(--color-primary)', text: '执行中' }
    case 'asking':
      // asking 态：阻塞等待用户确认（权限询问/用户问题询问）
      return { icon: HelpCircleOutline, color: 'var(--color-warning, #f59e0b)', text: '待确认' }
    case 'completed':
      return { icon: CheckmarkCircleOutline, color: 'var(--color-success, #10b981)', text: '完成' }
    case 'error':
      return { icon: CloseCircleOutline, color: 'var(--color-error, #ef4444)', text: '失败' }
    default:
      // 防御性兜底：未知状态按失败处理，避免 stateMeta 访问 undefined 崩溃。
      // ponytail: 治本由后端 truncateRunningTools 保证不持久化 running 态，此处仅前端容错。
      return { icon: CloseCircleOutline, color: 'var(--color-error, #ef4444)', text: '未知' }
  }
})

/** 工具名首字母大写用于头像显示 */
const toolInitial = computed(() => {
  const name = props.tool.tool || 'Tool'
  return name.charAt(0).toUpperCase()
})

/**
 * 初始化折叠状态（仅首次无记录时）：running/asking 展开，其他折叠。
 *
 * 已记录则保留用户上次状态——组件实例重建后从共享 Map 读取，不重置。
 * 每个 tool.id 独立记录，同层工具互不影响。
 * asking 态展开以便用户看到工具入参（等待全局弹框确认），与 watch 中"asking 强制展开"语义一致。
 */
if (!toolCollapseState.has(props.tool.id)) {
  const status = props.tool.state.status
  toolCollapseState.set(
    props.tool.id,
    props.defaultExpanded ?? (status === 'running' || status === 'asking' || status === 'error' ? false : true)
  )
}

/** 整体折叠状态（读写共享 Map） */
const bodyCollapsed = computed<boolean>({
  get: () => toolCollapseState.get(props.tool.id)!,
  set: (v) => toolCollapseState.set(props.tool.id, v)
})

/**
 * 工具状态变化时的折叠控制：
 * - 进入 asking 态：强制展开（覆盖 running→非running 自动折叠，确保用户看到工具入参）
 * - running → 非 running（非 asking）：自动折叠（执行中默认展开，完成后收缩）
 *
 * asking 态被 resolve 后转回 running/completed/error 时不主动折叠，
 * 让用户手动控制（避免刚确认完就被折叠看不到结果）。
 */
watch(() => props.tool.state.status, (newStatus, oldStatus) => {
  // asking 态强制展开（覆盖 running→非running 自动折叠）
  if (newStatus === 'asking') {
    bodyCollapsed.value = false
    return
  }
  // error 态强制展开：保证后端返回的报错信息（s.error.message）可见，不被自动折叠隐藏
  if (newStatus === 'error') {
    bodyCollapsed.value = false
    return
  }
  // 原有逻辑：running → 非 running 自动折叠（asking/error 已在上面 return 跳过）
  if (oldStatus === 'running' && newStatus !== 'running') {
    bodyCollapsed.value = true
  }
})

/** tooltip 显示的工具输入信息（JSON 序列化，供 hover 查看） */
const inputText = computed(() => {
  if (!props.tool.input) return ''
  try {
    return JSON.stringify(props.tool.input, null, 2)
  } catch {
    return String(props.tool.input)
  }
})

function toggleBody(): void {
  // hasDetails=false 时禁止切换折叠：避免 header 视觉上可点（cursor:pointer）但 body 因
  // v-show 的 hasDetails=false 永远不显示，造成"点了没反应"的伪可点击 bug。
  if (!props.hasDetails) return
  bodyCollapsed.value = !bodyCollapsed.value
}
</script>

<template>
  <!-- ========== 紧凑模式（subagent 内部：无卡片，折叠行风格） ========== -->
  <div v-if="compact" class="tool-block tool-compact" :class="`status-${tool.state.status}`">
    <NPopover trigger="hover" placement="top" :delay="300" :disabled="!inputText" :show-arrow="true">
      <template #trigger>
        <div class="ts-compact-header" :class="{ 'is-disabled': !hasDetails }" @click="toggleBody">
          <NIcon v-if="hasDetails" :size="10" class="ts-compact-chevron" :class="{ 'is-collapsed': bodyCollapsed }">
            <ChevronDownOutline />
          </NIcon>
          <NIcon :size="12" :color="stateMeta.color" class="ts-compact-status-icon">
            <component :is="stateMeta.icon" />
          </NIcon>
          <span class="ts-compact-name">{{ tool.tool }}</span>
          <NTag v-if="tool.state.status === 'asking'" type="warning" size="tiny" :bordered="false" class="ask-badge">待确认</NTag>
          <span v-if="subtitle" class="ts-compact-subtitle">{{ subtitle }}</span>
          <span v-if="exitBadge" class="ts-compact-exit-badge" :class="{ 'is-error': exitBadge.isError }">
            {{ exitBadge.text }}
          </span>
          <span v-if="tool.state.status !== 'running'" class="ts-compact-status" :style="{ color: stateMeta.color }">
            {{ stateMeta.text }}
          </span>
        </div>
      </template>
      <pre class="ts-tooltip-input selectable">{{ inputText }}</pre>
    </NPopover>
    <div v-show="!bodyCollapsed && hasDetails" class="ts-compact-body">
      <!-- ponytail: 后期后端会推送工具执行过程到前端，届时替换为执行过程内容展示 -->
      <div v-if="tool.state.status === 'running'" class="ts-running">
        <span class="ts-running-dots">
          <span class="dot"></span>
          <span class="dot"></span>
          <span class="dot"></span>
        </span>
      </div>
      <slot />
    </div>
  </div>

  <!-- ========== 卡片模式（主对话顶层：卡片风格） ========== -->
  <div v-else class="tool-block tool-card" :class="`status-${tool.state.status}`">
    <NPopover trigger="hover" placement="top" :delay="300" :disabled="!inputText" :show-arrow="true">
      <template #trigger>
        <div class="ts-card-header" :class="{ 'is-disabled': !hasDetails }" @click="toggleBody">
          <NIcon v-if="hasDetails" :size="10" class="ts-card-chevron" :class="{ 'is-collapsed': bodyCollapsed }">
            <ChevronDownOutline />
          </NIcon>
          <div class="ts-card-avatar">{{ toolInitial }}</div>
          <span class="ts-card-name">{{ tool.tool }}</span>
          <NTag v-if="tool.state.status === 'asking'" type="warning" size="tiny" :bordered="false" class="ask-badge">待确认</NTag>
          <span v-if="subtitle" class="ts-card-subtitle">{{ subtitle }}</span>
          <span v-if="exitBadge" class="ts-card-exit-badge" :class="{ 'is-error': exitBadge.isError }">
            {{ exitBadge.text }}
          </span>
          <NIcon :size="14" :color="stateMeta.color" class="ts-card-status-icon">
            <component :is="stateMeta.icon" />
          </NIcon>
          <span class="ts-card-status-text" :style="{ color: stateMeta.color }">{{ stateMeta.text }}</span>
        </div>
      </template>
      <pre class="ts-tooltip-input selectable">{{ inputText }}</pre>
    </NPopover>
    <div v-show="!bodyCollapsed && hasDetails">
      <!-- ponytail: 后期后端会推送工具执行过程到前端，届时替换为执行过程内容展示 -->
      <div v-if="tool.state.status === 'running'" class="ts-running">
        <span class="ts-running-dots">
          <span class="dot"></span>
          <span class="dot"></span>
          <span class="dot"></span>
        </span>
      </div>
      <slot />
    </div>
  </div>
</template>

<style scoped>
/* ========== 公共动画 ========== */
.status-running .ts-compact-status-icon,
.status-running .ts-card-status-icon {
  animation: ts-spin 1.2s linear infinite;
}

@keyframes ts-spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

/* ========== running 态执行中动画（body 区占位） ========== */
.ts-running {
  display: flex;
  align-items: center;
  padding: var(--spacing-xs) var(--spacing-md);
}

.tool-compact .ts-running {
  padding: 1px 4px;
}

.ts-running-dots {
  display: flex;
  gap: 3px;
}

.ts-running-dots .dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--text-tertiary);
  animation: ts-dot 1.4s infinite;
}

.ts-running-dots .dot:nth-child(2) { animation-delay: 0.2s; }
.ts-running-dots .dot:nth-child(3) { animation-delay: 0.4s; }

@keyframes ts-dot {
  0%, 60%, 100% { transform: translateY(0); opacity: 0.4; }
  30% { transform: translateY(-3px); opacity: 1; }
}

/* ========== tooltip 输入信息样式 ========== */
.ts-tooltip-input {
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

/* ========== 紧凑模式 header ========== */
.tool-compact {
  font-size: var(--font-size-xs);
  line-height: 1.4;
  margin: 1px 0;
}

.ts-compact-header {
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

.ts-compact-header:hover {
  background: var(--bg-hover);
}

/* hasDetails=false 时禁用指针与 hover，避免伪可点击 */
.ts-compact-header.is-disabled {
  cursor: default;
}

.ts-compact-header.is-disabled:hover {
  background: transparent;
}

.ts-compact-chevron {
  color: var(--text-quaternary);
  transition: transform 0.15s ease;
  flex-shrink: 0;
}

.ts-compact-chevron.is-collapsed {
  transform: rotate(-90deg);
}

.ts-compact-status-icon {
  flex-shrink: 0;
}

.ts-compact-name {
  font-weight: 500;
  color: var(--text-secondary);
  flex-shrink: 0;
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  font-size: var(--font-size-xs);
}

.ts-compact-status {
  font-size: 11px;
  font-weight: 500;
  flex-shrink: 0;
}

.ts-compact-exit-badge {
  font-size: 10px;
  padding: 1px 5px;
  border-radius: var(--radius-full);
  background: var(--bg-hover);
  color: var(--text-tertiary);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  flex-shrink: 0;
}

.ts-compact-exit-badge.is-error {
  background: var(--color-error-bg, rgba(239, 68, 68, 0.1));
  color: var(--color-error, #ef4444);
}

.ts-compact-body {
  margin-left: 8px;
  padding-left: 10px;
  border-left: 1.5px solid var(--border-color);
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin-top: 1px;
}

.ts-compact-subtitle {
  color: var(--text-tertiary);
  font-size: 11px;
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ========== 卡片模式 header ========== */
.tool-card {
  margin: var(--spacing-sm) 0;
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
  background: var(--bg-secondary, var(--bg-hover));
  overflow: hidden;
}

.ts-card-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  padding: var(--spacing-sm) var(--spacing-md);
  background: var(--bg-hover);
  font-size: var(--font-size-sm);
  cursor: pointer;
  user-select: none;
}

/* hasDetails=false 时禁用指针，避免伪可点击（card 模式 header 无 hover 变化，仅改 cursor） */
.ts-card-header.is-disabled {
  cursor: default;
}

.ts-card-chevron {
  color: var(--text-quaternary);
  transition: transform 0.15s ease;
  flex-shrink: 0;
}

.ts-card-chevron.is-collapsed {
  transform: rotate(-90deg);
}

.ts-card-avatar {
  width: 18px;
  height: 18px;
  border-radius: 4px;
  background: var(--color-primary-bg);
  color: var(--color-primary);
  font-size: 10px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.ts-card-name {
  font-weight: 600;
  color: var(--text-primary);
  flex-shrink: 0;
}

.ts-card-subtitle {
  color: var(--text-tertiary);
  font-size: var(--font-size-xs);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ts-card-exit-badge {
  font-size: 10px;
  padding: 1px 6px;
  border-radius: var(--radius-full);
  background: var(--bg-hover);
  color: var(--text-tertiary);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  font-weight: 500;
  flex-shrink: 0;
}

.ts-card-exit-badge.is-error {
  background: var(--color-error-bg, rgba(239, 68, 68, 0.1));
  color: var(--color-error, #ef4444);
}

.ts-card-status-icon {
  flex-shrink: 0;
}

.ts-card-status-text {
  font-size: var(--font-size-xs);
  font-weight: 500;
  flex-shrink: 0;
}

/* ========== asking 态"待确认"标签 ========== */
.ask-badge {
  margin-left: 4px;
  flex-shrink: 0;
}
</style>
