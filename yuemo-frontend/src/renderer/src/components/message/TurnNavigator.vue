<!--
  Turn 导航条：聊天内容区左侧的纵向小圆点列表。

  - 顺序：最远 turn 在上（数组首项），最近 turn 在下（数组末项），与消息到达顺序严格一致。
  - 点击：emit('jump', turnId)，父组件（SessionView）调用 MessageList.scrollToTurn 滚动。
  - 高亮：通过 IntersectionObserver 跟踪消息区中「当前距滚动容器顶部最近」的用户消息锚点。
  - 状态色：
      • 默认：灰点
      • 当前视口中的 turn（activeTurnId）：实心主色
      • 流式中（最末 turn 且 sessionStore.isStreaming）：脉动主色
      • 含错误的 turn：红点
  - Tooltip：使用原生 title 属性，显示该 turn 用户输入前 30 字。

  挂载点：由 SessionView 以 flex 行左列方式嵌入。
-->
<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch, nextTick } from 'vue'
import { useSessionStore } from '@renderer/stores/session'
import { stripReferenceMarkers } from '@renderer/utils/messageReference'

/** 单个 turn 的元信息（小圆点渲染用） */
interface TurnMeta {
  turnId: string
  /** tooltip 展示文本（用户输入预览或压缩摘要） */
  preview: string
  /** 该 turn 是否含有 error */
  hasError: boolean
  /** 是否为流式中的 turn（最后一条 assistant 所在 turn） */
  isStreaming: boolean
}

const props = defineProps<{
  /** 从父组件获取消息滚动容器（作为 IntersectionObserver 的 root）。返回 null 时视为未就绪。 */
  getScrollEl: () => HTMLElement | null
}>()

const emit = defineEmits<{
  /** 用户点击某 turn 小圆点 → 父组件负责滚动到该 turn。 */
  (e: 'jump', turnId: string): void
}>()

const sessionStore = useSessionStore()

/**
 * 懒加载骨架：会话内 turn 总数（含未加载的更早历史）。
 *
 * 初始化时只加载最近 1 个 turn，但导航栏需展示全量 turn 占位点，
 * 让用户感知会话总轮次。未加载的旧 turn 以顶部占位点呈现（不可点击，
 * 加载方式为上滚——见 MessageList 懒加载），已加载的 turn 为可点击实点。
 */
const totalCount = computed<number>(() => sessionStore.totalTurnCount)

/** 未加载的占位点数量 = 总数 - 已加载数（负值裁为 0） */
const placeholderCount = computed<number>(() => Math.max(0, totalCount.value - turns.value.length))

/** 占位点索引数组（仅用于 v-for 渲染固定数量的占位点） */
const placeholderIndexes = computed<number[]>(() =>
  placeholderCount.value > 0 ? Array.from({ length: placeholderCount.value }, (_, i) => i) : []
)

/**
 * 从 messages 派生的 turn 元信息列表。
 *
 * 顺序规则：
 *   turnId 的去重顺序 = 该 turn 在消息列表中「首次出现」的顺序。
 *   用户消息总是先于同 turn 的 assistant/compaction 消息插入，
 *   因此最终顺序 = 从最早对话到最新对话，与用户感知的"对话轮次顺序"一致。
 *   渲染时小圆点按数组顺序从上到下排列（最老在上 = 数组第 0 项）。
 */
const turns = computed<TurnMeta[]>(() => {
  const msgs = sessionStore.messages
  const seen = new Map<string, TurnMeta>()
  const order: string[] = []
  const streamingTurnId = (() => {
    if (!sessionStore.isStreaming) return null
    // 最后一条消息的 turnId = 正在生成中的 turn（可能是 assistant 或 user 消息）
    return msgs[msgs.length - 1]?.turnId ?? null
  })()

  for (const m of msgs) {
    if (!seen.has(m.turnId)) {
      seen.set(m.turnId, {
        turnId: m.turnId,
        preview: '',
        hasError: false,
        isStreaming: streamingTurnId === m.turnId
      })
      order.push(m.turnId)
    }
    const meta = seen.get(m.turnId)!
    // 预览：取用户消息的纯文本前 30 字（过滤 skill 标签），或压缩消息的 reason/summary
    if (meta.preview === '') {
      if (m.type === 'user') {
        const plain = stripReferenceMarkers(m.text).trim()
        const first = plain.split('\n')[0] ?? plain
        meta.preview = first.length > 30 ? first.slice(0, 30) + '…' : first || '(空)'
      } else if (m.type === 'compaction') {
        meta.preview = m.summary || m.reason
      }
    }
    // 错误态：本 turn 任意消息含 error
    if (!meta.hasError && m.type === 'assistant' && m.error) {
      meta.hasError = true
    }
    // 流式态：若流式过程中最后一条消息变成了本 turn（可能 user→assistant 过渡时刷新）
    if (!meta.isStreaming && streamingTurnId === m.turnId) {
      meta.isStreaming = true
    }
  }
  return order.map((id) => seen.get(id)!)
})

