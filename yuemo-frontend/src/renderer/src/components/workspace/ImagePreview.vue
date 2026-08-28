<!--
  图片查看器组件：在 FilePreview 中展示图片，提供看图软件级别的交互。

  核心能力：
  - 三种显示模式：适应窗口(fit，默认) / 原始比例(1:1) / 适合宽度(fit-width)
  - 滚轮缩放（以鼠标指针为锚点）+ 双击在「适应窗口 ↔ 原始比例」间切换
  - 鼠标拖动平移（图片超出视口时可平移，未超出则自动回中吸附）
  - 同目录相邻图片序列浏览（上一张 / 下一张），IPC 复用 file:list-images
  - 显式工具栏按钮 + 快捷键（←/→ 切图，= 放大，- 缩小，0 原始比例）

  样式约定：图片用 transform(translate + scale) 表达缩放与平移，不依赖 object-fit，
  使缩放/平移连续且流畅。滚动缩放超出视口后由 clampOffset 做边界吸附。
-->
<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount, shallowRef, computed } from 'vue'
import { NIcon } from 'naive-ui'
import {
  AddOutline,
  RemoveOutline,
  ChevronBackOutline,
  ChevronForwardOutline
} from '@vicons/ionicons5'

const props = defineProps<{
  /** 当前文件绝对路径（父级 FilePreview 打开的文件） */
  filePath: string
  /** 父级已读好的首张图片 data URL，避免对首图重复走 IPC 读取 */
  initialContent: string
}>()

/** 显示模式 */
type DisplayMode = 'actual' | 'fit' | 'fit-width'

// ============ 智能拖拽 / 缩放状态 ============

/** 当前显示模式（默认适应窗口，打开即可看到全图；1:1/宽度 由用户手动切换） */
const mode = ref<DisplayMode>('fit')
/** 相对原始尺寸的缩放倍率 */
const zoom = ref(1)
/** 平移偏移（px，transform translate） */
const tx = ref(0)
const ty = ref(0)

/** 图片原始尺寸（img.onload 获取） */
const naturalWidth = ref(0)
const naturalHeight = ref(0)

/** 查看舞台 DOM 引用（用于取实际可视尺寸与坐标锚点） */
const stageEl = shallowRef<HTMLDivElement | null>(null)
/** 查看舞台可视尺寸（响应式，供 canPanX/canPanY 与布局计算使用） */
const stageWidth = ref(0)
const stageHeight = ref(0)
/** 图片元素引用（img @load 时读取自然尺寸） */
const canvasImg = shallowRef<HTMLImageElement | null>(null)

// ============ 同目录相邻图片序列 ============

/** 同目录图片文件绝对路径序列（按名称字母序，与文件树一致） */
const imageList = ref<string[]>([])
/** 当前浏览的图片路径（切图后可能与 props.filePath 不同，供交互改索引但不改父级 tab） */
const currentPath = ref(props.filePath)
/** 当前图片在 imageList 中的下标，-1 表示不在列表中（单图） */
const currentIndex = ref(-1)
/** 当前展示的图片 data URL */
const content = ref(props.initialContent)
/** 当前加载中（切图瞬间避免旧图闪现） */
const loading = ref(false)
/** 解析失败（损坏/加载失败） */
const loadError = ref(false)

/** 取路径的 basename（展示文件名用） */
function baseName(path: string): string {
  const idx = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'))
  return idx >= 0 ? path.slice(idx + 1) : path
}

/** 取路径所在目录 */
function dirOf(path: string): string {
  const idx = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'))
  return idx >= 0 ? path.slice(0, idx) : ''
}

/** 当前缩放百分比文本（如 125%） */
const zoomPercent = computed(() => `${Math.round(zoom.value * 100)}%`)

/** 是否可平移（图片任一边超出视口才可拖，避免空拖） */
const canPanX = computed(() => naturalWidth.value * zoom.value > stageWidth.value)
const canPanY = computed(() => naturalHeight.value * zoom.value > stageHeight.value)

/** 下标是否唯一（单图时不显示上一张/下一张） */
const hasSequence = computed(() => imageList.value.length > 1)

// ============ 布局计算 ============

