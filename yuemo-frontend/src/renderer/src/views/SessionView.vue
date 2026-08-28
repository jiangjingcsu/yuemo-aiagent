<!--
  会话主视图：TRAE Work CN 风格
  - 无消息（空会话）：居中大标题 + 居中输入框
  - 有消息：顶部信息栏 + 消息列表 + 底部输入框
  - 错误状态：在输入框上方显示错误提示
-->
<script setup lang="ts">
import { computed, h, inject, ref, type Ref } from 'vue'
import { useRouter } from 'vue-router'
import { NIcon, NTag, NTooltip, NDropdown, useDialog, useMessage, type DropdownOption } from 'naive-ui'
import {
  AddOutline,
  ArchiveOutline,
  ChatbubblesOutline,
  EllipsisHorizontal,
  FolderOpenOutline,
  Sparkles,
  TrashOutline
} from '@vicons/ionicons5'
import MessageList from '@renderer/components/message/MessageList.vue'
import TurnNavigator from '@renderer/components/message/TurnNavigator.vue'
import InputBar from '@renderer/components/layout/InputBar.vue'
import { useSessionStore } from '@renderer/stores/session'
import { useWorkspaceStore } from '@renderer/stores/workspace'
import { formatDateTime } from '@renderer/utils/format'
import { MESSAGE_TYPE } from '@renderer/types/session-message'
import { hasAskingInParts } from '@renderer/composables/useAskingDetection'
import { useCopy } from '@renderer/composables/useCopy'

/** MessageList 组件实例（用于调用暴露的 scrollToTurn / getScrollEl） */
const messageListRef = ref<InstanceType<typeof MessageList> | null>(null)

/**
 * TurnNavigator 的滚动容器 getter。
 * TurnNavigator 的 IntersectionObserver 需要把 MessageList 的滚动容器作为 root，
 * 否则它会默认把 viewport 当 root，而实际滚动的是 message-list div，判定会错位。
 */
function getScrollEl(): HTMLElement | null {
  return messageListRef.value?.getScrollEl() ?? null
}

/** TurnNavigator 点击跳转 → 委托 MessageList 滚动 */
function handleJumpTurn(turnId: string): void {
  messageListRef.value?.scrollToTurn(turnId)
}

const TITLE_MAX_LENGTH = 10

const sessionStore = useSessionStore()
const workspaceStore = useWorkspaceStore()
const message = useMessage()
const dialog = useDialog()
const router = useRouter()

/**
 * 当前会话是否有 asking 态工具（含嵌套 subagent）。
 *
 * 数据来源：sessionStore.messages + getParts(messageId)。
 * projector 内部的 partByMessage 是普通 Map，Vue 无法追踪其变化，
 * 通过显式依赖 streamingTick（每次 SSE 事件到达都递增）触发重新计算，
 * 与 MessageGroups.vue 的 allParts computed 同款模式。
 */
const hasAsking = computed<boolean>(() => {
  void sessionStore.streamingTick
  for (const msg of sessionStore.messages) {
    if (msg.type !== MESSAGE_TYPE.ASSISTANT) continue
    if (hasAskingInParts(sessionStore.getParts(msg.id))) return true
  }
  return false
})

// 由 AppLayout provide：右侧任务面板可见性 + 显示函数（面板隐藏时显示展开按钮）
const rightSidebarVisible = inject<Readonly<Ref<boolean>> | undefined>('rightSidebarVisible')
const showRightSidebar = inject<(() => void) | undefined>('showRightSidebar')

const hasMessages = computed(() => sessionStore.messages.length > 0)
const currentSession = computed(() => sessionStore.currentSession)
const isStreaming = computed(() => sessionStore.isStreaming)

/**
 * 记忆召回可见性标签（从 SSE MemoryRecalled 事件更新）。
 *
 * 仅在近期确实召回过记忆（lastMemoryRecall 非空）时显示「已召回 N 条记忆」轻量提示，
 * 让用户感知记忆系统是否在生效。0 条召回不显示（无记忆可召回不值得打扰）。
 */
const memoryRecallLabel = computed<string | null>(() => {
  const recall = sessionStore.lastMemoryRecall
  if (!recall || recall.count <= 0) return null
  return `已召回 ${recall.count} 条记忆`
})

/**
 * 本 session 最后一次聊天的开始时间：
 * 取消息列表中最后一条 UserMessage 的 createdAt，没有 UserMessage 时回退到 session.updatedAt。
 */
const lastChatStartedAt = computed<string | null>(() => {
  const msgs = sessionStore.messages
  for (let i = msgs.length - 1; i >= 0; i--) {
    if (msgs[i].type === MESSAGE_TYPE.USER) {
      return msgs[i].createdAt
    }
  }
  return currentSession.value?.updatedAt ?? null
})