/** 当前高亮的 turnId（距滚动容器顶部最近、在视口中的用户消息锚点） */
const activeTurnId = ref<string | null>(null)

let observer: IntersectionObserver | null = null

/** 卸载 IntersectionObserver */
function disconnectObserver(): void {
  if (observer) {
    observer.disconnect()
    observer = null
  }
}

/**
 * 在当前 scrollEl + 锚点状态下，同步计算一次「距容器顶部最近」的 turnId
 * 并写入 activeTurnId。用于初始化/重建 observer 时立刻给出正确高亮，
 * 避免等 IntersectionObserver 下一次 scroll 事件才显示。
 */
function syncActiveTurnNow(): void {
  const root = props.getScrollEl()
  if (!root) return
  const anchors = Array.from(
    root.querySelectorAll<HTMLElement>('[data-turn-anchor="true"]')
  )
  if (anchors.length === 0) {
    // 没锚点但有 turn（全是压缩消息等异常场景），退化为高亮第 1 个 turn
    activeTurnId.value = turns.value[0]?.turnId ?? null
    return
  }
  const containerTop = root.getBoundingClientRect().top
  let bestId: string | null = null
  let bestScore = Infinity
  for (const el of anchors) {
    const id = el.dataset.turnId
    if (!id) continue
    const dist = el.getBoundingClientRect().top - containerTop
    const score = dist >= 0 ? dist : 1_000_000 - dist
    if (score < bestScore) {
      bestScore = score
      bestId = id
    }
  }
  activeTurnId.value = bestId
}

/**
 * 重建 IntersectionObserver：
 *   观察范围 = scroll 容器内所有 [data-turn-anchor="true"]（用户消息 = turn 起点）。
 *   阈值使用 [0, 0.1, 0.5, 1]，配合「最近顶部」策略判定当前 turn。
 */
function setupObserver(): void {
  disconnectObserver()
  const root = props.getScrollEl()
  if (!root) return

  // 记录当前可见锚点到「距容器顶部距离」的映射，用于实时取最近
  const visibleMap = new Map<string, number>()

  observer = new IntersectionObserver(
    (entries) => {
      const containerTop = root.getBoundingClientRect().top
      for (const entry of entries) {
        const el = entry.target as HTMLElement
        const id = el.dataset.turnId
        if (!id) continue
        if (entry.isIntersecting) {
          const dist = el.getBoundingClientRect().top - containerTop
          visibleMap.set(id, dist)
        } else {
          visibleMap.delete(id)
        }
      }
      if (visibleMap.size === 0) return
      let bestId: string | null = null
      let bestScore = Infinity
      for (const [id, dist] of visibleMap.entries()) {
        const score = dist >= 0 ? dist : 1_000_000 - dist
        if (score < bestScore) {
          bestScore = score
          bestId = id
        }
      }
      activeTurnId.value = bestId
    },
    {
      root,
      // 判定边界：容器 top/bottom 各向内收 8px，避免贴边闪烁
      rootMargin: '-8px 0px -8px 0px',
      threshold: [0, 0.1, 0.5, 1]
    }
  )

  for (const el of root.querySelectorAll<HTMLElement>('[data-turn-anchor="true"]')) {
    observer.observe(el)
  }

  // 立即同步高亮一次，避免等用户首屏滚动才触发
  syncActiveTurnNow()
}

/**
 * 重新观察（锚点数量变化时调用，如新消息到达、删除 turn）。
 *
 * 关键修复：去掉「if (!observer) return」守卫。
 * 场景：首次 setupObserver() 时 scrollEl 可能是 null（子组件 ref 赋值时序滞后），
 * observer 未创建。后续新消息触发本函数时，如果仍直接 return，
 * observer 将永远无法补建，activeTurnId 始终为 null（选中态消失）。
 * 修复方案：没有 observer → 先尝试 setupObserver() 建一个，再继续。
 */
