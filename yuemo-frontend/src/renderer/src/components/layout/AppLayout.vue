<!--
  应用主布局：TRAE Work CN 风格三栏卡片布局
  - 顶部：自绘 TitleBar（全宽灰色）
  - 左侧栏：Sidebar（灰色背景，无边框）
  - 中间卡片：聊天区域（纯黑圆角卡片）
  - 右侧卡片：任务面板（纯黑圆角卡片，可拖拽调整宽度）
  - 中右之间：拖拽分隔条
  - PermissionDialog 全局弹窗
  - TrustDirectoryDialog 工作目录信任确认弹窗
-->
<script setup lang="ts">
import { ref, computed, provide, readonly, onMounted, onBeforeUnmount } from 'vue'
import { useRoute } from 'vue-router'
import TitleBar from './TitleBar.vue'
import Sidebar from './Sidebar.vue'
import RightSidebar from './RightSidebar.vue'
import PermissionDialog from '@renderer/components/permission/PermissionDialog.vue'
import TrustDirectoryDialog from '@renderer/components/workspace/TrustDirectoryDialog.vue'
import UserQuestionDialog from '@renderer/components/dialog/UserQuestionDialog.vue'
import { useSessionStore } from '@renderer/stores/session'
import { useModelStore } from '@renderer/stores/model'
import { useWorkspaceStore } from '@renderer/stores/workspace'
import { useSettingsStore } from '@renderer/stores/settings'
import { useContextStore } from '@renderer/stores/context'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import { useFilePreviewStore } from '@renderer/stores/file-preview'
import { useBackgroundStore } from '@renderer/stores/background'
import { bindShortcut, unbindShortcut } from '@renderer/shortcuts/registry'
import { initGlobalShortcuts, teardownGlobalShortcuts } from '@renderer/shortcuts/mainBridge'
import { startShortcutDispatcher, stopShortcutDispatcher } from '@renderer/shortcuts/dispatcher'
import { useVoiceController } from '@renderer/composables/useVoiceController'

const sessionStore = useSessionStore()
const modelStore = useModelStore()
const workspaceStore = useWorkspaceStore()
const settingsStore = useSettingsStore()
const contextStore = useContextStore()
const settingsConfigStore = useSettingsConfigStore()
const filePreviewStore = useFilePreviewStore()
const backgroundStore = useBackgroundStore()
/** 语音对话控制器（与 InputBar 麦克风共用 toggleVoice） */
const voiceController = useVoiceController()

/** 全局快捷键统一入口：分发器监听 keydown、主进程桥同步全局键并接收触发回传 */
/** 语音对话开关快捷键 handler（voice.toggle，全局键经主进程回传分发；与麦克风按钮共用 toggleVoice） */
function handleVoiceToggle(): void {
  void voiceController.toggleVoice()
}

/** 唤起主窗口快捷键 handler（app.showWindow，全局键经主进程回传分发；复用既有 WINDOW_FOCUS IPC） */
function handleShowWindow(): void {
  window.electronAPI?.focusWindow()
}

/**
 * 开发者工具开关快捷键（app.toggleDevTools 固定行为，默认 F12）。
 * 纯单键不经过分发器（normalizeKeyEvent 拒绝单键），在此直接监听 window keydown 转发主进程。
 * 生产/开发环境均生效；与 dev 模式启动时自动打开 DevTools 并存。
 */
function handleDevToolsKeydown(e: KeyboardEvent): void {
  if (e.key !== 'F12') return
  e.preventDefault()
  window.electronAPI?.toggleDevTools()
}
const route = useRoute()

const sidebarVisible = ref(true)
const rightSidebarVisible = ref(true)

/**
 * 当前路由是否为设置页（/settings、/tools）。
 *
 * 设置页布局与聊天布局不同：
 *   - 隐藏左侧 Sidebar（260px），让设置页自己的 tab 栏占据该位置
 *   - 隐藏右侧任务面板，让设置页内容区横向扩展到全宽
 *
 * 设置页内部有自己的 260px tab 栏 + #171717 内容区，沿用原三栏布局的颜色系统。
 */
const isSettingsRoute = computed(() => route.path === '/settings' || route.path === '/tools')