const lastChatStartedLabel = computed<string>(() => {
  const iso = lastChatStartedAt.value
  return iso ? formatDateTime(iso) : ''
})

/** 右侧任务面板是否已隐藏（用于在 header 右侧显示展开按钮） */
const isRightSidebarHidden = computed<boolean>(() => rightSidebarVisible?.value === false)

function truncateTitle(title: string | undefined | null): string {
  if (!title) return '未命名会话'
  return title.length > TITLE_MAX_LENGTH ? title.slice(0, TITLE_MAX_LENGTH) + '...' : title
}

function getFullTitle(): string {
  return currentSession.value?.title || '未命名会话'
}

/**
 * 中间栏"更多"按钮下拉菜单：新建会话 + 归档当前会话 + 删除当前会话。
 *
 * 与左栏 session 项的竖三点菜单（归档/删除）功能一致，仅在顶部多一个"新建会话"。
 * 操作目标为当前会话（currentSession），二次确认与流式中禁用逻辑对齐 Sidebar.vue。
 */
const sessionMenuOptions: DropdownOption[] = [
  { label: '新建会话', key: 'new', icon: renderMenuIcon(AddOutline) },
  { label: '归档会话', key: 'archive', icon: renderMenuIcon(ArchiveOutline) },
  { label: '删除会话', key: 'delete', icon: renderMenuIcon(TrashOutline) }
]

/** NDropdown 选项图标渲染工厂（与 Sidebar.vue 的 renderMenuIcon 一致） */
function renderMenuIcon(icon: unknown): () => import('vue').VNodeChild {
  return () => h(NIcon, { size: 16 }, { default: () => h(icon as never) })
}

/** 新建会话（草稿）：复用当前工作区 ID */
function handleNewSession(): void {
  const wsId = workspaceStore.currentWorkspaceId
  if (!wsId) return
  sessionStore.createDraft(wsId)
  router.push({ name: 'sessions' })
}

/** 归档当前会话（带二次确认，流式传输中禁用） */
function handleArchiveCurrent(): void {
  const s = sessionStore.currentSession
  if (!s) return
  if (sessionStore.isStreaming) {
    message.warning('会话正在回复中，请等待完成后再归档')
    return
  }
  dialog.warning({
    title: '归档会话',
    content: `确定归档会话「${s.title || '未命名会话'}」？归档后将从会话列表移除，可在归档视图中查看。`,
    positiveText: '归档',
    negativeText: '取消',
    onPositiveClick: async () => {
      try {
        await sessionStore.archiveSession(s.id)
        message.success('已归档会话')
      } catch (e) {
        message.error(`归档失败：${e instanceof Error ? e.message : String(e)}`)
      }
    }
  })
}

/** 删除当前会话（带二次确认，流式传输中禁用） */
function handleDeleteCurrent(): void {
  const s = sessionStore.currentSession
  if (!s) return
  if (sessionStore.isStreaming) {
    message.warning('会话正在回复中，请等待完成后再删除')
    return
  }
  dialog.warning({
    title: '删除会话',
    content: `确定删除会话「${s.title || '未命名会话'}」？此操作不可撤销，会话历史将永久丢失。`,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      try {
        await sessionStore.removeSession(s.id)
        message.success('已删除会话')
      } catch (e) {
        message.error(`删除失败：${e instanceof Error ? e.message : String(e)}`)
      }
    }
  })
}

/** 菜单选择：按 key 派发到新建/归档/删除处理函数 */
function handleSessionMenuSelect(key: string | number): void {
  if (key === 'new') handleNewSession()
  else if (key === 'archive') handleArchiveCurrent()
  else if (key === 'delete') handleDeleteCurrent()
}

/**
 * 在系统文件管理器中打开当前工作区目录。
 * 走主进程 shell.openPath，路径取 workspace.cwd（SSOT）。
 */
async function handleOpenInFolder(): Promise<void> {
  // 打开的目录应以「当前会话所属工作区」为准，而非当前选中的工作区。
  // 同一会话列表可能跨多个 workspace，用当前工作区会打开错误目录。
  const sessionWsId = currentSession.value?.workspaceId
  const folderWorkspace = sessionWsId
    ? workspaceStore.workspaces.find((w) => w.id === sessionWsId) ?? workspaceStore.currentWorkspace
    : workspaceStore.currentWorkspace
  const cwd = folderWorkspace?.cwd
  if (!cwd) {
    message.warning('当前工作区未配置目录')
    return
  }
  try {
    await window.electronAPI?.openFile?.(cwd)
  } catch (e) {
    console.error('[SessionView] 打开工作区目录失败', e)
    message.error('打开工作区目录失败')
  }
}

