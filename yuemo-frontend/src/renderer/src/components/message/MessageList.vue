<!--
  消息列表：Codex++ 风格
  - 居中布局，最大宽度 768px
  - 平滑滚动
-->
<script setup lang="ts">
import { ref, watch, nextTick, computed, onBeforeUnmount } from 'vue'
import { NSpin } from 'naive-ui'
import MessageItem from './MessageItem.vue'
import { useSessionStore } from '@renderer/stores/session'

const sessionStore = useSessionStore()

const scrollRef = ref<HTMLDivElement | null>(null)

const messages = computed(() => sessionStore.messages)
const loading = computed(() => sessionStore.messagesLoading)
const isStreaming = computed(() => sessionStore.isStreaming)

/**
 * 懒加载：是否还有更早历史可加载（有 nextCursor）。
 * 驱动顶部加载指示器 + 上滚到顶触发 loadMoreTurnsForCurrent。
 */
const hasMore = computed(() => sessionStore.hasMoreTurns)
/** 正在加载更早 turn（防并发 + 驱动顶部 loading 指示器） */
const loadingMore = ref(false)

/**
 * 懒加载：滚动时加载更早的 turn。
 *
 * 关键点：用 `wheel` 事件而非 `scroll` 事件判断。`scroll` 事件仅在内容溢出
 * （有滚动条）时才派发——当最新 turn 内容不足一屏时没有滚动条，`scroll` 永不触发，
 * 导致历史只能靠点击导航占位点加载。改用 `wheel` 事件（滚轮事件不依赖内容是否溢出），
 * 向上滚动且已在顶部时即触发加载，彻底去掉"是否满屏"的限制。
 *
 * 加载成功后，更早内容被 prepend 到消息列表头部，DOM 高度增加。
 * 为保持用户当前视口位置不变，把 scrollTop 下移「新增高度」的距离，
 * 这样原来看的内容仍停留在视口同一位置，视觉上不跳变。
 */
async function onWheel(e: WheelEvent): Promise<void> {
  // 仅向上滚动（滚轮向上，deltaY < 0）时尝试加载更早历史
  if (e.deltaY >= 0) return
  const el = scrollRef.value
  if (!el) return
  // 已在顶部，或内容不足一屏（无滚动条，scrollHeight <= clientHeight）时触发加载
  const atTop = el.scrollTop <= 1 || el.scrollHeight <= el.clientHeight
  if (atTop) {
    await loadMoreIfNeeded()
  }
}

async function loadMoreIfNeeded(): Promise<void> {
  if (loadingMore.value || !hasMore.value) return
  // streaming 中 / 初始加载中拒绝重建投影器（会破坏进行中的 part 视图）
  if (isStreaming.value || sessionStore.messagesLoading) return
  const el = scrollRef.value
  if (!el) return
  const prevScrollHeight = el.scrollHeight
  loadingMore.value = true
  try {
    const loaded = await sessionStore.loadMoreTurnsForCurrent()
    if (loaded && el.isConnected) {
      await nextTick()
      // 关闭平滑滚动，直接瞬移到新基线，避免 prepend 后内容下移被平滑动画放大
      const prevBehavior = el.style.scrollBehavior
      el.style.scrollBehavior = 'auto'
      el.scrollTop = el.scrollHeight - prevScrollHeight
      el.style.scrollBehavior = prevBehavior
    }
  } finally {
    loadingMore.value = false
  }
}

async function scrollToBottom(): Promise<void> {
  await nextTick()
  const el = scrollRef.value
  if (el) {
    el.scrollTo({
      top: el.scrollHeight,
      behavior: 'smooth'
    })
  }
}

/**
 * 是否贴近底部（用户主动上滚查看历史时不强制拉回）
 * 阈值 80px，与 VS Code / Slack 等流式 UI 常见做法一致
 */
function isNearBottom(): boolean {
  const el = scrollRef.value
  if (!el) return true
  return el.scrollHeight - el.scrollTop - el.clientHeight < 80
}

/**
 * 流式期间的滚动节流句柄
 *
 * 使用 rAF 合并同帧内的多次滚动请求为一次瞬时滚动。
 * 不使用 smooth 行为：高频 TEXT_DELTA（30+ token/秒）下 smooth 动画会堆积互相冲突导致卡顿，
 * rAF 瞬时滚动与屏幕刷新同步，视觉上依然流畅。
 */
let rafId: number | null = null

function cancelRaf(): void {
  if (rafId !== null) {
    cancelAnimationFrame(rafId)
    rafId = null
  }
}

/** 流式期间：每次 tick 检查是否需要滚动（智能滚动） */
watch(
  () => sessionStore.streamingTick,
  () => {
    if (!isStreaming.value || !isNearBottom()) return
    if (rafId !== null) return
    rafId = requestAnimationFrame(() => {
      rafId = null
      const el = scrollRef.value
      if (el) el.scrollTop = el.scrollHeight
    })
  }
)

