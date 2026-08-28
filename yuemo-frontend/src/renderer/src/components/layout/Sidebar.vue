<!--
  左侧栏：Codex++ 风格
  - 顶部导航：新对话、搜索、已安排（占位）、插件（占位）
  - 中间：按工作区分组的会话列表（后台流式会话显示脉动指示点）
  - 底部：设置按钮 + 主题切换
-->
<script setup lang="ts">
import { computed, ref, h, inject } from 'vue'
import { useRouter } from 'vue-router'
import { NIcon, NSpin, NTooltip, NDropdown, type DropdownOption, useMessage, useDialog } from 'naive-ui'
import {
  AddOutline,
  SearchOutline,
  TimeOutline,
  AppsOutline,
  FolderOutline,
  ChevronDownOutline,
  ChevronForwardOutline,
  SettingsOutline,
  MoonOutline,
  SunnyOutline,
  TrashOutline,
  ArchiveOutline,
  ArrowBackOutline,
  ArrowUndoOutline,
  EllipsisHorizontal,
  ListOutline
} from '@vicons/ionicons5'
import DocumentTree from '@renderer/components/workspace/DocumentTree.vue'
import { useSessionStore } from '@renderer/stores/session'
import { useSettingsStore, type ThemeMode } from '@renderer/stores/settings'
import { useWorkspaceStore } from '@renderer/stores/workspace'
import { useFilePreviewStore } from '@renderer/stores/file-preview'
import { useVoiceInput } from '@renderer/composables/useVoiceInput'
import type { SessionSummary } from '@renderer/types/session'

const router = useRouter()
const sessionStore = useSessionStore()
const settingsStore = useSettingsStore()
const workspaceStore = useWorkspaceStore()
const filePreviewStore = useFilePreviewStore()
const message = useMessage()
const dialog = useDialog()
/** 语音输入模块级单例（读取 voiceMode 判断是否处于语音对话，语音激活时锁定当前会话） */
const { voiceMode } = useVoiceInput()
/** 显示右边栏的入口函数（由 AppLayout provide） */
const showRightSidebar = inject<() => void>('showRightSidebar', () => {})

/**
 * 会话项竖三点下拉菜单：归档、删除对话。
 * 复用 Sidebar 既有的 handleArchiveSession / handleDeleteSession（含二次确认 + 流式中禁用）。
 * 后续如需扩展（导出、置顶等），在此数组追加即可。
 */
const sessionMenuOptions: DropdownOption[] = [
  { label: '归档会话', key: 'archive', icon: renderMenuIcon(ArchiveOutline) },
  { label: '删除会话', key: 'delete', icon: renderMenuIcon(TrashOutline) }
]

/**
 * 工作区竖三点下拉菜单：删除工作区。
 * 后续如需扩展（重命名、设置等），在此数组追加即可。
 */
const workspaceMenuOptions: DropdownOption[] = [
  { label: '删除工作区', key: 'delete', icon: renderMenuIcon(TrashOutline) }
]

/** NDropdown 选项图标渲染工厂 */
function renderMenuIcon(icon: unknown): () => import('vue').VNodeChild {
  return () => h(NIcon, { size: 16 }, { default: () => h(icon as never) })
}

/** 竖三点菜单选择：按 key 派发到归档/删除处理函数 */
function handleSessionMenuSelect(key: string | number, session: SessionSummary): void {
  if (key === 'archive') {
    handleArchiveSession(session)
  } else if (key === 'delete') {
    handleDeleteSession(session)
  }
}

/** 工作区菜单选择：按 key 派发 */
function handleWorkspaceMenuSelect(key: string | number, workspaceId: string): void {
  if (key === 'delete') {
    handleDeleteWorkspace(workspaceId)
  }
}