function reObserveAnchors(): void {
  const root = props.getScrollEl()
  if (!root) {
    // 连容器都还没挂载 → 尝试下一次 tick 再建 observer
    nextTick(() => setupObserver())
    return
  }
  if (!observer) {
    setupObserver()
    return
  }
  observer.disconnect()
  for (const el of root.querySelectorAll<HTMLElement>('[data-turn-anchor="true"]')) {
    observer.observe(el)
  }
  // 锚点变化后重新同步高亮（比如新 turn 插入后视图整体下移，需要立刻刷新）
  syncActiveTurnNow()
}

/** 实时取得 scrollEl（作为 computed 方便 watch 其从 null → 有值的变化） */
const scrollEl = computed(() => props.getScrollEl())

// 挂载后等待一帧尝试建 observer；若 scrollEl 仍为空，交给下面的 watch(scrollEl) 兜底
nextTick(() => setupObserver())

// 关键兜底：scrollEl 从 null 变为 HTMLElement 时重新建 observer
// （修复 TurnNavigator 先挂载、MessageList scrollRef 后赋值的时序问题）
watch(
  scrollEl,
  (el, prev) => {
    if (el && !prev) nextTick(() => setupObserver())
  }
)

// 切换会话 / 会话切换到空 → 重新建立（新 scrollEl 实例或新锚点）
watch(
  () => sessionStore.currentSessionId,
  () => {
    activeTurnId.value = null
    nextTick(() => setupObserver())
  }
)

// turn 列表变化（新增/删除 turn）→ 重抓锚点并重新 observe
watch(
  () => turns.value.length,
  () => nextTick(() => reObserveAnchors())
)

onBeforeUnmount(() => disconnectObserver())

/** 点击小圆点：emit jump 事件，父组件调用 MessageList.scrollToTurn。 */
function handleClick(turnId: string): void {
  emit('jump', turnId)
}

/**
 * 点击灰占位点：加载更早的 turn（懒加载骨架的可靠入口）。
 *
 * 设计缺陷修复：初始化只加载最近 1 条，若该 turn 内容不足一屏，消息区无滚动条、
 * onScroll 不触发，上滚加载失效。灰占位点常驻导航栏，点击即可按游标加载更早历史，
 * 与上滚加载互补，保证任意内容量下用户都能继续加载。
 */
async function loadPlaceholderMore(): Promise<void> {
  await sessionStore.loadMoreTurnsForCurrent()
}
</script>

<template>
  <nav class="turn-nav" aria-label="Turn navigation">
    <ul v-if="totalCount > 0" class="turn-dot-list">
      <!-- 懒加载骨架：未加载的更早 turn 占位点（点击加载更早历史，内容不足一屏无法上滚时的可靠入口） -->
      <li
        v-for="(_, i) in placeholderIndexes"
        :key="`ph-${i}`"
        class="turn-dot-item placeholder"
        title="更早的消息（点击加载）"
        @click="loadPlaceholderMore"
      >
        <span class="turn-dot placeholder" />
      </li>
      <!-- 已加载的 turn：可点击跳转 -->
      <li
        v-for="t in turns"
        :key="t.turnId"
        class="turn-dot-item"
        :title="t.preview"
        @click="handleClick(t.turnId)"
      >
        <span
          class="turn-dot"
          :class="{
            active: activeTurnId === t.turnId,
            streaming: t.isStreaming,
            error: t.hasError
          }"
        />
      </li>
    </ul>
    <!-- 无 turn 时占位，保持最小宽度避免布局抖动 -->
    <div v-else class="turn-nav-empty" aria-hidden="true" />
  </nav>
</template>

<style scoped>
.turn-nav {
  /* 本列固定窄宽：28px 足够容纳 12px 圆点 + 8px 左右点击热区 padding */
  flex: 0 0 28px;
  width: 28px;
  height: 100%;
  display: flex;
  flex-direction: column;
  /* 水平靠左：交叉轴开头对齐；圆点列保持 28px 列宽内居中由 .turn-dot-list 决定 */
  align-items: flex-start;
  padding: var(--spacing-xl) 0;
  /* 圆点少时垂直居中；圆点多时自己可滚动，不挤占消息区滚动条（消息区独立维护自己的滚动） */
  overflow-y: auto;
  overflow-x: hidden;
}