/** 显示右侧任务面板（面板隐藏时点击展开按钮触发） */
function handleShowRightSidebar(): void {
  showRightSidebar?.()
}

/**
 * 当前会话的真实 sessionId 显示标签（草稿态不显示）。
 * 格式：`会话ID: <id>`，仅在后端已创建会话后展示。
 */
const sessionIdLabel = computed<string | null>(() => {
  const id = currentSession.value?.id
  return id ? `会话ID: ${id}` : null
})

/** 复制当前 sessionId 到剪贴板（仅复制 id 本身，不含前缀） */
const { copy } = useCopy()
async function handleCopySessionId(): Promise<void> {
  const id = currentSession.value?.id
  if (!id) return
  const ok = await copy('session-id', id)
  if (ok) {
    message.success('已复制 Session ID')
  } else {
    console.error('[SessionView] 复制 Session ID 失败')
    message.error('复制 Session ID 失败')
  }
}
</script>

<template>
  <div class="session-view" :class="{ 'has-messages': hasMessages }">
    <!-- 空状态：居中欢迎语 + 输入框（错误 banner 由 InputBar 内部渲染） -->
    <template v-if="!hasMessages">
      <div class="welcome-screen">
        <div class="welcome-content">
          <h1 class="welcome-title">今天要做些什么？</h1>
          <InputBar mode="centered" />
        </div>
      </div>
    </template>

    <!-- 有消息状态：顶部栏 + 消息列表 + 底部输入框 -->
    <template v-else>
      <div class="chat-header">
        <div class="header-left">
          <div class="session-info" :title="getFullTitle()">
            <NIcon :size="16" class="session-icon"><ChatbubblesOutline /></NIcon>
            <span class="header-title">{{ truncateTitle(currentSession?.title) }}</span>
            <NTag v-if="hasAsking" type="warning" size="small" :bordered="false" class="ask-badge">待确认</NTag>
            <!-- 最后一次聊天开始时间（无图标，纯文本） -->
            <span v-if="lastChatStartedLabel" class="session-time">{{ lastChatStartedLabel }}</span>
          </div>
          <NDropdown
            :options="sessionMenuOptions"
            :show-arrow="false"
            trigger="click"
            placement="bottom-end"
            @select="handleSessionMenuSelect"
          >
            <button class="header-btn" title="更多操作">
              <NIcon :size="16"><EllipsisHorizontal /></NIcon>
            </button>
          </NDropdown>
        </div>
        <div class="header-spacer" />
        <div class="header-right">
          <div v-if="isStreaming" class="streaming-indicator">
            <span class="streaming-dot"></span>
          </div>
          <!-- 当前 Session ID（点击复制，草稿态不显示） -->
          <NTooltip v-if="sessionIdLabel" placement="bottom" :delay="400">
            <template #trigger>
              <button
                class="session-id-btn"
                @click="handleCopySessionId"
              >
                <span class="session-id-label">{{ sessionIdLabel }}</span>
              </button>
            </template>
            点击复制会话ID
          </NTooltip>
          <!-- 在系统文件管理器中打开工作区目录 -->
          <NTooltip placement="bottom" :delay="400">
            <template #trigger>
              <button class="open-in-btn" @click="handleOpenInFolder">
                <NIcon :size="14" class="folder-icon"><FolderOpenOutline /></NIcon>
              </button>
            </template>
            在文件管理器中打开工作区目录
          </NTooltip>
          <!-- 右侧任务面板隐藏时显示的展开按钮 -->
          <NTooltip v-if="isRightSidebarHidden" placement="bottom" :delay="400">
            <template #trigger>
              <button class="header-btn" @click="handleShowRightSidebar">
                <svg width="16" height="16" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round">
                  <rect x="1.5" y="1.5" width="13" height="13" rx="2" />
                  <line x1="11" y1="1.5" x2="11" y2="14.5" />
                </svg>
              </button>
            </template>
            显示任务面板
          </NTooltip>
        </div>
      </div>
      <div class="chat-middle-row">
        <TurnNavigator :get-scroll-el="getScrollEl" @jump="handleJumpTurn" />
        <div class="chat-middle-main">
          <transition name="recall-fade">
            <div v-if="memoryRecallLabel" class="memory-recall-hint" :title="memoryRecallLabel">
              <NIcon :size="12" class="recall-icon"><Sparkles /></NIcon>
              <span>{{ memoryRecallLabel }}</span>
            </div>
          </transition>
          <MessageList ref="messageListRef" />
        </div>
      </div>
      <div class="input-bottom-wrapper">
        <InputBar mode="bottom" />
      </div>
    </template>
  </div>