/** 删除工作区（带二次确认，需先清空该工作区下的会话） */
function handleDeleteWorkspace(workspaceId: string): void {
  const ws = workspaceStore.workspaces.find((w) => w.id === workspaceId)
  const wsName = ws?.name ?? workspaceId
  const sessionCount = sessionStore.sessions.filter((s) => s.workspaceId === workspaceId).length
  const content = sessionCount > 0
    ? `确定删除工作区「${wsName}」？该工作区下还有 ${sessionCount} 个会话，删除后会话历史将永久丢失。此操作不可撤销。`
    : `确定删除工作区「${wsName}」？此操作不可撤销。`
  dialog.warning({
    title: '删除工作区',
    content,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      try {
        await workspaceStore.removeWorkspace(workspaceId)
        // 重载会话列表：被删 workspace 已从 workspaces 移除，loadSessions 会跳过它，
        // 避免该 workspace 下的会话残留为孤儿（resolveWorkspaceName 会回退显示 workspaceId）
        await sessionStore.loadSessions()
        message.success('已删除工作区')
      } catch (e) {
        message.error(`删除失败：${e instanceof Error ? e.message : String(e)}`)
      }
    }
  })
}

/** 文档视图：当前正在浏览文档树的工作区 ID（null 表示会话列表视图） */
const docViewWorkspaceId = ref<string | null>(null)

/** 工作区菜单显示状态（按工作区隔离，key 为 workspaceId） */
const workspaceMenuOpenId = ref<string | null>(null)

/** 进入文档视图：整个会话列表区域切换为该工作区的文件树 */
function handleOpenDocView(workspaceId: string): void {
  docViewWorkspaceId.value = workspaceId
}

/** 退出文档视图：返回会话列表 */
function handleCloseDocView(): void {
  docViewWorkspaceId.value = null
}

/** 文档树点击文件：在右边栏打开 FilePreview 公用组件 + 确保右边栏可见（左边栏保持文档视图） */
function handleDocSelect(filePath: string): void {
  filePreviewStore.openFile(filePath)
  showRightSidebar()
}

/** 按 workspaceId 查找工作区 cwd（用于文档树加载） */
function resolveWorkspaceCwd(workspaceId: string): string | null {
  if (!workspaceId) return null
  return workspaceStore.workspaces.find((w) => w.id === workspaceId)?.cwd ?? null
}

/** 按 workspaceId 分组的会话 */
interface SessionGroup {
  workspaceId: string
  label: string
  sessions: SessionSummary[]
}

/** 按工作区分组的会话列表（支持本地搜索过滤） */
const groupedSessions = computed<SessionGroup[]>(() => {
  const query = searchQuery.value.trim().toLowerCase()
  // 按工作区 ID 分组
  const map = new Map<string, SessionSummary[]>()
  for (const s of sessionStore.sessions) {
    // 搜索过滤：按 title 匹配（title 可为 null，空标题视为空串）
    if (query && !(s.title ?? '').toLowerCase().includes(query)) continue
    const wsId = s.workspaceId || ''
    if (!map.has(wsId)) {
      map.set(wsId, [])
    }
    map.get(wsId)!.push(s)
  }
  // 转为数组，并查找工作区名称
  return Array.from(map.entries()).map(([workspaceId, sessions]) => ({
    workspaceId,
    label: resolveWorkspaceName(workspaceId),
    sessions
  }))
})

/** 从 workspaceStore 查找匹配 id 的工作区名称，找不到时回退到工作区 ID */
function resolveWorkspaceName(workspaceId: string): string {
  if (!workspaceId) return '未知工作区'
  const ws = workspaceStore.workspaces.find((w) => w.id === workspaceId)
  return ws?.name ?? workspaceId
}

const TITLE_MAX_LENGTH = 10

const activeSessionId = computed(() => sessionStore.currentSessionId)
const searchMode = ref(false)
const searchQuery = ref('')
const collapsedGroups = ref<Set<string>>(new Set())

/**
 * 视图模式：'active' 显示活跃会话列表，'archived' 显示归档会话列表。
 *
 * 归档视图按工作区分组（与活跃列表一致），归档不可逆（后端无 unarchive），
 * 归档项只能删除。切到归档视图时按需懒加载归档列表。
 */