/** 按当前模式重算 zoom 并居中（模式切换 / 图片加载完成后调用，覆盖用户手动状态） */
function applyLayout(m: DisplayMode): void {
  const sw = stageWidth.value
  const sh = stageHeight.value
  if (sw <= 0 || sh <= 0 || !naturalWidth.value || !naturalHeight.value) return
  let z = 1
  if (m === 'fit') {
    z = Math.min(sw / naturalWidth.value, sh / naturalHeight.value)
  } else if (m === 'fit-width') {
    z = sw / naturalWidth.value
  }
  zoom.value = z
  // 居中
  tx.value = (sw - naturalWidth.value * z) / 2
  ty.value = (sh - naturalHeight.value * z) / 2
  clampOffset()
}

/** 边界吸附：内容比视口大的轴允许平移（限定在视口内），比视口小的轴强制居中 */
function clampOffset(): void {
  const sw = stageWidth.value
  const sh = stageHeight.value
  const cw = naturalWidth.value * zoom.value
  const ch = naturalHeight.value * zoom.value
  if (cw <= sw) {
    tx.value = (sw - cw) / 2
  } else {
    // 限制平移范围，保证图片任意一边不超出视口边界
    tx.value = Math.min(0, Math.max(sw - cw, tx.value))
  }
  if (ch <= sh) {
    ty.value = (sh - ch) / 2
  } else {
    ty.value = Math.min(0, Math.max(sh - ch, ty.value))
  }
}

// ============ 交互：滚轮缩放（指针锚点） ============

/** 缩放倍率上下限（原始尺寸 1/4 ～ 8 倍，够用且避免图片没影） */
const MIN_ZOOM = 0.25
const MAX_ZOOM = 8

function zoomAt(anchorX: number, anchorY: number, factor: number): void {
  const next = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, zoom.value * factor))
  if (next === zoom.value) return
  const ratio = next / zoom.value
  // 锚点保持不动：newT = anchor - (anchor - oldT) * ratio
  tx.value = anchorX - (anchorX - tx.value) * ratio
  ty.value = anchorY - (anchorY - ty.value) * ratio
  zoom.value = next
  clampOffset()
}

/** 缩放按钮加减 */
function zoomIn(): void {
  zoomAt(stageWidth.value / 2, stageHeight.value / 2, 1.2)
}
function zoomOut(): void {
  zoomAt(stageWidth.value / 2, stageHeight.value / 2, 1 / 1.2)
}

function onWheel(e: WheelEvent): void {
  e.preventDefault()
  const rect = stageEl.value?.getBoundingClientRect()
  if (!rect) return
  const anchorX = e.clientX - rect.left
  const anchorY = e.clientY - rect.top
  zoomAt(anchorX, anchorY, e.deltaY < 0 ? 1.15 : 1 / 1.15)
}

// ============ 交互：拖动平移 ============

let dragging = false
let dragStartX = 0
let dragStartY = 0
let dragStartTx = 0
let dragStartTy = 0

function onPointerDown(e: PointerEvent): void {
  if (e.button !== 0) return
  if (!canPanX.value && !canPanY.value) return // 无需平移时忽略，避免干扰后续拖选
  dragging = true
  dragStartX = e.clientX
  dragStartY = e.clientY
  dragStartTx = tx.value
  dragStartTy = ty.value
  stageEl.value?.setPointerCapture(e.pointerId)
}

function onPointerMove(e: PointerEvent): void {
  if (!dragging) return
  tx.value = dragStartTx + (e.clientX - dragStartX)
  ty.value = dragStartTy + (e.clientY - dragStartY)
  clampOffset()
}

function onPointerUp(e: PointerEvent): void {
  if (!dragging) return
  dragging = false
  stageEl.value?.releasePointerCapture(e.pointerId)
}

// ============ 交互：双击 / 快捷键 ============

/** 双击在「适应窗口 ↔ 原始比例」间切换 */
function onDblClick(): void {
  mode.value = mode.value === 'fit' ? 'actual' : 'fit'
  applyLayout(mode.value)
}

function onKeydown(e: KeyboardEvent): void {
  const key = e.key
  if (key === 'ArrowLeft') {
    e.preventDefault()
    go(-1)
  } else if (key === 'ArrowRight') {
    e.preventDefault()
    go(1)
  } else if (key === '+' || key === '=') {
    e.preventDefault()
    zoomIn()
  } else if (key === '-' || key === '_') {
    e.preventDefault()
    zoomOut()
  } else if (key === '0') {
    e.preventDefault()
    setMode('actual')
  } else if (key === '1') {
    e.preventDefault()
    setMode('fit')
  }
}