/**
 * 右侧任务面板是否实际显示。
 *
 * 三条独立隐藏规则（任一命中即隐藏）：
 *   1. 设置页（让设置页内容横向扩展到全宽）
 *   2. 草稿会话——除非已有文件 tab 打开（文档查看是 workspace 级功能，
 *      不依赖 session；草稿状态下用户仍可在文档视图打开文件，
 *      此时右边栏必须可见才能展示 FilePreview）
 *   3. 用户手动隐藏（rightSidebarVisible，由 RightSidebar 内按钮触发）
 *
 * SessionView 通过 provide 拿到的是 rightSidebarVisible（用户偏好），
 * 用于在用户手动隐藏时显示"展开"按钮；草稿状态下 SessionView 走 welcome-screen 分支，
 * 不渲染 header-right，不会误显示展开按钮。
 */
const shouldShowRightSidebar = computed(
  () => !isSettingsRoute.value
    && (!sessionStore.isCurrentDraft || filePreviewStore.tabs.length > 0)
    && rightSidebarVisible.value
)

/**
 * 右侧任务面板可见性通过 provide/inject 暴露给中间栏（SessionView），
 * 让 SessionView 在面板隐藏时显示"展开"按钮触发显示。
 *
 * - rightSidebarVisible: 只读 ref，避免子组件直接修改破坏单向数据流
 * - showRightSidebar: 显示面板的入口函数（隐藏入口在 RightSidebar 内部按钮）
 */
provide('rightSidebarVisible', readonly(rightSidebarVisible))
provide('showRightSidebar', () => {
  rightSidebarVisible.value = true
})

/**
 * 中右两栏拖拽：中间栏与右栏最小都可压缩到容器宽度的 25%，对应的右栏宽度范围
 * 为 25% ~ 75%，用户可在 25% ~ 75% 之间自由拖动右栏宽度；右栏打开时初始占 50%。
 *
 * 宽度以「比例制」存储（rightPanelRatio），右栏实际像素宽度由容器宽度 × 当前比例
 * 计算得出。因此缩放窗口或容器尺寸变化时，右栏始终按当前比例跟随，不会像纯像素
 * 存储那样漂移。
 *
 * - containerWidth: cards-wrapper 容器宽度（去掉左侧 Sidebar 后的可用宽度）
 * - rightPanelRatio: 右栏占容器宽度的比例（0.25 ~ 0.75，初始 0.5）
 */
const RIGHT_PANEL_RATIO_MIN = 0.25
const RIGHT_PANEL_RATIO_MAX = 0.75
/** 容器宽度尚未就绪时右栏的瞬时兜底像素宽度（避免首帧渲染 0 宽闪烁） */
const RIGHT_PANEL_WIDTH_FALLBACK = 320

const cardsWrapperRef = ref<HTMLElement | null>(null)
const containerWidth = ref(0)

/** 右栏当前占容器宽度的比例（0.25 ~ 0.75），初始 50% */
const rightPanelRatio = ref(0.5)

/** 右栏实际像素宽度：容器宽度 × 当前比例，缩放时自动保持比例不变 */
const rightPanelWidth = computed(() =>
  containerWidth.value > 0 ? containerWidth.value * rightPanelRatio.value : RIGHT_PANEL_WIDTH_FALLBACK
)

const isResizing = ref(false)
let startX = 0
let startRatio = 0

let resizeObserver: ResizeObserver | null = null

function handleToggleSidebar(): void {
  sidebarVisible.value = !sidebarVisible.value
}

/** 右侧任务面板的隐藏入口（由 RightSidebar 内的按钮触发） */
function handleHideRightSidebar(): void {
  rightSidebarVisible.value = false
}

function onResizerMouseDown(e: MouseEvent): void {
  isResizing.value = true
  startX = e.clientX
  startRatio = rightPanelRatio.value
  document.body.style.cursor = 'col-resize'
  document.body.style.userSelect = 'none'
  window.addEventListener('mousemove', onResizerMouseMove)
  window.addEventListener('mouseup', onResizerMouseUp)
}

function onResizerMouseMove(e: MouseEvent): void {
  if (containerWidth.value <= 0) return
  // 拖动距离换算为容器宽度比例，更新右栏比例并夹紧到 25% ~ 75%
  const deltaRatio = (startX - e.clientX) / containerWidth.value
  rightPanelRatio.value = Math.max(
    RIGHT_PANEL_RATIO_MIN,
    Math.min(RIGHT_PANEL_RATIO_MAX, startRatio + deltaRatio)
  )
}

function onResizerMouseUp(): void {
  isResizing.value = false
  document.body.style.cursor = ''
  document.body.style.userSelect = ''
  window.removeEventListener('mousemove', onResizerMouseMove)
  window.removeEventListener('mouseup', onResizerMouseUp)
}

