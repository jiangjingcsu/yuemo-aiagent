<!--
  自绘标题栏：Codex++ 风格
  - 38px 高度，参考截图：侧边栏切换+前进后退 + 菜单占位 + 版本信息 + 窗口控制
  - 可拖拽区域在中间空白处（-webkit-app-region: drag）
  - 左侧：侧边栏切换按钮（点击折叠/展开 Sidebar）+ 后退/前进（router.back/forward）
  - 中左：文件/编辑/视图/帮助 菜单项（视觉占位） + 工具入口（跳转 /tools）
  - 右侧：连接状态绿点 + 应用名 + 版本号 + 最小化/最大化/关闭
-->
<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { NIcon, NTooltip, useMessage } from 'naive-ui'
import {
  ChevronBackOutline,
  ChevronForwardOutline,
  CloseOutline,
  LogoGithub
} from '@vicons/ionicons5'
import { useSettingsStore } from '@renderer/stores/settings'

const APP_VERSION = '0.1.0'
const APP_NAME = 'Yuemo'

/** 项目 GitHub 主页地址 */
const PROJECT_REPO_URL = 'https://github.com/jiangjingcsu/yuemo-aiagent'

const settingsStore = useSettingsStore()
const message = useMessage()
const router = useRouter()

// 侧边栏可见性，通过 v-model 与父组件双向绑定
const props = defineProps<{
  sidebarVisible: boolean
}>()

const emit = defineEmits<{
  (e: 'toggle-sidebar'): void
}>()

const isMaximized = ref(false)

onMounted(() => {
  if (window.electronAPI?.onMaximizeChange) {
    window.electronAPI.onMaximizeChange((maximized) => {
      isMaximized.value = maximized
    })
  }
})

function handleMinimize(): void {
  window.electronAPI?.minimizeWindow?.()
}

function handleMaximizeToggle(): void {
  window.electronAPI?.toggleMaximizeWindow?.()
}

function handleClose(): void {
  window.electronAPI?.closeWindow?.()
}

function handleMenuClick(name: string): void {
  message.info(`${name} 功能开发中`)
}

/** 跳转到工具页 */
function handleOpenTools(): void {
  router.push('/tools')
}

function handleToggleSidebar(): void {
  emit('toggle-sidebar')
}

/** 后退（router.back），无历史时忽略 */
function handleNavigateBack(): void {
  router.back()
}

/** 前进（router.forward），无历史时忽略 */
function handleNavigateForward(): void {
  router.forward()
}

/** 用系统默认浏览器打开项目 GitHub 主页（走主进程 shell.openExternal） */
async function handleOpenProjectRepo(): Promise<void> {
  try {
    await window.electronAPI?.openExternalUrl?.(PROJECT_REPO_URL)
  } catch (e) {
    console.error('[TitleBar] 打开项目 GitHub 主页失败', e)
    message.error('打开项目主页失败')
  }
}

/** 在系统文件管理器中打开本应用数据存储目录（~/.yuemoagent） */
async function handleOpenHomeDirectory(): Promise<void> {
  console.log('[TitleBar] 点击打开应用数据目录按钮')
  console.log('[TitleBar] window.electronAPI 存在:', !!window.electronAPI)
  console.log('[TitleBar] openHomeDirectory 方法存在:', !!window.electronAPI?.openHomeDirectory)
  if (!window.electronAPI?.openHomeDirectory) {
    console.error('[TitleBar] electronAPI.openHomeDirectory 未注册——请确认已重启 dev server（主进程和 preload 不支持热更新）')
    message.error('openHomeDirectory 未注册，请重启 dev server')
    return
  }
  try {
    await window.electronAPI.openHomeDirectory()
    console.log('[TitleBar] openHomeDirectory 调用完成')
  } catch (e) {
    console.error('[TitleBar] openHomeDirectory 调用异常:', e)
    message.error('打开应用数据目录失败：' + (e as Error).message)
  }
}
</script>