const viewMode = ref<'active' | 'archived'>('active')

/** 归档视图按工作区分组的会话列表 */
const groupedArchivedSessions = computed<SessionGroup[]>(() => {
  const query = searchQuery.value.trim().toLowerCase()
  const map = new Map<string, SessionSummary[]>()
  for (const s of sessionStore.archivedSessions) {
    if (query && !(s.title ?? '').toLowerCase().includes(query)) continue
    const wsId = s.workspaceId || ''
    if (!map.has(wsId)) {
      map.set(wsId, [])
    }
    map.get(wsId)!.push(s)
  }
  return Array.from(map.entries()).map(([workspaceId, sessions]) => ({
    workspaceId,
    label: resolveWorkspaceName(workspaceId),
    sessions
  }))
})

function truncateTitle(title: string | undefined | null): string {
  if (!title) return '未命名会话'
  return title.length > TITLE_MAX_LENGTH ? title.slice(0, TITLE_MAX_LENGTH) + '...' : title
}

function isGroupCollapsed(workspaceId: string): boolean {
  return collapsedGroups.value.has(workspaceId)
}

function toggleGroup(workspaceId: string): void {
  const next = new Set(collapsedGroups.value)
  if (next.has(workspaceId)) {
    next.delete(workspaceId)
  } else {
    next.add(workspaceId)
  }
  collapsedGroups.value = next
}

/** 选择会话：加载详情 + 订阅 SSE 事件流 */
async function handleSelectSession(id: string): Promise<void> {
  // 语音对话激活期间锁定当前会话，禁止切换（语音转写/播报绑定当前激活会话）
  if (voiceMode.value) {
    message.warning('语音对话进行中，请先关闭语音后再切换会话')
    return
  }
  await sessionStore.selectSession(id)
  router.push({ name: 'sessions' })
}