onBeforeUnmount(() => {
  window.removeEventListener('mousemove', onResizerMouseMove)
  window.removeEventListener('mouseup', onResizerMouseUp)
  // 解绑快捷键 handler、停止集中分发器并拆除主进程桥（与 onMounted 配对，防止 HMR/重挂载导致监听累积）
  unbindShortcut('voice.toggle')
  unbindShortcut('app.showWindow')
  window.removeEventListener('keydown', handleDevToolsKeydown)
  stopShortcutDispatcher()
  teardownGlobalShortcuts()
  resizeObserver?.disconnect()
  resizeObserver = null
})

onMounted(async () => {
  // 统一快捷键初始化：绑定全局命令 handler、启动集中分发器、同步主进程全局键
  bindShortcut('voice.toggle', handleVoiceToggle)
  bindShortcut('app.showWindow', handleShowWindow)
  window.addEventListener('keydown', handleDevToolsKeydown)
  startShortcutDispatcher()
  await initGlobalShortcuts()

  // 监听 cards-wrapper 容器宽度变化，更新 containerWidth（rightPanelWidth 由 computed 按比例跟随）
  if (cardsWrapperRef.value) {
    resizeObserver = new ResizeObserver((entries) => {
      for (const entry of entries) {
        containerWidth.value = entry.contentRect.width
      }
    })
    resizeObserver.observe(cardsWrapperRef.value)
  }

  try {
    let restoredSessionId: string | null = null
    try {
      // 1. 加载 context（运行时状态：lastCwd/currentWorkspaceId/currentSessionId）
      const ctx = await contextStore.load()
      workspaceStore.applyServerContext(ctx)
      restoredSessionId = ctx.currentSessionId || null

      // 2. 加载启动必需段（appearance 段含 theme、workspaces 段含 trustedWorkspaces、
      // tts 段含 enabled 状态驱动 InputBar TTS 按钮置灰、model 段含 chatModels 供 InputBar 切换模型持久化）。
      // 其他段（chat/tools/mcp/agents）按设置页 tab 切换懒加载，减少首屏请求量。
      // model 段必须启动加载：changeDefaultModel 在 InputBar 切换模型时即调用，若 chatModels 未加载会
      // 触发 saveSettings 提交空三字段导致后端 cleanupEmptyObjects 级联删除 chatModels（详见误清空 bug）。
      // fetchSegment 失败时返回 false，仅成功段才用后端值覆盖本地缓存，避免空数组覆盖 localStorage
      // ttsOk 仅驱动 InputBar TTS 按钮置灰（fetchSegment 内部已更新 store.settings.ttsModels），无需 applyServerChatSettings
      const [appearanceOk, workspacesOk, ttsOk, modelOk] = await Promise.all([
        settingsConfigStore.fetchSegment('appearance'),
        settingsConfigStore.fetchSegment('workspaces'),
        settingsConfigStore.fetchSegment('tts'),
        settingsConfigStore.fetchSegment('model')
      ])
      void ttsOk
      void modelOk
      if (appearanceOk) settingsStore.applyServerChatSettings(settingsConfigStore.settings)
      if (workspacesOk) workspaceStore.applyServerChatSettings(settingsConfigStore.settings)
    } catch (e) {
      console.error('[启动] 加载 context/settings 失败，使用本地缓存', e)
    }

    await workspaceStore.loadWorkspaces()
    // 并行加载 workspace 摘要（含 session 计数）+ session 列表 + 模型列表
    await Promise.all([
      workspaceStore.loadWorkspaceSummaries(),
      sessionStore.loadSessions(),
      modelStore.fetchModels()
    ])
    // 应用启动即订阅全局 SSE（幂等）：保证飞书等外部通道在后端创建的新 session 事件
    // 能被前端收到并触发自动发现（否则需用户打开过会话后才建立订阅，会漏收外部消息）。
    sessionStore.ensureGlobalSse()

    const restoredWorkspaceId = workspaceStore.currentWorkspaceId
    if (restoredWorkspaceId) {
      const exists = restoredSessionId
        ? sessionStore.sessions.some((s) => s.id === restoredSessionId)
        : false
      if (exists && restoredSessionId) {
        try {
          await sessionStore.selectSession(restoredSessionId)
        } catch (e) {
          console.error('[启动] 恢复会话失败，降级为新建草稿', e)
          sessionStore.clearCurrent()
          sessionStore.createDraft(restoredWorkspaceId)
        }
      } else {
        sessionStore.createDraft(restoredWorkspaceId)
      }
    }
  } catch (e) {
    console.error('启动加载失败', e)
  }
})
</script>