<template>
  <div class="title-bar">
    <!-- 左侧：侧边栏切换 + 后退/前进 -->
    <div class="titlebar-left no-drag">
      <NTooltip placement="bottom" :delay="400">
        <template #trigger>
          <button
            class="nav-btn"
            :class="{ active: props.sidebarVisible }"
            @click="handleToggleSidebar"
          >
            <svg width="16" height="16" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round">
              <rect x="1.5" y="1.5" width="13" height="13" rx="2" />
              <line x1="11" y1="1.5" x2="11" y2="14.5" />
            </svg>
          </button>
        </template>
        {{ props.sidebarVisible ? '隐藏侧边栏' : '显示侧边栏' }}
      </NTooltip>
      <NTooltip placement="bottom" :delay="400">
        <template #trigger>
          <button class="nav-btn" @click="handleNavigateBack">
            <NIcon :size="18"><ChevronBackOutline /></NIcon>
          </button>
        </template>
        后退
      </NTooltip>
      <NTooltip placement="bottom" :delay="400">
        <template #trigger>
          <button class="nav-btn" @click="handleNavigateForward">
            <NIcon :size="18"><ChevronForwardOutline /></NIcon>
          </button>
        </template>
        前进
      </NTooltip>
    </div>

    <!-- 中左：菜单占位 -->
    <div class="menu-bar no-drag">
      <button class="menu-item" @click="handleMenuClick('文件')">文件</button>
      <button class="menu-item" @click="handleMenuClick('编辑')">编辑</button>
      <button class="menu-item" @click="handleMenuClick('视图')">视图</button>
      <button class="menu-item" @click="handleMenuClick('帮助')">帮助</button>
      <button class="menu-item" @click="handleOpenTools">工具</button>
    </div>

    <!-- 中间拖拽区 -->
    <div class="drag-region" />

    <!-- 右侧：状态+版本+窗口控制 -->
    <div class="titlebar-right no-drag">
      <!-- 打开项目 GitHub 主页：GitHub 标识，点击在系统默认浏览器打开 -->
      <NTooltip placement="bottom" :delay="400">
        <template #trigger>
          <button class="home-btn" @click="handleOpenProjectRepo">
            <NIcon :size="16"><LogoGithub /></NIcon>
          </button>
        </template>
        项目 GitHub 主页
      </NTooltip>
      <!-- 打开应用数据目录（~/.yuemoagent）：打开的文件夹内嵌房屋符号 -->
      <NTooltip placement="bottom" :delay="400">
        <template #trigger>
          <button class="home-btn" @click="handleOpenHomeDirectory">
            <svg
              width="18"
              height="18"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="1.6"
              stroke-linecap="round"
              stroke-linejoin="round"
            >
              <!-- 打开的文件夹外轮廓 -->
              <path d="M3 7l2-3h5l2 2h7a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V7z" />
              <path d="M3 9h18" />
              <!-- 内嵌房屋符号，表示"主目录/家目录" -->
              <path d="M9 19v-5l3-2.5 3 2.5v5" />
              <path d="M11.5 19v-2.5h1V19" />
            </svg>
          </button>
        </template>
        打开应用数据目录（~/.yuemoagent）
      </NTooltip>
      <div class="app-status">
        <span
          class="status-dot"
          :class="{
            'dot-connected': settingsStore.connectionStatus === 'connected',
            'dot-disconnected': settingsStore.connectionStatus === 'disconnected',
            'dot-checking': settingsStore.connectionStatus === 'checking'
          }"
        />
        <span class="app-name">{{ APP_NAME }}</span>
        <span class="app-version">{{ APP_VERSION }}</span>
      </div>
      <div class="window-controls">
        <NTooltip placement="bottom" :delay="600">
          <template #trigger>
            <button class="control-btn" @click="handleMinimize">
              <!-- Win10/11 经典最小化图标：底部一条短线 -->
              <svg width="10" height="10" viewBox="0 0 10 10" fill="none" stroke="currentColor" stroke-width="1" stroke-linecap="square">
                <line x1="1" y1="9" x2="9" y2="9" />
              </svg>
            </button>
          </template>
          最小化
        </NTooltip>
        <NTooltip placement="bottom" :delay="600">
          <template #trigger>
            <button class="control-btn" @click="handleMaximizeToggle">
              <!-- Win10/11 经典样式：未最大化=单个方框；已最大化=两个重叠方框（还原） -->
              <svg v-if="!isMaximized" width="10" height="10" viewBox="0 0 10 10" fill="none" stroke="currentColor" stroke-width="1">
                <rect x="1" y="1" width="8" height="8" />
              </svg>
              <svg v-else width="10" height="10" viewBox="0 0 10 10" fill="none" stroke="currentColor" stroke-width="1">
                <rect x="2.5" y="0.5" width="7" height="7" />
                <rect x="0.5" y="2.5" width="7" height="7" fill="var(--bg-sidebar)" />
                <rect x="0.5" y="2.5" width="7" height="7" />
              </svg>
            </button>
          </template>
          {{ isMaximized ? '还原' : '最大化' }}
        </NTooltip>
        <NTooltip placement="bottom" :delay="600">
          <template #trigger>
            <button class="control-btn close-btn" @click="handleClose">
              <NIcon :size="14"><CloseOutline /></NIcon>
            </button>
          </template>
          关闭
        </NTooltip>
      </div>
    </div>
  </div>