/** 删除会话（带二次确认，流式传输中禁用） */
function handleDeleteSession(s: SessionSummary): void {
  // 流式传输中不允许删除（避免 SSE 中断导致状态错乱）
  if (isSessionStreaming(s.id)) {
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

/**
 * 归档会话（带二次确认，流式传输中禁用）。
 *
 * 归档后从活跃列表移除，可在归档视图中查看。归档可恢复（unarchive）。
 */
function handleArchiveSession(s: SessionSummary): void {
  if (isSessionStreaming(s.id)) {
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

/**
 * 恢复归档会话（带二次确认）。
 *
 * 恢复后从归档列表移除，重新出现在活跃会话列表中。
 */
function handleUnarchiveSession(s: SessionSummary): void {
  dialog.warning({
    title: '恢复会话',
    content: `确定恢复会话「${s.title || '未命名会话'}」？恢复后将重新出现在会话列表中。`,
    positiveText: '恢复',
    negativeText: '取消',
    onPositiveClick: async () => {
      try {
        await sessionStore.unarchiveSession(s.id)
        message.success('已恢复会话')
      } catch (e) {
        message.error(`恢复失败：${e instanceof Error ? e.message : String(e)}`)
      }
    }
  })
}

/** 切换到归档视图（按需懒加载归档列表） */
async function handleSwitchToArchived(): Promise<void> {
  viewMode.value = 'archived'
  if (sessionStore.archivedSessions.length === 0) {
    try {
      await sessionStore.loadArchivedSessions()
    } catch (e) {
      message.error(`加载归档列表失败：${e instanceof Error ? e.message : String(e)}`)
    }
  }
}

/** 切换回活跃会话视图 */
function handleBackToActive(): void {
  viewMode.value = 'active'
}

/** 新建会话（草稿）
 *
 * @param workspaceId 指定工作区 ID；不传时使用当前工作区 ID
 */
function handleNewSession(workspaceId?: string | null): void {
  // 语音对话激活期间锁定当前会话，禁止新建会话（新建会切换当前激活会话）
  if (voiceMode.value) {
    message.warning('语音对话进行中，请先关闭语音后再新建会话')
    return
  }
  const wsId = workspaceId ?? workspaceStore.currentWorkspaceId
  if (!wsId) return
  sessionStore.createDraft(wsId)
  router.push({ name: 'sessions' })
}

/** 判断会话是否正在后台流式传输 */
function isSessionStreaming(id: string): boolean {
  return sessionStore.getSessionStreamStatus(id) === 'streaming'
}

function handleSearchClick(): void {
  searchMode.value = !searchMode.value
  if (!searchMode.value) {
    searchQuery.value = ''
  }
}

function handlePlaceholderClick(): void {
  message.info('敬请期待')
}

function handleGoSettings(): void {
  router.push({ name: 'settings' })
}

/** 浅色/深色交替切换：点击切换为当前生效主题的相反项 */
function toggleTheme(): void {
  const next: ThemeMode = settingsStore.resolvedTheme === 'dark' ? 'light' : 'dark'
  settingsStore.setTheme(next)
}

/** 当前主题图标（深色显示月亮，浅色显示太阳） */
const currentThemeIcon = computed(() =>
  settingsStore.resolvedTheme === 'dark' ? MoonOutline : SunnyOutline
)

/** 切换按钮 tooltip 文案 */
const themeTooltip = computed(() =>
  settingsStore.resolvedTheme === 'dark' ? '深色（点击切浅色）' : '浅色（点击切深色）'
)
</script>

<template>
  <aside class="sidebar">
    <!-- 顶部导航区 -->
    <div class="nav-section">
      <NTooltip placement="bottom">
        <template #trigger>
          <button class="nav-btn" @click="handleNewSession(null)">
            <NIcon :size="20"><AddOutline /></NIcon>
          </button>
        </template>
        新对话
      </NTooltip>
      <NTooltip placement="bottom">
        <template #trigger>
          <button class="nav-btn" :class="{ active: searchMode }" @click="handleSearchClick">
            <NIcon :size="20"><SearchOutline /></NIcon>
          </button>
        </template>
        搜索
      </NTooltip>
      <NTooltip placement="bottom">
        <template #trigger>
          <button
            class="nav-btn"
            :class="{ active: viewMode === 'archived' }"
            @click="handleSwitchToArchived"
          >
            <NIcon :size="20"><ArchiveOutline /></NIcon>
          </button>
        </template>
        归档
      </NTooltip>
      <NTooltip placement="bottom">
        <template #trigger>
          <button class="nav-btn" @click="handlePlaceholderClick">
            <NIcon :size="20"><TimeOutline /></NIcon>
          </button>
        </template>
        已安排（敬请期待）
      </NTooltip>
      <NTooltip placement="bottom">
        <template #trigger>
          <button class="nav-btn" @click="handlePlaceholderClick">
            <NIcon :size="20"><AppsOutline /></NIcon>
          </button>
        </template>
        插件（敬请期待）
      </NTooltip>
    </div>

    <!-- 搜索框（展开时显示） -->
    <div v-if="searchMode" class="search-box">
      <NIcon :size="14" class="search-icon"><SearchOutline /></NIcon>
      <input
        v-model="searchQuery"
        type="text"
        placeholder="搜索会话..."
        class="search-input"
      />
    </div>

    <!-- 会话列表 / 文档视图 -->
    <div class="session-list">
      <!-- 文档视图：点击文档按钮后，整个列表区替换为文件树 -->
      <template v-if="docViewWorkspaceId">
        <div class="doc-view-header">
          <button class="back-btn" @click="handleCloseDocView">
            <NIcon :size="16"><ArrowBackOutline /></NIcon>
            <span>返回项目列表</span>
          </button>
        </div>
        <div class="doc-view-content">
          <DocumentTree
            v-if="resolveWorkspaceCwd(docViewWorkspaceId)"
            :cwd="resolveWorkspaceCwd(docViewWorkspaceId)!"
            variant="inline"
            @select="handleDocSelect"
          />
          <div v-else class="no-cwd-tip">该工作区未配置目录</div>
        </div>
      </template>

      <!-- 归档视图 -->
      <template v-else-if="viewMode === 'archived'">
        <div class="archived-header">
          <button class="back-btn" @click="handleBackToActive">
            <NIcon :size="16"><ArrowBackOutline /></NIcon>
            <span>返回会话列表</span>
          </button>
        </div>
        <NSpin v-if="sessionStore.archivedListLoading" size="small" class="loading-spin" />
        <template v-else>
          <div
            v-for="group in groupedArchivedSessions"
            :key="group.workspaceId"
            class="session-group"
          >
            <div class="group-header">
              <div class="group-info">
                <NIcon :size="18" class="group-icon"><FolderOutline /></NIcon>
                <span class="group-label">{{ group.label }}</span>
                <span class="group-count">{{ group.sessions.length }}</span>
              </div>
            </div>
            <div class="session-items">
              <div
                v-for="s in group.sessions"
                :key="s.id"
                class="session-item archived"
                :class="{ active: s.id === activeSessionId }"
                @click="handleSelectSession(s.id)"
              >
                <span class="session-title" :title="s.title || '未命名会话'">
                  {{ truncateTitle(s.title) }}
                </span>
                <button
                  class="unarchive-btn"
                  title="恢复会话"
                  @click.stop="handleUnarchiveSession(s)"
                >
                  <NIcon :size="14"><ArrowUndoOutline /></NIcon>
                </button>
                <button
                  class="delete-btn"
                  title="永久删除"
                  @click.stop="handleDeleteSession(s)"
                >
                  <NIcon :size="14"><TrashOutline /></NIcon>
                </button>
              </div>
            </div>
          </div>
          <!-- 归档空状态 -->
          <div v-if="groupedArchivedSessions.length === 0" class="empty-state">
            <p class="empty-text">暂无归档会话</p>
            <button class="empty-add-btn" @click="handleBackToActive">
              <NIcon :size="18"><ArrowBackOutline /></NIcon>
              <span>返回会话列表</span>
            </button>
          </div>
        </template>
      </template>

      <!-- 活跃会话视图 -->
      <template v-else>
        <NSpin v-if="sessionStore.listLoading" size="small" class="loading-spin" />
        <template v-else>
          <div
            v-for="group in groupedSessions"
            :key="group.workspaceId"
            class="session-group"
          >
            <!-- 工作区标题行 -->
            <div class="group-header">
              <div
                class="group-header-inner"
                :class="{ 'actions-visible': workspaceMenuOpenId === group.workspaceId }"
                @click="toggleGroup(group.workspaceId)"
              >
                <div class="group-info">
                  <!-- 图标区：下拉箭头和文件夹图标重叠放置，通过opacity切换 -->
                  <div class="group-icon-wrapper">
                    <NIcon :size="14" class="group-toggle-icon">
                      <ChevronDownOutline v-if="!isGroupCollapsed(group.workspaceId)" />
                      <ChevronForwardOutline v-else />
                    </NIcon>
                    <NIcon :size="18" class="folder-icon"><FolderOutline /></NIcon>
                  </div>
                  <span class="group-label">{{ group.label }}</span>
                </div>
                <!-- 右侧按钮区：仅悬停时显示 -->
                <div class="group-actions">
                  <span class="group-count-badge">{{ group.sessions.length }}</span>
                  <!-- 文档管理按钮：点击切换到文档视图 -->
                  <button
                    class="action-btn doc-btn"
                    title="文档管理"
                    @click.stop="handleOpenDocView(group.workspaceId)"
                  >
                    <NIcon :size="14"><ListOutline /></NIcon>
                  </button>
                  <!-- 工作区更多菜单 -->
                  <NDropdown
                    :options="workspaceMenuOptions"
                    :show-arrow="false"
                    trigger="click"
                    placement="bottom-end"
                    @update:show="(v: boolean) => (workspaceMenuOpenId = v ? group.workspaceId : null)"
                    @select="(key: string | number) => handleWorkspaceMenuSelect(key, group.workspaceId)"
                  >
                    <button
                      class="action-btn ws-more-btn"
                      title="更多操作"
                      @click.stop
                    >
                      <NIcon :size="14"><EllipsisHorizontal /></NIcon>
                    </button>
                  </NDropdown>
                  <button class="action-btn add-btn" @click.stop="handleNewSession(group.workspaceId)" title="新建会话">
                    <NIcon :size="16"><AddOutline /></NIcon>
                  </button>
                </div>
              </div>
            </div>
            <!-- 会话项 -->
            <div v-show="!isGroupCollapsed(group.workspaceId)" class="session-items">
              <div
                v-for="s in group.sessions"
                :key="s.id"
                class="session-item"
                :class="{ active: s.id === activeSessionId }"
                @click="handleSelectSession(s.id)"
              >
                <span class="session-title" :title="s.title || '未命名会话'">
                  {{ truncateTitle(s.title) }}
                </span>
                <span v-if="isSessionStreaming(s.id)" class="streaming-dot-sm" title="正在回复..."></span>
                <!-- 竖三点按钮：下拉菜单含归档、删除会话（流式传输中隐藏） -->
                <NDropdown
                  v-else
                  :options="sessionMenuOptions"
                  :show-arrow="false"
                  trigger="click"
                  placement="bottom-end"
                  @select="(key: string | number) => handleSessionMenuSelect(key, s)"
                >
                  <button
                    class="more-btn"
                    title="更多操作"
                    @click.stop
                  >
                    <NIcon :size="14"><EllipsisHorizontal /></NIcon>
                  </button>
                </NDropdown>
              </div>
            </div>
          </div>
          <!-- 空状态 -->
          <div v-if="groupedSessions.length === 0" class="empty-state">
            <p class="empty-text">暂无聊天</p>
            <button class="empty-add-btn" @click="handleNewSession(null)">
              <NIcon :size="18"><AddOutline /></NIcon>
              <span>新建会话</span>
            </button>
          </div>
        </template>
      </template>
    </div>

    <!-- 底部：主题切换 + 设置 -->
    <div class="sidebar-footer">
      <NTooltip placement="top">
        <template #trigger>
          <button class="footer-btn theme-btn" @click="toggleTheme">
            <NIcon :size="18"><component :is="currentThemeIcon" /></NIcon>
          </button>
        </template>
        {{ themeTooltip }}
      </NTooltip>
      <NTooltip placement="top">
        <template #trigger>
          <button class="footer-btn" @click="handleGoSettings">
            <NIcon :size="18"><SettingsOutline /></NIcon>
          </button>
        </template>
        设置
      </NTooltip>
    </div>
  </aside>
</template>

<style scoped>
.sidebar {
  width: 300px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  background-color: var(--sidebar-bg);
  overflow: hidden;
  transition: width var(--transition-normal), opacity var(--transition-normal);
}

/* 折叠状态：宽度归零，内容淡出 */
.sidebar.collapsed {
  width: 0;
  opacity: 0;
}

/* 顶部导航区 */
.nav-section {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 10px 12px;
  flex-shrink: 0;
}

.nav-btn {
  width: 36px;
  height: 36px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-md);
  color: var(--text-tertiary);
  transition: all var(--transition-fast);
}

.nav-btn:hover {
  color: var(--text-primary);
  background-color: var(--bg-hover);
}

.nav-btn.active {
  color: var(--color-primary);
  background-color: var(--color-primary-bg);
}

/* 搜索框 */
.search-box {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 12px 8px;
  flex-shrink: 0;
}

.search-icon {
  color: var(--text-quaternary);
  flex-shrink: 0;
}

.search-input {
  flex: 1;
  background: transparent;
  border: none;
  outline: none;
  color: var(--text-primary);
  font-size: var(--font-size-sm);
  font-family: inherit;
}

.search-input::placeholder {
  color: var(--text-quaternary);
}

/* 会话列表 */
.session-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 0 8px 8px;
  display: flex;
  flex-direction: column;
}

/* 文档视图头部 */
.doc-view-header {
  padding: 4px 0 8px;
  border-bottom: 1px solid var(--border-color);
  margin-bottom: 4px;
  flex-shrink: 0;
}

/* 文档视图内容区：占满剩余空间 */
.doc-view-content {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

/* 文档视图内「未配置目录」提示 */
.doc-view-content .no-cwd-tip {
  padding: 40px 20px;
}

.loading-spin {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--spacing-2xl) 0;
}

.session-group {
  margin-bottom: 4px;
}

/* 工作区标题行 */
.group-header {
  padding: 0;
}

.group-header-inner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 8px;
  border-radius: var(--radius-sm);
  transition: background-color var(--transition-fast);
  cursor: pointer;
  user-select: none;
}

.group-header-inner:hover {
  background-color: var(--bg-hover);
}

.group-info {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1;
  overflow: hidden;
}

/* 图标容器：下拉箭头和文件夹图标重叠放置 */
.group-icon-wrapper {
  position: relative;
  width: 18px;
  height: 18px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
}

/* 下拉箭头：默认隐藏，悬停时显示 */
.group-toggle-icon {
  position: absolute;
  color: var(--text-tertiary);
  opacity: 0;
  transition: opacity var(--transition-fast);
}

.group-header-inner:hover .group-toggle-icon,
.group-header-inner.actions-visible .group-toggle-icon {
  opacity: 0.7;
}

/* 文件夹图标：默认显示，悬停时隐藏 */
.folder-icon {
  position: absolute;
  color: var(--text-tertiary);
  opacity: 0.6;
  transition: opacity var(--transition-fast);
}

.group-header-inner:hover .folder-icon,
.group-header-inner.actions-visible .folder-icon {
  opacity: 0;
}

.group-label {
  font-size: 13px;
  font-weight: 500;
  color: var(--text-secondary);
  letter-spacing: -0.01em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
  min-width: 0;
}

/* 右侧按钮区：默认隐藏，悬停时显示 */
.group-actions {
  display: flex;
  align-items: center;
  gap: 0;
  opacity: 0;
  transition: opacity var(--transition-fast);
  flex-shrink: 0;
  pointer-events: none;
}

.group-header-inner:hover .group-actions,
.group-header-inner.actions-visible .group-actions {
  opacity: 1;
  pointer-events: auto;
}

/* 会话数量徽章 */
.group-count-badge {
  font-size: 11px;
  color: var(--text-quaternary);
  font-variant-numeric: tabular-nums;
  padding: 0 4px;
}

/* 操作按钮通用样式：与 session-item 的 more-btn 尺寸一致 */
.action-btn {
  width: 22px;
  height: 22px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm);
  color: var(--text-quaternary);
  transition: all var(--transition-fast);
  flex-shrink: 0;
  opacity: 0.6;
}

