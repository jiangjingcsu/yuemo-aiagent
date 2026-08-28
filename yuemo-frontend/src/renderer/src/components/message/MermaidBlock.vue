<!--
  Mermaid 图表渲染组件：动态 import mermaid，将 ```mermaid 代码块渲染为 SVG。
  按需加载，不打进主 bundle。CLAUDE.md 规范：Mermaid 图禁用背景色。
  流式容错：debounce 300ms 避免代码不完整时频繁渲染失败。
  语法容错：预处理 LLM 常见输出问题（节点标签特殊字符未加引号、style fill 违规）。

  UI 结构（对齐 CodeBlock 风格）：
  - 固定顶部 header bar：左侧「图表/代码」tab 切换，右侧操作按钮
  - 图表视图：pan-zoom 交互（滚轮缩放以鼠标为锚点/拖拽平移/双击重置）
  - 代码视图：等宽字体显示 mermaid 源码，可选中/复制
  - 右侧按钮：去除节点背景色 / 放大 / 缩小 / 分隔符 / 复制 / 全屏
  - 真全屏：position:fixed inset:0 z-index:9999 覆盖整个视口，复用同套 header + pan-zoom
  - 去除节点背景色：CSS :deep() 覆盖 node 形状 fill 为 transparent，不重新渲染 SVG
  - ESC 键可退出全屏；全屏打开时禁止 body 滚动穿透

  逻辑流程：
  flowchart LR
    A[props.code 变化] --> B[debouncedRender 300ms]
    B --> C[renderMermaid 动态 import mermaid]
    C --> D{渲染成功?}
    D -- 是 --> E[svgString = svg]
    D -- 否 --> F[error = message]
    E --> G[内联/全屏 viewport 渲染 SVG]
    G --> H[用户交互: wheel/mousedown/dblclick/按钮]
    H --> I[zoomAt / reset / 拖拽 / 复制 / 全屏切换]
-->
<script setup lang="ts">
import { ref, onMounted, onUnmounted, watch, type Ref } from 'vue'
import { NButton, NIcon, NTooltip } from 'naive-ui'
import {
  AddOutline,
  RemoveOutline,
  ExpandOutline,
  ContractOutline,
  ColorFillOutline,
  ColorFill,
  CopyOutline,
  CheckmarkOutline
} from '@vicons/ionicons5'
import { useCopy } from '@renderer/composables/useCopy'

const props = defineProps<{
  code: string
}>()

/** Mermaid 渲染出的 SVG 字符串，内联与全屏共用同一份 */
const svgString = ref<string>('')
const error = ref<string>('')
const showSource = ref(false)

/** 是否去除节点背景色（默认 false，临时查看偏好，不持久化） */
const noFill = ref(false)

/** 当前视图：chart（渲染的 SVG）或 code（源码） */
const activeView = ref<'chart' | 'code'>('chart')
/** 是否已复制（由 useCopy 统一管理） */
const { copiedKey, copy } = useCopy()

/** 切换去除/恢复背景色 */
function toggleNoFill(): void {
  noFill.value = !noFill.value
}

/** Mermaid 渲染 ID 计数器，确保同一页面多个图表 ID 唯一 */
let renderId = 0

/** debounce 定时器引用 */
let debounceTimer: ReturnType<typeof setTimeout> | null = null

/* ===================== Pan-Zoom 状态与逻辑 ===================== */

/** 缩放范围与因子 */
const MIN_SCALE = 0.2
const MAX_SCALE = 5
const ZOOM_FACTOR = 1.2

/** Pan-Zoom 状态：内联与全屏各持有一个独立实例 */
interface PanZoomState {
  scale: Ref<number>
  tx: Ref<number>
  ty: Ref<number>
  isDragging: Ref<boolean>
  dragStartX: number
  dragStartY: number
  dragStartTx: number
  dragStartTy: number
}

/** 创建一个独立的 Pan-Zoom 状态实例 */
function createPanZoomState(): PanZoomState {
  return {
    scale: ref(1),
    tx: ref(0),
    ty: ref(0),
    isDragging: ref(false),
    dragStartX: 0,
    dragStartY: 0,
    dragStartTx: 0,
    dragStartTy: 0
  }
}

/** 内联模式状态 */
const inlineState = createPanZoomState()
/** 全屏模式状态（与内联相互独立） */
const fsState = createPanZoomState()
/**
 * 当前正在拖拽的 state 引用，用于全局 mousemove/mouseup 监听。
 * ponytail: 用普通变量而非 ref——仅 JS 内部使用，不需要响应式触发重渲染。
 */
let activeDragState: PanZoomState | null = null

/** 全屏开关 */
const fullscreen = ref(false)

/** 内联 viewport 与全屏 viewport 的 DOM 引用 */
const inlineViewport = ref<HTMLElement>()
const fsViewport = ref<HTMLElement>()

/**
 * 计算 transform 内联样式。
 * 拖拽时关闭 transition 保证跟手；非拖拽时给极短 transition 让滚轮缩放平滑。
 */
function transformStyle(state: PanZoomState): { transform: string; transition: string } {
  return {
    transform: `translate(${state.tx.value}px, ${state.ty.value}px) scale(${state.scale.value})`,
    transition: state.isDragging.value ? 'none' : 'transform 0.05s linear'
  }
}

/**
 * 以 viewport 内坐标 (ax, ay) 为锚点缩放。
 * 数学：保持锚点在 transform-layer 中的位置缩放前后视觉不动。
 * newTx = ax - (ax - tx) * realK，其中 realK = newScale / scale。
 * ponytail: 不做平移边界限制——放大后图可能移出 viewport，用户用「重置」或双击恢复。
 */
function zoomAt(state: PanZoomState, ax: number, ay: number, factor: number): void {
  const newScale = Math.min(MAX_SCALE, Math.max(MIN_SCALE, state.scale.value * factor))
  if (newScale === state.scale.value) return  // 超出范围忽略
  const realK = newScale / state.scale.value
  state.tx.value = ax - (ax - state.tx.value) * realK
  state.ty.value = ay - (ay - state.ty.value) * realK
  state.scale.value = newScale
}

/** 重置缩放与平移到初始状态 */
function reset(state: PanZoomState): void {
  state.scale.value = 1
  state.tx.value = 0
  state.ty.value = 0
}

/**
 * 滚轮事件：以鼠标位置为锚点缩放。
 * 注意：e.offsetX/Y 在子元素上时相对子元素而非 viewport，故用 getBoundingClientRect 重新计算。
 */
function onWheel(e: WheelEvent, state: PanZoomState): void {
  const viewport = e.currentTarget as HTMLElement
  if (!viewport) return
  const rect = viewport.getBoundingClientRect()
  const ax = e.clientX - rect.left
  const ay = e.clientY - rect.top
  const factor = e.deltaY > 0 ? 1 / ZOOM_FACTOR : ZOOM_FACTOR
  zoomAt(state, ax, ay, factor)
}

/** 鼠标按下：开始拖拽。仅左键触发。 */
function onMouseDown(e: MouseEvent, state: PanZoomState): void {
  if (e.button !== 0) return
  state.isDragging.value = true
  activeDragState = state
  state.dragStartX = e.clientX
  state.dragStartY = e.clientY
  state.dragStartTx = state.tx.value
  state.dragStartTy = state.ty.value
}

/** 全局 mousemove：拖拽中更新 translate（document 监听保证移出 viewport 仍跟手） */
function onGlobalMouseMove(e: MouseEvent): void {
  const state = activeDragState
  if (!state) return
  state.tx.value = state.dragStartTx + (e.clientX - state.dragStartX)
  state.ty.value = state.dragStartTy + (e.clientY - state.dragStartY)
}

/** 全局 mouseup：结束拖拽 */
function onGlobalMouseUp(): void {
  if (!activeDragState) return
  activeDragState.isDragging.value = false
  activeDragState = null
}

/** 工具栏按钮：以 viewport 中心为锚点缩放 */
function zoomAtCenter(
  state: PanZoomState,
  viewport: HTMLElement | undefined,
  factor: number
): void {
  if (!viewport) return
  const rect = viewport.getBoundingClientRect()
  zoomAt(state, rect.width / 2, rect.height / 2, factor)
}

/** 复制 mermaid 源码到剪贴板 */
async function handleCopy(): Promise<void> {
  const ok = await copy('code', props.code)
  if (!ok) console.error('复制失败')
}

/** 打开全屏 */
function openFullscreen(): void {
  fullscreen.value = true
}

/** 关闭全屏 */
function closeFullscreen(): void {
  fullscreen.value = false
}

/** ESC 关闭全屏 */
function onFullscreenEsc(e: KeyboardEvent): void {
  if (e.key === 'Escape') fullscreen.value = false
}

/* ===================== Mermaid 渲染（原逻辑保留） ===================== */

/**
 * 预处理 Mermaid 代码，修复 LLM 常见输出问题：
 * 1. [] 和 {} 节点标签含 () @ = " {} 等特殊字符时自动加引号，内部 " 转义为 &quot;
 * 2. 移除 style/classDef 中的 fill 属性（CLAUDE.md 规范：禁用背景色）
 * ponytail: 正则预处理有天花板——无法处理嵌套引号等极端情况，但覆盖 LLM 常见输出模式。
 */
function preprocessMermaid(code: string): string {
  // 1. 方括号节点标签 [content] → ["content"]，当 content 含特殊字符且未加引号
  let result = code.replace(
    /\[([^\]\n]+)\]/g,
    (match, content: string) => {
      if (content.startsWith('"')) return match
      if (/[()@="{}]/.test(content)) {
        return `["${content.replace(/"/g, '&quot;')}"]`
      }
      return match
    }
  )

  // 2. 菱形节点标签 {content} → {"content"}，当 content 含特殊字符且未加引号
  result = result.replace(
    /\{([^\}\n]+)\}/g,
    (match, content: string) => {
      if (content.startsWith('"')) return match
      if (/[()@="{}]/.test(content)) {
        return `{"${content.replace(/"/g, '&quot;')}"}`
      }
      return match
    }
  )

  // 3. 移除 style 和 classDef 行中的 fill 属性（CLAUDE.md：禁用背景色）
  result = result.replace(
    /^(style\s+.*|classDef\s+.*)$/gm,
    (line) => line
      .replace(/fill:[^,;\s]+,?\s*/g, '')
      .replace(/,\s*$/, '')
      .replace(/,\s*,/g, ',')
      .replace(/\s+$/, '')
  )

  return result
}