// ============ 显示模式切换（工具栏按钮） ============

function setMode(m: DisplayMode): void {
  mode.value = m
  applyLayout(m)
}

// ============ 同目录序列导航 ============

/** 初始化：列出同目录图片并定位当前文件下标 */
async function initImages(): Promise<void> {
  const dir = dirOf(props.filePath)
  if (!dir) {
    imageList.value = []
    currentIndex.value = -1
    return
  }
  const list = await window.electronAPI.listImages(dir)
  imageList.value = list
  const idx = list.indexOf(props.filePath)
  currentIndex.value = idx
}

/** 切换到相邻图片 */
async function go(step: number): Promise<void> {
  const list = imageList.value
  if (list.length < 2) return
  const cur = currentIndex.value
  const nextIdx = ((cur < 0 ? 0 : cur) + step + list.length) % list.length
  const next = list[nextIdx]
  if (next === currentPath.value) return
  loading.value = true
  loadError.value = false
  try {
    let dataUrl = next === props.filePath ? props.initialContent : null
    if (!dataUrl) {
      const res = await window.electronAPI.readFileContent(next)
      dataUrl = res?.isImage ? res.content : null
    }
    if (!dataUrl) {
      loadError.value = true
      return
    }
    content.value = dataUrl
    currentPath.value = next
    currentIndex.value = nextIdx
    // 保留当前显示模式（适应/1:1/宽度），不因切图而变；清空自然尺寸触发 onload 后
    // 由 handleImgLoaded 按当前模式 applyLayout 重新计算缩放并居中
    naturalWidth.value = 0
    naturalHeight.value = 0
  } finally {
    loading.value = false
  }
}

// ============ 图片加载完成回调 ============

/** 图片加载完成：读取自然尺寸后按当前模式居中 */
function handleImgLoaded(): void {
  const img = canvasImg.value
  if (!img) return
  naturalWidth.value = img.naturalWidth
  naturalHeight.value = img.naturalHeight
  applyLayout(mode.value)
}

function onImgError(): void {
  loadError.value = true
}

/** 取 stage 可视尺寸并触发一次布局 */
function measureStage(): void {
  if (!stageEl.value) return
  stageWidth.value = stageEl.value.clientWidth
  stageHeight.value = stageEl.value.clientHeight
  applyLayout(mode.value)
}

let resizeObserver: ResizeObserver | null = null

onMounted(() => {
  initImages()
  // 观察 stage 尺寸变化（右边栏宽度可拖拽），变化时重算布局
  resizeObserver = new ResizeObserver(() => {
    measureStage()
  })
  if (stageEl.value) {
    resizeObserver.observe(stageEl.value)
    measureStage()
  }
})

onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  resizeObserver = null
})
</script>