</template>

<style scoped>
.title-bar {
  height: var(--titlebar-height);
  display: flex;
  align-items: center;
  flex-shrink: 0;
  background-color: var(--bg-sidebar);
  position: relative;
  z-index: 100;
  padding: 0 4px;
  user-select: none;
}

/* 不可拖拽区域 */
.no-drag {
  -webkit-app-region: no-drag;
}

/* 拖拽区域 */
.drag-region {
  flex: 1;
  height: 100%;
  -webkit-app-region: drag;
}

/* 左侧区域 */
.titlebar-left {
  display: flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
}

.nav-btn {
  width: 30px;
  height: 28px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm);
  color: var(--text-secondary);
  transition: all var(--transition-fast);
}

.nav-btn:hover {
  background-color: var(--bg-hover);
  color: var(--text-primary);
}

.nav-btn.active {
  color: var(--color-primary);
  background-color: var(--color-primary-bg);
}

/* 菜单栏 */
.menu-bar {
  display: flex;
  align-items: center;
  gap: 1px;
  padding-left: 4px;
  flex-shrink: 0;
}

.menu-item {
  padding: 4px 10px;
  font-size: var(--font-size-sm);
  color: var(--text-secondary);
  border-radius: var(--radius-sm);
  transition: all var(--transition-fast);
  white-space: nowrap;
}

.menu-item:hover {
  background-color: var(--bg-hover);
  color: var(--text-primary);
}

/* 右侧区域 */
.titlebar-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

/* 打开主目录按钮 */
.home-btn {
  width: 28px;
  height: 28px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm);
  color: var(--text-secondary);
  transition: all var(--transition-fast);
}

.home-btn:hover {
  background-color: var(--bg-hover);
  color: var(--text-primary);
}

.app-status {
  display: flex;
  align-items: center;
  gap: 6px;
  padding-right: 8px;
}

.status-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
}

.dot-connected {
  background-color: #22c55e;
  box-shadow: 0 0 6px rgba(34, 197, 94, 0.5);
}

.dot-disconnected {
  background-color: var(--color-error);
  box-shadow: 0 0 6px rgba(239, 68, 68, 0.3);
}

.dot-checking {
  background-color: var(--text-quaternary);
  animation: pulse 1.5s ease-in-out infinite;
}

.app-name {
  font-size: var(--font-size-sm);
  font-weight: 500;
  color: var(--text-primary);
  letter-spacing: -0.01em;
}

.app-version {
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  font-variant-numeric: tabular-nums;
}

/* 窗口控制按钮 */
.window-controls {
  display: flex;
  align-items: center;
  height: 100%;
}

.control-btn {
  width: 46px;
  height: var(--titlebar-height);
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--text-tertiary);
  transition: all var(--transition-fast);
}

.control-btn:hover {
  background-color: var(--bg-hover);
  color: var(--text-primary);
}

.close-btn:hover {
  background-color: #e81123;
  color: #ffffff;
}

@keyframes pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.4; }
}
</style>