.action-btn:hover {
  background-color: var(--bg-elevated);
  color: var(--text-primary);
  opacity: 1;
}

/* 新建按钮特殊样式（深色圆角背景） */
.action-btn.add-btn {
  width: 28px;
  height: 28px;
  background-color: rgba(255, 255, 255, 0.1);
  color: var(--text-primary);
  border-radius: var(--radius-md);
  margin-left: 4px;
  opacity: 1;
}

.action-btn.add-btn:hover {
  background-color: rgba(255, 255, 255, 0.18);
}

/* 文档管理 popover 内「未配置目录」提示 */
.no-cwd-tip {
  padding: 16px;
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  text-align: center;
}

/* 会话项 */
.session-items {
  display: flex;
  flex-direction: column;
}

.session-item {
  padding: 6px 8px 6px 36px;
  cursor: pointer;
  border-radius: var(--radius-sm);
  transition: background-color var(--transition-fast);
  display: flex;
  align-items: center;
  gap: 6px;
}

.session-item:hover {
  background-color: var(--bg-hover);
}

.session-title {
  display: block;
  font-size: 13px;
  font-weight: 400;
  color: var(--text-secondary);
  letter-spacing: -0.01em;
  line-height: 1.4;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
  min-width: 0;
}

.session-item.active {
  background-color: var(--bg-active);
}