/** 动态加载 mermaid 并渲染 SVG */
async function renderMermaid(): Promise<void> {
  if (!props.code.trim()) return
  try {
    const mermaid = (await import('mermaid')).default
    mermaid.initialize({
      startOnLoad: false,
      theme: 'dark'
    })
    const processed = preprocessMermaid(props.code)
    const id = `mermaid-svg-${++renderId}`
    const { svg } = await mermaid.render(id, processed)
    svgString.value = svg
    error.value = ''
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  }
}

/** debounce 渲染：流式输出时代码不完整，延迟 300ms 避免频繁解析失败 */
function debouncedRender(): void {
  if (debounceTimer) clearTimeout(debounceTimer)
  debounceTimer = setTimeout(renderMermaid, 300)
}

onMounted(() => {
  renderMermaid()
  document.addEventListener('mousemove', onGlobalMouseMove)
  document.addEventListener('mouseup', onGlobalMouseUp)
})
watch(() => props.code, debouncedRender)
/** 渲染失败时关闭全屏，避免全屏内残留旧 SVG */
watch(error, (val) => {
  if (val) fullscreen.value = false
})
watch(fullscreen, (val) => {
  if (val) {
    reset(fsState)
    document.addEventListener('keydown', onFullscreenEsc)
    document.body.style.overflow = 'hidden'
  } else {
    document.removeEventListener('keydown', onFullscreenEsc)
    document.body.style.overflow = ''
  }
})
onUnmounted(() => {
  if (debounceTimer) clearTimeout(debounceTimer)
  document.removeEventListener('mousemove', onGlobalMouseMove)
  document.removeEventListener('mouseup', onGlobalMouseUp)
  document.removeEventListener('keydown', onFullscreenEsc)
  document.body.style.overflow = ''
})
</script>