.turn-dot-list {
  list-style: none;
  /* 主轴 auto margin：内容不足一屏时垂直居中，内容超高时自动顶部对齐保证可滚动 */
  margin: auto 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  /* 间距 4px（为原视觉间距的 2/3；点击热区仍由 18×18 的 item 提供，不影响可点性） */
  gap: 4px;
}

.turn-dot-item {
  /* 点击热区：18×18（略小于原 20×20，配合缩小的间距保持圆点密度） */
  width: 18px;
  height: 18px;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  border-radius: var(--radius-full);
  transition: background-color var(--transition-fast);
}

.turn-dot-item:hover {
  background-color: var(--bg-hover);
}

.turn-dot {
  /* 默认（未选中）：空心描边圆 =「虚点」风格，对齐 TRAE Work CN 截图 */
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background-color: transparent;
  border: 1.5px solid var(--text-quaternary, #9ca3af);
  /* 只过渡合成器友好属性（transform/opacity）：背景/边框/阴影等颜色类过渡无法在合成器线程运行
     （Chrome trace 里明确 compositeFailed:8192），流式期间 activeTurnId 随滚动高频切换时
     会逼主线程每帧重算样式+重绘，故改为瞬时切换，省去 background/border/box-shadow 过渡。 */
  transition:
    transform var(--transition-fast),
    opacity var(--transition-fast);
  transform: scale(0.95);
}

.turn-dot-item:hover .turn-dot {
  /* 悬停时：描边变深 + 微放大，提供清晰的可交互反馈 */
  border-color: var(--text-tertiary);
  transform: scale(1.15);
}

/*/* 懒加载骨架占位点：可点击加载更早历史（内容不足一屏无法滚动时，点击占位点也能加载），淡显区分实点 */
.turn-dot-item.placeholder {
  cursor: pointer;
}

.turn-dot-item.placeholder:hover {
  background-color: var(--bg-hover);
}

.turn-dot.placeholder {
  border-color: var(--text-quaternary, #9ca3af);
  opacity: 0.35;
  transform: scale(0.95);
  box-shadow: none;
}

.turn-dot-item.placeholder:hover .turn-dot {
  border-color: var(--text-quaternary, #9ca3af);
  transform: scale(0.95);
}

/* 当前高亮（选中）：实心填充 + 外 halo =「实点」风格，覆盖默认空心 */
.turn-dot.active {
  background-color: var(--color-primary, #6366f1);
  border-color: var(--color-primary, #6366f1);
  transform: scale(1.3);
  box-shadow: 0 0 0 3px var(--color-primary-bg, rgba(99, 102, 241, 0.18));
}

/* 流式生成中：实心主色 + 脉动（保持实心，不空心） */
.turn-dot.streaming {
  background-color: var(--color-primary, #6366f1);
  border-color: var(--color-primary, #6366f1);
  transform: scale(1.15);
  animation: turn-stream-pulse 1.6s ease-in-out infinite;
}

/* 流式 + 当前 active：优先脉动但加亮 */
.turn-dot.active.streaming {
  animation: turn-stream-pulse-active 1.6s ease-in-out infinite;
}

@keyframes turn-stream-pulse {
  0%,
  100% {
    opacity: 1;
    /* 与 .turn-dot.streaming 的 scale(1.15) 对齐，避免动画首帧跳跃 */
    transform: scale(1.15);
  }
  50% {
    opacity: 0.75;
    transform: scale(1.3);
  }
}

@keyframes turn-stream-pulse-active {
  0%,
  100% {
    opacity: 1;
    /* 与 .turn-dot.active 的 scale(1.3) 对齐，避免动画首帧跳跃 */
    transform: scale(1.3);
  }
  50% {
    opacity: 0.9;
    transform: scale(1.45);
  }
}

/* 错误态：红色（覆盖 active/streaming，错误优先级更高）。
   同时覆盖默认描边颜色，避免红色实心上出现一圈灰色描边 */
.turn-dot.error {
  background-color: var(--color-error, #ef4444);
  border-color: var(--color-error, #ef4444);
  box-shadow: 0 0 0 3px rgba(239, 68, 68, 0.18);
}

/* 无 turn 时占位：保持 28px 列宽不塌陷 */
.turn-nav-empty {
  width: 28px;
}

/* 隐藏 turn-nav 自身的滚动条（圆点多时内部滚动但不显示滚动条，保持干净视觉） */
.turn-nav::-webkit-scrollbar {
  width: 0;
  background: transparent;
}

.turn-nav {
  scrollbar-width: none;
}
</style>