<template>
  <div class="app-layout">
    <!-- 背景图铺底：用 <img> 而非 CSS background-image，避免把大 base64（自定义背景）塞进 url() 时
         被 Chromium 静默丢弃；negative z-index 让它垫在内容之下、parent 背景色之上 -->
    <img
      v-if="backgroundStore.bgUrl"
      class="app-bg"
      :src="backgroundStore.bgUrl"
      alt=""
      draggable="false"
    />
    <TitleBar
      :sidebar-visible="sidebarVisible"
      @toggle-sidebar="handleToggleSidebar"
    />
    <div class="body-area">
      <Sidebar v-if="!isSettingsRoute" :class="{ collapsed: !sidebarVisible }" />
      <div
        ref="cardsWrapperRef"
        class="cards-wrapper"
        :class="{
          'right-hidden': !shouldShowRightSidebar,
          'settings-mode': isSettingsRoute
        }"
      >
        <div class="chat-card" :class="{ 'settings-card': isSettingsRoute }">
          <RouterView v-slot="{ Component }">
            <KeepAlive :include="['ToolView']">
              <component :is="Component" />
            </KeepAlive>
          </RouterView>
        </div>
        <template v-if="!isSettingsRoute">
          <div
            v-if="shouldShowRightSidebar"
            class="resizer"
            :class="{ active: isResizing }"
            @mousedown="onResizerMouseDown"
          />
          <div
            v-if="shouldShowRightSidebar"
            class="right-card"
            :style="{ width: rightPanelWidth + 'px', flex: `0 0 ${rightPanelWidth}px` }"
          >
            <RightSidebar :visible="true" @hide="handleHideRightSidebar" />
          </div>
        </template>
      </div>
    </div>
    <PermissionDialog />
    <TrustDirectoryDialog />
    <UserQuestionDialog />
  </div>
</template>

<style scoped>
.app-layout {
  position: relative;
  display: flex;
  flex-direction: column;
  height: 100vh;
  width: 100vw;
  overflow: hidden;
  /* 背景色作为最底层兜底，背景图由 .app-bg 的 <img> 覆盖其上 */
  background-color: var(--bg-base);
}

/* 背景图铺底层：占满窗口、cover 裁切居中、负 z-index 垫底、不拦截指针 */
.app-bg {
  position: absolute;
  inset: 0;
  z-index: -1;
  width: 100%;
  height: 100%;
  object-fit: cover;
  object-position: center;
  pointer-events: none;
  -webkit-user-select: none;
  user-select: none;
}

.body-area {
  flex: 1;
  display: flex;
  min-height: 0;
}

.cards-wrapper {
  flex: 1;
  display: flex;
  min-width: 0;
  min-height: 0;
  gap: var(--panel-gap);
  margin: var(--panel-gap) var(--panel-gap) var(--panel-gap) 0;
}

.cards-wrapper.right-hidden {
  gap: 0;
}

/* 设置页模式：取消外边距 + 圆角，让设置页的内部 tab 栏（260px bg-sidebar）+ 内容区（#171717）占满整个 body-area */
.cards-wrapper.settings-mode {
  margin: 0;
  gap: 0;
}

.chat-card {
  flex: 1;
  min-width: 0;
  min-height: 0;
  background-color: var(--card-bg);
  border-radius: var(--radius-card);
  overflow: hidden;
  display: flex;
  flex-direction: column;
  /* 容器查询上下文：InputBar 权限模式按钮的窄屏折叠（@container）基于中间栏实际宽度判断，
     而非窗口宽度（窗口大小与中间栏宽度受侧栏/右侧栏展开状态影响不一致） */
  container-type: inline-size;
}

/* 设置页模式下 chat-card 不需要圆角和默认背景，由内部 view 自己控制 */
.chat-card.settings-card {
  background-color: transparent;
  border-radius: 0;
}

[data-theme='light'] .chat-card {
  background-color: var(--card-bg);
}

.right-card {
  min-height: 0;
  background-color: var(--card-bg);
  border-radius: var(--radius-card);
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

[data-theme='light'] .right-card {
  background-color: var(--card-bg);
}

.resizer {
  width: 4px;
  flex-shrink: 0;
  cursor: col-resize;
  position: relative;
  z-index: 10;
  margin: 0 -2px;
  border-radius: 2px;
  transition: background-color var(--transition-fast);
}

.resizer:hover,
.resizer.active {
  background-color: var(--color-primary);
}

.resizer:not(:hover):not(.active) {
  background-color: transparent;
}
</style>