<template>
  <div class="mermaid-block">
    <template v-if="!error">
      <!-- 内联视图 -->
      <div class="mermaid-header">
        <div class="mermaid-view-tabs">
          <button
            class="mermaid-view-tab"
            :class="{ 'mermaid-view-tab--active': activeView === 'chart' }"
            @click="activeView = 'chart'"
          >图表</button>
          <button
            class="mermaid-view-tab"
            :class="{ 'mermaid-view-tab--active': activeView === 'code' }"
            @click="activeView = 'code'"
          >代码</button>
        </div>
        <div class="mermaid-toolbar-actions">
          <!-- 去除背景色 toggle -->
          <NTooltip>
            <template #trigger>
              <NButton text size="tiny" :type="noFill ? 'primary' : 'default'" @click="toggleNoFill">
                <template #icon><NIcon><ColorFill v-if="noFill" /><ColorFillOutline v-else /></NIcon></template>
              </NButton>
            </template>
            {{ noFill ? '恢复节点背景色' : '去除节点背景色' }}
          </NTooltip>
          <!-- 放大 -->
          <NTooltip>
            <template #trigger>
              <NButton text size="tiny" @click="zoomAtCenter(inlineState, inlineViewport, ZOOM_FACTOR)">
                <template #icon><NIcon><AddOutline /></NIcon></template>
              </NButton>
            </template>
            放大
          </NTooltip>
          <!-- 缩小 -->
          <NTooltip>
            <template #trigger>
              <NButton text size="tiny" @click="zoomAtCenter(inlineState, inlineViewport, 1 / ZOOM_FACTOR)">
                <template #icon><NIcon><RemoveOutline /></NIcon></template>
              </NButton>
            </template>
            缩小
          </NTooltip>
          <!-- 分隔符 -->
          <span class="mermaid-toolbar-divider"></span>
          <!-- 复制 -->
          <NTooltip>
            <template #trigger>
              <NButton text size="tiny" class="copy-btn" @click="handleCopy">
                <template #icon><NIcon><CheckmarkOutline v-if="copiedKey !== null" /><CopyOutline v-else /></NIcon></template>
                {{ copiedKey !== null ? '已复制' : '复制' }}
              </NButton>
            </template>
            {{ copiedKey !== null ? '已复制到剪贴板' : '复制 mermaid 源码' }}
          </NTooltip>
          <!-- 全屏 -->
          <NTooltip>
            <template #trigger>
              <NButton text size="tiny" @click="openFullscreen">
                <template #icon><NIcon><ExpandOutline /></NIcon></template>
              </NButton>
            </template>
            全屏查看
          </NTooltip>
        </div>
      </div>
      <div class="mermaid-body">
        <div v-show="activeView === 'chart'" class="mermaid-chart-view">
          <div
            ref="inlineViewport"
            class="mermaid-viewport"
            :class="{ 'is-dragging': inlineState.isDragging.value }"
            @wheel.prevent="onWheel($event, inlineState)"
            @mousedown="onMouseDown($event, inlineState)"
            @dblclick="reset(inlineState)"
          >
            <div class="mermaid-transform" :style="transformStyle(inlineState)">
              <div class="mermaid-svg" :class="{ 'mermaid-svg--no-fill': noFill }" v-html="svgString" />
            </div>
          </div>
        </div>
        <pre v-show="activeView === 'code'" class="mermaid-code-view"><code>{{ code }}</code></pre>
      </div>
    </template>

    <!-- 渲染失败兜底（保留原有逻辑，不显示 header） -->
    <template v-else>
      <div class="mermaid-error">
        <span>Mermaid 渲染失败: {{ error }}</span>
        <button class="toggle-source" @click="showSource = !showSource">
          {{ showSource ? '隐藏源码' : '查看源码' }}
        </button>
      </div>
      <pre v-if="showSource" class="mermaid-source"><code>{{ code }}</code></pre>
    </template>

    <!-- 真全屏层（fixed 覆盖视口，不是 NModal） -->
    <div v-show="fullscreen" class="mermaid-fullscreen">
      <div class="mermaid-header">
        <div class="mermaid-view-tabs">
          <button
            class="mermaid-view-tab"
            :class="{ 'mermaid-view-tab--active': activeView === 'chart' }"
            @click="activeView = 'chart'"
          >图表</button>
          <button
            class="mermaid-view-tab"
            :class="{ 'mermaid-view-tab--active': activeView === 'code' }"
            @click="activeView = 'code'"
          >代码</button>
        </div>
        <div class="mermaid-toolbar-actions">
          <NTooltip>
            <template #trigger>
              <NButton text size="tiny" :type="noFill ? 'primary' : 'default'" @click="toggleNoFill">
                <template #icon><NIcon><ColorFill v-if="noFill" /><ColorFillOutline v-else /></NIcon></template>
              </NButton>
            </template>
            {{ noFill ? '恢复节点背景色' : '去除节点背景色' }}
          </NTooltip>
          <NTooltip>
            <template #trigger>
              <NButton text size="tiny" @click="zoomAtCenter(fsState, fsViewport, ZOOM_FACTOR)">
                <template #icon><NIcon><AddOutline /></NIcon></template>
              </NButton>
            </template>
            放大
          </NTooltip>
          <NTooltip>
            <template #trigger>
              <NButton text size="tiny" @click="zoomAtCenter(fsState, fsViewport, 1 / ZOOM_FACTOR)">
                <template #icon><NIcon><RemoveOutline /></NIcon></template>
              </NButton>
            </template>
            缩小
          </NTooltip>
          <span class="mermaid-toolbar-divider"></span>
          <NTooltip>
            <template #trigger>
              <NButton text size="tiny" class="copy-btn" @click="handleCopy">
                <template #icon><NIcon><CheckmarkOutline v-if="copiedKey !== null" /><CopyOutline v-else /></NIcon></template>
                {{ copiedKey !== null ? '已复制' : '复制' }}
              </NButton>
            </template>
            {{ copiedKey !== null ? '已复制到剪贴板' : '复制 mermaid 源码' }}
          </NTooltip>
          <NTooltip>
            <template #trigger>
              <NButton text size="tiny" @click="closeFullscreen">
                <template #icon><NIcon><ContractOutline /></NIcon></template>
              </NButton>
            </template>
            退出全屏
          </NTooltip>
        </div>
      </div>
      <div class="mermaid-body">
        <div v-show="activeView === 'chart'" class="mermaid-chart-view">
          <div
            ref="fsViewport"
            class="mermaid-viewport"
            :class="{ 'is-dragging': fsState.isDragging.value }"
            @wheel.prevent="onWheel($event, fsState)"
            @mousedown="onMouseDown($event, fsState)"
            @dblclick="reset(fsState)"
          >
            <div class="mermaid-transform" :style="transformStyle(fsState)">
              <div class="mermaid-svg" :class="{ 'mermaid-svg--no-fill': noFill }" v-html="svgString" />
            </div>
          </div>
        </div>
        <pre v-show="activeView === 'code'" class="mermaid-code-view"><code>{{ code }}</code></pre>
      </div>
    </div>
  </div>