<template>
  <div class="image-preview">
    <!-- 顶部工具栏 -->
    <div class="image-toolbar">
      <!-- 位置信息 -->
      <div class="toolbar-info">
        <template v-if="hasSequence">
          <span class="seq-index">{{ currentIndex + 1 }} / {{ imageList.length }}</span>
          <span class="seq-name" :title="currentPath">{{ baseName(currentPath) }}</span>
        </template>
        <span v-else class="seq-name" :title="currentPath">{{ baseName(currentPath) }}</span>
      </div>

      <!-- 平移切换（仅多图显示） -->
      <template v-if="hasSequence">
        <button class="tb-btn" title="上一张 (←)" @click="go(-1)">
          <NIcon :size="15"><ChevronBackOutline /></NIcon>
        </button>
        <button class="tb-btn" title="下一张 (→)" @click="go(1)">
          <NIcon :size="15"><ChevronForwardOutline /></NIcon>
        </button>
      </template>

      <!-- 缩放 -->
      <button class="tb-btn" title="缩小 (-)" @click="zoomOut" :disabled="zoom <= MIN_ZOOM">
        <NIcon :size="15"><RemoveOutline /></NIcon>
      </button>
      <span class="zoom-text">{{ zoomPercent }}</span>
      <button class="tb-btn" title="放大 (+)" @click="zoomIn" :disabled="zoom >= MAX_ZOOM">
        <NIcon :size="15"><AddOutline /></NIcon>
      </button>

      <!-- 显示模式 -->
      <button
        class="tb-btn mode-btn"
        :class="{ active: mode === 'actual' }"
        title="原始比例 (0)"
        @click="setMode('actual')"
      >
        1:1
      </button>
      <button
        class="tb-btn mode-btn"
        :class="{ active: mode === 'fit' }"
        title="适应窗口 (1 / 双击)"
        @click="setMode('fit')"
      >
        适应
      </button>
      <button
        class="tb-btn mode-btn"
        :class="{ active: mode === 'fit-width' }"
        title="适合宽度"
        @click="setMode('fit-width')"
      >
        宽度
      </button>
    </div>

    <!-- 查看舞台：滚轮缩放 / 拖动平移 / 双击切换 / 键盘快捷键 -->
    <div
      ref="stageEl"
      class="image-stage"
      tabindex="0"
      :class="{ draggable: canPanX || canPanY }"
      @wheel.prevent="onWheel"
      @pointerdown="onPointerDown"
      @pointermove="onPointerMove"
      @pointerup="onPointerUp"
      @pointercancel="onPointerUp"
      @dblclick="onDblClick"
      @keydown="onKeydown"
    >
      <div v-if="loading" class="stage-hint">加载中...</div>
      <div v-else-if="loadError" class="stage-hint error">无法显示该图片</div>
      <img
        ref="canvasImg"
        v-show="!loading && !loadError"
        class="image-canvas"
        :src="content"
        draggable="false"
        :style="{ transform: `translate(${tx}px, ${ty}px) scale(${zoom})` }"
        @load="handleImgLoaded"
        @error="onImgError"
      />
      <!-- 溢出提示：内容超出视口可拖拽平移 -->
      <div v-if="(canPanX || canPanY) && !loading && !loadError" class="stage-pan-hint">
        拖动平移 · 滚轮缩放 · 双击适应
      </div>
    </div>
  </div>
</template>

<style scoped>
.image-preview {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

/* 顶部工具栏 */
.image-toolbar {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
  padding: 6px 10px;
  border-bottom: 1px solid var(--border-color);
  font-size: var(--font-size-xs, 12px);
}

.toolbar-info {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1;
}

.seq-index {
  color: var(--text-secondary);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.seq-name {
  color: var(--text-tertiary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.zoom-text {
  color: var(--text-secondary);
  font-variant-numeric: tabular-nums;
  min-width: 44px;
  text-align: center;
}

.tb-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 26px;
  height: 26px;
  padding: 0 6px;
  border: none;
  border-radius: var(--radius-sm, 4px);
  background: transparent;
  color: var(--text-tertiary);
  cursor: pointer;
  transition: all 0.12s ease;
  font-size: var(--font-size-xs, 12px);
}

.tb-btn:hover:not(:disabled) {
  background: var(--bg-hover);
  color: var(--text-primary);
}

.tb-btn:disabled {
  opacity: 0.4;
  cursor: default;
}

.mode-btn.active {
  background: var(--color-primary-bg, rgba(59, 130, 246, 0.15));
  color: var(--color-primary);
}

/* 查看舞台 */
.image-stage {
  position: relative;
  flex: 1;
  min-height: 0;
  overflow: hidden;
  background-color: var(--bg-elevated, #1e1e1e);
  outline: none;
}

[data-theme='light'] .image-stage {
  background-color: var(--bg-elevated, #ffffff);
}

.stage-hint {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--text-tertiary);
  font-size: var(--font-size-sm, 13px);
}

.stage-hint.error {
  color: var(--color-error, #ef4444);
}

/* 图片画布：绝对定位 + transform 表达缩放与平移 */
.image-canvas {
  position: absolute;
  top: 0;
  left: 0;
  max-width: none;
  max-height: none;
  transform-origin: 0 0;
  user-select: none;
  -webkit-user-drag: none;
  background-color: transparent;
}

/* 可平移时显示抓手光标 */
.image-stage.draggable {
  cursor: grab;
}

.image-stage.draggable:active {
  cursor: grabbing;
}

/* 底部溢出提示 */
.stage-pan-hint {
  position: absolute;
  bottom: 8px;
  left: 50%;
  transform: translateX(-50%);
  padding: 3px 10px;
  border-radius: 10px;
  font-size: var(--font-size-xs, 11px);
  color: var(--text-tertiary);
  background: var(--bg-surface, rgba(255, 255, 255, 0.06));
  pointer-events: none;
  white-space: nowrap;
}
</style>