.session-item.active .session-title {
  font-weight: 500;
  color: var(--text-primary);
}

/* 竖三点按钮：默认隐藏，session-item hover 时浮现 */
.session-item .more-btn {
  width: 22px;
  height: 22px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm);
  color: var(--text-quaternary);
  opacity: 0;
  transition: all var(--transition-fast);
  flex-shrink: 0;
}

.session-item:hover .more-btn {
  opacity: 0.6;
}

.session-item .more-btn:hover {
  opacity: 1 !important;
  color: var(--text-primary);
  background-color: var(--bg-hover);
}

/* 删除按钮：默认隐藏，session-item hover 时浮现 */
.delete-btn {
  width: 22px;
  height: 22px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm);
  color: var(--text-quaternary);
  opacity: 0;
  transition: all var(--transition-fast);
  flex-shrink: 0;
}

.session-item:hover .delete-btn,
.session-item:hover .archive-btn,
.session-item:hover .unarchive-btn {
  opacity: 0.6;
}

.delete-btn:hover {
  opacity: 1 !important;
  color: var(--color-error);
  background-color: var(--color-error-bg);
}

/* 归档按钮：与删除按钮同结构，hover 颜色用 warning */
.archive-btn {
  width: 22px;
  height: 22px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm);
  color: var(--text-quaternary);
  opacity: 0;
  transition: all var(--transition-fast);
  flex-shrink: 0;
}