</template>

<style scoped>
.mermaid-block {
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
  overflow: hidden;
  background-color: #1a1a1a;
  margin: 0 0 var(--spacing-md);
}

.mermaid-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--spacing-xs) var(--spacing-md);
  background-color: #252525;
  border-bottom: 1px solid var(--border-color);
  font-size: var(--font-size-sm);
}

.mermaid-view-tabs {
  display: flex;
  gap: 2px;
}

.mermaid-view-tab {
  padding: 2px 10px;
  border-radius: var(--radius-sm);
  color: var(--text-tertiary);
  cursor: pointer;
  background: transparent;
  border: none;
  font-size: var(--font-size-sm);
  font-family: inherit;
  transition: color 0.15s, background 0.15s;
}

.mermaid-view-tab:hover {
  color: var(--text-secondary);
}

.mermaid-view-tab--active {
  color: var(--text-primary);
  background: rgba(255, 255, 255, 0.08);
}

.mermaid-toolbar-actions {
  display: flex;
  align-items: center;
  gap: 2px;
}

.mermaid-toolbar-divider {
  width: 1px;
  height: 16px;
  background: var(--border-color);
  margin: 0 var(--spacing-xs);
}

.mermaid-body {
  position: relative;
}

.mermaid-viewport {
  position: relative;
  overflow: hidden;
  max-height: 600px;
  cursor: grab;
  min-height: 100px;
}