</template>

<style scoped>
.session-view {
  display: flex;
  flex-direction: column;
  height: 100%;
  flex: 1;
  min-height: 0;
  /* 沿用卡片背景：背景图启用时随 --card-bg 半透明透出窗口背景图 */
  background-color: var(--card-bg);
}

/* 浅色主题由 --card-bg 自动适配，无需单独覆盖 */

/* 空状态：全屏居中 */
.welcome-screen {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--spacing-2xl);
}

.welcome-content {
  display: flex;
  flex-direction: column;
  align-items: center;
  width: 100%;
  max-width: 800px;
}

.welcome-title {
  font-size: var(--font-size-2xl);
  font-weight: 500;
  color: var(--text-primary);
  letter-spacing: -0.02em;
  margin-bottom: var(--spacing-2xl);
  text-align: center;
}

/* 有消息状态 */
.chat-header {
  height: 44px;
  display: flex;
  align-items: center;
  padding: 0 var(--spacing-md);
  flex-shrink: 0;
  gap: var(--spacing-sm);
}

.header-left {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.session-info {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 4px 8px;
  border-radius: var(--radius-sm);
}

.session-icon {
  color: var(--text-secondary);
}

.header-title {
  font-size: var(--font-size-sm);
  font-weight: 600;
  color: var(--text-primary);
  max-width: 160px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* asking 态"待确认"标签 */
.ask-badge {
  margin-left: 2px;
  flex-shrink: 0;
}

.session-time {
  color: var(--text-quaternary);
  margin-left: 6px;
  font-size: var(--font-size-xs);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.header-btn {
  width: 28px;
  height: 28px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm);
  color: var(--text-tertiary);
  transition: all var(--transition-fast);
}

.header-btn:hover {
  color: var(--text-primary);
  background-color: var(--bg-hover);
}

/* 中间弹性占位，把右侧按钮推到 header 最右 */
.header-spacer {
  flex: 1;
  min-width: 0;
}

.open-in-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: var(--radius-sm);
  color: var(--text-secondary);
  transition: all var(--transition-fast);
}

.open-in-btn:hover {
  background-color: var(--bg-hover);
  color: var(--text-primary);
}

.folder-icon {
  color: #fbbf24;
}

/* 当前 Session ID 显示按钮（点击复制） */
.session-id-btn {
  display: flex;
  align-items: center;
  height: 28px;
  padding: 0 10px;
  border-radius: var(--radius-sm);
  color: var(--text-tertiary);
  transition: all var(--transition-fast);
  cursor: pointer;
}

.session-id-btn:hover {
  color: var(--text-primary);
  background-color: var(--bg-hover);
}

.session-id-label {
  font-size: var(--font-size-xs);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  user-select: none;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.streaming-indicator {
  display: flex;
  align-items: center;
}

.streaming-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background-color: var(--color-primary);
  animation: pulse 1.5s ease-in-out infinite;
}

.input-bottom-wrapper {
  padding: 8px 20px 16px;
  background-color: var(--card-bg);
}

.input-bottom-wrapper :deep(.input-bar-container) {
  max-width: 800px;
  margin: 0 auto;
}

@keyframes pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.4; }
}

/* ============ 中间区域：TurnNavigator 左列 + MessageList 右列 ============ */
.chat-middle-row {
  /* 占满 header 与底部输入框之间的垂直空间（session-view 为 column 布局） */
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: row;
  align-items: stretch;
  /* 左右 20px 与 header padding / input-bottom-wrapper padding 视觉对齐：
     TurnNavigator 的 28px + 主列左右各 20px 保证消息内容区不变形 */
  padding: 0 20px 0 8px;
}

.chat-middle-main {
  /* 主列占满剩余空间；min-width:0 配合 MessageList 的 max-width:800px，
     让内部 messages-container 仍能正常居中，不受 TurnNavigator 列宽影响。
     margin-left 作为 TurnNavigator（28px 固定宽）与主列之间的视觉间隔。 */
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  margin-left: 8px;
}

/* 记忆召回可见性提示：悬浮在消息区顶部居中的轻量 chip */
.memory-recall-hint {
  align-self: center;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin: 10px 0 2px;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  color: var(--text-color-2);
  background: var(--tag-color);
  opacity: 0.85;
  user-select: none;
}

.memory-recall-hint .recall-icon {
  color: var(--primary-color);
}

.recall-fade-enter-active,
.recall-fade-leave-active {
  transition: opacity 0.25s ease;
}

.recall-fade-enter-from,
.recall-fade-leave-to {
  opacity: 0;
}
</style>