.archive-btn:hover {
  opacity: 1 !important;
  color: var(--color-warning);
  background-color: var(--color-warning-bg);
}

/* 恢复按钮：与归档按钮同结构，hover 颜色用 success（恢复=正向操作） */
.unarchive-btn {
  width: 22px;
  height: 22px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm);
  color: var(--text-quaternary);
  opacity: 0;
  transition: all var(--transition-fast);
  flex-shrink: 0;
}

.unarchive-btn:hover {
  opacity: 1 !important;
  color: var(--color-success);
  background-color: var(--color-success-bg);
}

/* 归档视图：返回按钮 */
.archived-header {
  padding: 4px 8px 8px;
  border-bottom: 1px solid var(--border-color);
  margin-bottom: 4px;
}

.back-btn {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  border-radius: var(--radius-sm);
  color: var(--text-secondary);
  font-size: 13px;
  width: 100%;
  transition: all var(--transition-fast);
}

.back-btn:hover {
  background-color: var(--bg-hover);
  color: var(--text-primary);
}

/* 归档会话项：视觉略灰，区分活跃项 */
.session-item.archived .session-title {
  color: var(--text-tertiary);
  font-style: italic;
}

/* 后台流式脉动指示点 */
.streaming-dot-sm {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background-color: var(--color-primary);
  flex-shrink: 0;
  animation: pulse 1.5s ease-in-out infinite;
}

/* 空状态 */
.empty-state {
  padding: 40px 20px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 16px;
}

.empty-text {
  color: var(--text-tertiary);
  font-size: var(--font-size-sm);
}

.empty-add-btn {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 16px;
  border-radius: var(--radius-md);
  background-color: var(--bg-elevated);
  border: 1px solid var(--border-color);
  color: var(--text-secondary);
  font-size: var(--font-size-sm);
  transition: all var(--transition-fast);
}

.empty-add-btn:hover {
  background-color: var(--bg-hover);
  color: var(--text-primary);
}

/* 底部 */
.sidebar-footer {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 8px 12px;
  border-top: 1px solid var(--border-color);
  flex-shrink: 0;
}

.footer-btn {
  width: 32px;
  height: 32px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-md);
  color: var(--text-tertiary);
  transition: all var(--transition-fast);
}

.footer-btn:hover {
  color: var(--text-primary);
  background-color: var(--bg-hover);
}

.theme-btn {
  margin-right: auto;
}
</style>