.mermaid-viewport.is-dragging {
  cursor: grabbing;
  user-select: none;
}

.mermaid-transform {
  transform-origin: 0 0;
}

.mermaid-svg :deep(svg) {
  background: transparent !important;
  max-width: 100%;
  display: block;
}

.mermaid-svg--no-fill :deep(rect),
.mermaid-svg--no-fill :deep(polygon),
.mermaid-svg--no-fill :deep(circle),
.mermaid-svg--no-fill :deep(ellipse) {
  fill: transparent !important;
  fill-opacity: 0 !important;
}

.mermaid-code-view {
  margin: 0;
  padding: var(--spacing-md);
  overflow-x: auto;
  font-family: 'JetBrains Mono', 'Consolas', monospace;
  font-size: var(--font-size-sm);
  line-height: 1.6;
  color: #e6e6e6;
  background: #1a1a1a;
  user-select: text;
}

/* 真全屏层：fixed 覆盖整个视口 */
.mermaid-fullscreen {
  position: fixed;
  inset: 0;
  z-index: 9999;
  background: #1a1a1a;
  display: flex;
  flex-direction: column;
}

.mermaid-fullscreen .mermaid-viewport {
  max-height: none;
  height: calc(100vh - 37px);
}

/* 工具栏按钮样式（对齐 CodeBlock .copy-btn） */
.mermaid-toolbar-actions :deep(.n-button) {
  color: var(--text-secondary);
}

.mermaid-toolbar-actions :deep(.n-button:hover) {
  color: var(--color-primary);
}

/* 错误兜底样式保留 */
.mermaid-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--spacing-sm);
  padding: var(--spacing-sm) var(--spacing-md);
  color: var(--color-error, #e88080);
  font-size: 0.9em;
  background-color: rgba(232, 128, 128, 0.08);
}

.toggle-source {
  flex-shrink: 0;
  padding: 2px 8px;
  border: 1px solid var(--border-color);
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-secondary);
  font-size: 0.85em;
  cursor: pointer;
}

.toggle-source:hover {
  color: var(--color-primary);
  border-color: var(--color-primary);
}

.mermaid-source {
  margin: 0;
  padding: var(--spacing-sm) var(--spacing-md);
  background-color: #1a1a1a;
  overflow-x: auto;
  font-family: 'JetBrains Mono', 'Consolas', monospace;
  font-size: var(--font-size-sm);
  line-height: 1.6;
  color: #e6e6e6;
}
</style>