/** 新消息 push 时：无条件滚到底 */
watch(
  () => messages.value.length,
  () => {
    if (isStreaming.value) scrollToBottom()
  }
)

/**
 * 懒加载骨架：内容不足一屏时无法上滚（onScroll 不触发），故灰占位点的点击是
 * 唯一可靠的加载入口（见 TurnNavigator 占位点 @click）。此处不再自动填满一屏，
 * 保持"纯懒加载骨架"：初始化只加载最近 1 条，剩余由用户滚动/点击占位点按需加载。
 */

/** 流式状态切换：进入流式时滚到底 */
watch(isStreaming, (val) => {
  if (val) scrollToBottom()
})

onBeforeUnmount(() => cancelRaf())

/**
 * 平滑滚动到指定 turn 的锚点（用户消息顶部对齐视口顶部）。
 * 若找不到锚点（turn 无用户消息，如纯压缩提示条），回退到该 turn 的第一条消息。
 * 额外预留 16px 顶部偏移，避免贴边导致视觉拥挤。
 */
async function scrollToTurn(turnId: string): Promise<void> {
  await nextTick()
  const scroller = scrollRef.value
  if (!scroller) return
  // 优先找锚点标记（用户消息 = turn 起始），找不到时回退到本 turn 任意消息
  const anchor =
    scroller.querySelector<HTMLElement>(
      `[data-turn-id="${CSS.escape(turnId)}"][data-turn-anchor="true"]`
    ) || scroller.querySelector<HTMLElement>(`[data-turn-id="${CSS.escape(turnId)}"]`)
  if (!anchor) return
  // 相对 scroll container 的 offsetTop = 元素相对视口 top - 容器相对视口 top + 容器当前 scrollTop
  const containerRect = scroller.getBoundingClientRect()
  const anchorRect = anchor.getBoundingClientRect()
  const targetTop = scroller.scrollTop + (anchorRect.top - containerRect.top) - 16
  scroller.scrollTo({ top: Math.max(0, targetTop), behavior: 'smooth' })
}

/**
 * 返回滚动容器 DOM 元素（供 TurnNavigator 的 IntersectionObserver 作为 root 挂载）。
 * 组件挂载前返回 null，使用方需自行判空。
 */
function getScrollEl(): HTMLDivElement | null {
  return scrollRef.value
}

defineExpose({ scrollToTurn, getScrollEl })
</script>

<template>
  <div ref="scrollRef" class="message-list hide-scrollbar" @wheel="onWheel">
    <!-- 懒加载顶部指示器：仅加载历史时显示；sticky+height:0 不占布局高度，避免滚动位置漂移 -->
    <div v-if="loadingMore" class="top-loading-indicator" aria-hidden="true">
      <NSpin size="small" />
    </div>
    <div v-if="loading" class="loading-container">
      <NSpin size="medium" />
    </div>
    <div v-else class="messages-wrapper">
      <div class="messages-container">
        <!--
          v-memo 历史冻结：历史消息的 msg 对象引用稳定（finalize 后不再变），依赖 [msg] 引用比较
          命中即跳过整个子树 patch，流式期间只更新当前 turn，消除"上下文变大时每次事件全量重渲染"。
          流式消息对象每次事件新建（toMessage），引用变 → 不命中 → 正常更新，不影响流式渲染。
          风险已确认：subagent 完成只更新当前流式 turn 的 partByMessage，父消息对象引用变，不会被冻结。
        -->
        <MessageItem
          v-for="(msg, index) in messages"
          :key="msg.id"
          :message="msg"
          :class="{ 'animate-slide-up': index === messages.length - 1 && isStreaming }"
          v-memo="[msg]"
        />
      </div>
      <div class="bottom-spacer"></div>
    </div>
  </div>
</template>

<style scoped>
.message-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden;
  scroll-behavior: smooth;
}

.loading-container {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
}

/* 懒加载顶部指示器：sticky 固定在视口顶部，height:0 不参与布局，
   加载历史时避免内容被下推导致滚动位置漂移 */
.top-loading-indicator {
  position: sticky;
  top: 8px;
  z-index: 5;
  height: 0;
  display: flex;
  justify-content: center;
  overflow: visible;
}

.messages-wrapper {
  display: flex;
  flex-direction: column;
  min-height: 100%;
  /* 左右 20px 与 SessionView 的 .input-bottom-wrapper 严格一致：
     确保中间栏任意宽度下，消息容器与输入框容器的可居中区域宽度相同，
     二者 max-width:800px 居中后左右边缘完全对齐。 */
  padding: var(--spacing-xl) 20px;
}

.messages-container {
  max-width: 800px;
  width: 100%;
  margin: 0 auto;
  /* ponytail: 不加左右 padding，让消息内容区与 InputBar 的 800px 容器左右边缘严格对齐。
     边距由各消息组件内部处理（如 user-bubble 自带 padding，assistant-header 自带 margin）。 */
  padding: 0;
}

.bottom-spacer {
  height: var(--spacing-md);
  flex-shrink: 0;
}
</style>
