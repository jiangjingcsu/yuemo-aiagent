<!--
  工作区选择器：Codex 风格下拉菜单
  - 触发器：圆角标签按钮，显示当前工作区名（文件夹图标 + 名称，无工作区时显示"无工作区"）
  - 浮层：搜索框、工作区列表、选择文件夹
  - 支持搜索过滤、键盘导航
  - 强制 workspaceId：必须先选择或创建工作区才能创建会话
-->
<script setup lang="ts">
import { ref, computed, nextTick, watch } from 'vue'
import { NPopover, NInput, NIcon, NTooltip, useMessage, useDialog } from 'naive-ui'
import {
  FolderOutline,
  SearchOutline,
  CloseOutline,
  FolderOpenOutline,
  CheckmarkOutline,
  ChevronDownOutline,
  TrashOutline
} from '@vicons/ionicons5'
import { useWorkspaceStore } from '@renderer/stores/workspace'
import { useSessionStore } from '@renderer/stores/session'
import { useRouter } from 'vue-router'
import type { WorkspaceResponse } from '@renderer/types/api'

const workspaceStore = useWorkspaceStore()
const sessionStore = useSessionStore()
const router = useRouter()
const message = useMessage()
const dialog = useDialog()

const showPopover = ref(false)
const searchQuery = ref('')
const searchInputRef = ref<InstanceType<typeof NInput> | null>(null)
/** 待信任确认后继续创建工作区的 cwd */
const pendingCreateCwd = ref<string | null>(null)

/** 当前工作区名称（无工作区时显示"无工作区"） */
const currentWorkspaceName = computed(() => workspaceStore.currentWorkspaceName)

/** 是否已选择工作区 */
const hasWorkspace = computed(() => !!workspaceStore.currentWorkspaceId)

/** 过滤后的工作区列表（按 name 或 cwd 模糊匹配） */
const filteredWorkspaces = computed<WorkspaceResponse[]>(() => {
  const query = searchQuery.value.trim().toLowerCase()
  let list = workspaceStore.workspaces
  if (query) {
    list = list.filter(
      (w) => w.name.toLowerCase().includes(query) || w.cwd.toLowerCase().includes(query)
    )
  }
  return list
})

/** 从路径中提取目录名 */
function dirName(path: string): string {
  const parts = path.replace(/\\/g, '/').split('/').filter(Boolean)
  return parts.length > 0 ? parts[parts.length - 1] : path
}

/** 查询指定工作区的 session 计数（从 workspaceStore.workspaceSummaries 读取） */
function getSessionCount(workspaceId: string): number {
  return workspaceStore.getSessionCount(workspaceId)
}

// 打开浮层时聚焦搜索框
function handlePopverShow(): void {
  searchQuery.value = ''
  nextTick(() => {
    searchInputRef.value?.focus()
  })
}

function handlePopoverHide(): void {
  searchQuery.value = ''
}

/** 选择已有工作区 */
async function handleSelectWorkspace(ws: WorkspaceResponse): Promise<void> {
  showPopover.value = false
  await workspaceStore.selectWorkspace(ws)
  createDraftForWorkspace(ws.id)
}

/**
 * 删除工作区（带二次确认）。
 *
 * 当前激活工作区禁止删除（删除后无激活工作区，需重新选择，体验不佳），
 * 用户必须先切换到其他工作区再删除原工作区。后端 deleteWorkspace 会级联删除该工作区下的
 * 所有会话（含子 session、事件流、todos、快照）及 projects 数据目录，并清理 context 指针。
 */
function handleDeleteWorkspace(ws: WorkspaceResponse): void {
  if (ws.id === workspaceStore.currentWorkspaceId) {
    message.warning('当前激活的工作区不能删除，请先切换到其他工作区')
    return
  }
  dialog.warning({
    title: '删除工作区',
    content: `确定删除工作区「${ws.name}」？该工作区下的所有会话也将无法访问，此操作不可撤销。`,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      try {
        await workspaceStore.removeWorkspace(ws.id)
        message.success('已删除工作区')
      } catch (e) {
        message.error(`删除失败：${e instanceof Error ? e.message : String(e)}`)
      }
    }
  })
}

/** 切换到指定目录（新建工作区流程）
 *
 * 流程：
 * 1. 检查目录是否已信任
 * 2. 未信任 → 设置 pendingTrustCwd，等待 TrustDirectoryDialog 确认
 * 3. 信任 → 创建工作区（name=目录名）→ 选中新工作区 → 创建草稿
 */
async function switchToDirectory(cwd: string): Promise<void> {
  if (!workspaceStore.isTrusted(cwd)) {
    pendingCreateCwd.value = cwd
    workspaceStore.selectDirectory(cwd)
    return
  }
  await createWorkspaceFromCwd(cwd)
}

/** 从 cwd 创建工作区（name 自动取目录名） */
async function createWorkspaceFromCwd(cwd: string): Promise<void> {
  const name = dirName(cwd)
  try {
    const ws = await workspaceStore.createWorkspace(name, cwd)
    createDraftForWorkspace(ws.id)
  } catch (e) {
    message.error(`创建工作区失败：${e instanceof Error ? e.message : String(e)}`)
  }
}

// 监听信任确认：信任后继续创建工作区
watch(
  () => workspaceStore.pendingTrustCwd,
  (newVal, oldVal) => {
    if (oldVal && !newVal && pendingCreateCwd.value) {
      const cwd = pendingCreateCwd.value
      pendingCreateCwd.value = null
      // 信任被确认且当前 cwd 仍是待确认的 cwd
      if (workspaceStore.isTrusted(cwd)) {
        createWorkspaceFromCwd(cwd)
      }
    }
  }
)

/** 打开文件夹选择器（新建工作区） */
async function handleOpenDirectoryPicker(): Promise<void> {
  showPopover.value = false
  const selected = await workspaceStore.openDirectoryPicker()
  if (selected) {
    await switchToDirectory(selected)
  }
}

/** 为指定 workspaceId 创建草稿会话（前端本地，不调用后端） */
function createDraftForWorkspace(workspaceId: string): void {
  sessionStore.createDraft(workspaceId)
  router.push({ name: 'sessions' })
}
</script>

<template>
  <NPopover
    :show="showPopover"
    @update:show="(v) => { showPopover = v; if (v) handlePopverShow(); else handlePopoverHide() }"
    trigger="click"
    placement="bottom-start"
    :show-arrow="false"
    :z-index="1000"
    :overlay-class="'project-popover-overlay'"
    class="project-popover"
  >
    <template #trigger>
      <div
        class="project-trigger"
        :class="{ 'has-project': hasWorkspace }"
        role="button"
        tabindex="0"
      >
        <NIcon :size="18" class="trigger-icon">
          <FolderOutline v-if="hasWorkspace" />
          <CloseOutline v-else />
        </NIcon>
        <span class="trigger-name">{{ currentWorkspaceName }}</span>
        <NIcon :size="14" class="chevron-icon"><ChevronDownOutline /></NIcon>
      </div>
    </template>

    <!-- 下拉内容 -->
    <div class="project-menu">
      <!-- 搜索框 -->
      <div class="search-section">
        <NInput
          ref="searchInputRef"
          v-model:value="searchQuery"
          placeholder="搜索工作区"
          size="small"
          clearable
          :bordered="false"
          class="search-input"
        >
          <template #prefix>
            <NIcon :size="14" class="search-icon"><SearchOutline /></NIcon>
          </template>
        </NInput>
      </div>

      <!-- 分隔线 -->
      <div class="menu-divider" v-if="filteredWorkspaces.length > 0 || !searchQuery.trim()"></div>

      <!-- 工作区列表 -->
      <div class="menu-list" v-if="filteredWorkspaces.length > 0">
        <div class="menu-section-label">工作区</div>
        <div
          v-for="ws in filteredWorkspaces"
          :key="ws.id"
          class="menu-item"
          :class="{ active: ws.id === workspaceStore.currentWorkspaceId }"
          @click="handleSelectWorkspace(ws)"
        >
          <NIcon :size="16" class="item-icon"><FolderOutline /></NIcon>
          <div class="item-content">
            <div class="item-name-row">
              <span class="item-name">{{ ws.name }}</span>
              <span class="item-session-count" v-if="getSessionCount(ws.id) > 0">
                {{ getSessionCount(ws.id) }}
              </span>
            </div>
            <span class="item-path" :title="ws.cwd">{{ ws.cwd }}</span>
          </div>
          <NIcon :size="14" class="item-check" v-if="ws.id === workspaceStore.currentWorkspaceId">
            <CheckmarkOutline />
          </NIcon>
          <NTooltip v-else placement="left">
            <template #trigger>
              <button
                class="item-delete-btn"
                @click.stop="handleDeleteWorkspace(ws)"
              >
                <NIcon :size="14"><TrashOutline /></NIcon>
              </button>
            </template>
            删除工作区
          </NTooltip>
        </div>
      </div>

      <!-- 无搜索结果 -->
      <div class="empty-state" v-else-if="searchQuery.trim() && filteredWorkspaces.length === 0">
        未找到匹配的工作区
      </div>

      <!-- 分隔线 -->
      <div class="menu-divider" v-if="!searchQuery.trim()"></div>

      <!-- 选择文件夹区域 -->
      <div class="menu-section" v-if="!searchQuery.trim()">
        <div class="menu-item" @click="handleOpenDirectoryPicker">
          <NIcon :size="16" class="item-icon"><FolderOpenOutline /></NIcon>
          <span class="item-label">选择文件夹</span>
        </div>
      </div>
    </div>
  </NPopover>
</template>

<style scoped>
/* 触发器按钮 */
.project-trigger {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  background-color: transparent;
  border-radius: var(--radius-lg, 10px);
  font-size: 15px;
  color: #e5e5e5;
  cursor: pointer;
  user-select: none;
  transition: background-color 150ms ease, color 150ms ease;
}

[data-theme='light'] .project-trigger {
  color: #262626;
}

.project-trigger:hover {
  background-color: rgba(255, 255, 255, 0.08);
  color: #ffffff;
}

[data-theme='light'] .project-trigger:hover {
  background-color: rgba(0, 0, 0, 0.06);
  color: #171717;
}

.project-trigger.has-project {
  color: #e5e5e5;
}

[data-theme='light'] .project-trigger.has-project {
  color: #262626;
}

.project-trigger.has-project:hover {
  color: #ffffff;
}

[data-theme='light'] .project-trigger.has-project:hover {
  color: #171717;
}

.trigger-icon {
  flex-shrink: 0;
  color: #fbbf24;
}

.trigger-name {
  font-weight: 600;
  max-width: 240px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chevron-icon {
  flex-shrink: 0;
  opacity: 0.6;
  margin-left: 2px;
}

/* 菜单容器 */
.project-menu {
  width: 320px;
  max-height: 400px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  padding: 6px;
}

/* 搜索区域 */
.search-section {
  padding: 4px 6px 6px;
}

.search-input :deep(.n-input) {
  background-color: transparent;
}

.search-input :deep(.n-input__input) {
  font-size: 13px;
}

.search-icon {
  color: var(--text-quaternary, #6b7280);
}

/* 分隔线 */
.menu-divider {
  height: 1px;
  background-color: var(--border-color, rgba(255,255,255,0.08));
  margin: 4px 6px;
}

/* 菜单区域标题 */
.menu-section-label {
  font-size: 11px;
  font-weight: 500;
  color: var(--text-quaternary, #6b7280);
  text-transform: uppercase;
  letter-spacing: 0.05em;
  padding: 6px 10px 4px;
}

/* 菜单项列表 */
.menu-list {
  max-height: 200px;
  overflow-y: auto;
}

.menu-section {
  display: flex;
  flex-direction: column;
}

/* 菜单项 */
.menu-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  border-radius: var(--radius-md, 8px);
  font-size: 13px;
  color: var(--text-primary, #ffffff);
  cursor: pointer;
  transition: background-color 120ms ease;
  position: relative;
}

.menu-item:hover {
  background-color: var(--bg-hover, rgba(255,255,255,0.06));
}

.menu-item.active {
  background-color: var(--color-primary-bg, rgba(59,130,246,0.15));
}

.item-icon {
  color: var(--text-tertiary, #9ca3af);
  flex-shrink: 0;
}

.menu-item.active .item-icon {
  color: var(--color-primary, #3b82f6);
}

.item-content {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.item-name {
  font-weight: 500;
  line-height: 1.3;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.item-name-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

/* session 计数徽章：与名称同行，灰底圆角小标签 */
.item-session-count {
  flex-shrink: 0;
  font-size: 10px;
  font-weight: 600;
  line-height: 1;
  padding: 2px 6px;
  border-radius: 10px;
  color: var(--text-tertiary, #9ca3af);
  background-color: var(--bg-hover, rgba(255,255,255,0.08));
}

[data-theme='light'] .item-session-count {
  background-color: rgba(0, 0, 0, 0.06);
}

.item-path {
  font-size: 11px;
  color: var(--text-quaternary, #6b7280);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  line-height: 1.3;
}

.item-label {
  flex: 1;
  font-weight: 450;
}

.item-check {
  color: var(--color-primary, #3b82f6);
  flex-shrink: 0;
}

/* 删除按钮：默认隐藏，menu-item hover 时浮现 */
.item-delete-btn {
  width: 22px;
  height: 22px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm, 4px);
  color: var(--text-quaternary, #6b7280);
  opacity: 0;
  transition: all var(--transition-fast, 120ms ease);
  flex-shrink: 0;
}

.menu-item:hover .item-delete-btn {
  opacity: 0.6;
}

.item-delete-btn:hover {
  opacity: 1 !important;
  color: var(--color-error, #f87171);
  background-color: var(--color-error-bg, rgba(248, 113, 113, 0.1));
}

.expandable .chevron-icon {
  color: var(--text-quaternary, #6b7280);
  flex-shrink: 0;
  transition: transform 150ms ease;
}

.expandable.expanded .chevron-icon {
  transform: rotate(90deg);
}

/* 子菜单 */
.submenu {
  padding-left: 12px;
  border-left: 1px solid var(--border-color, rgba(255,255,255,0.08));
  margin-left: 18px;
}

/* 空状态 */
.empty-state {
  padding: 20px;
  text-align: center;
  color: var(--text-quaternary, #6b7280);
  font-size: 13px;
}
</style>

<style>
/* 全局浮层样式（非 scoped） */
.project-popover-overlay .n-popover {
  background-color: var(--bg-elevated, #1f1f1f) !important;
  border: 1px solid var(--border-color, rgba(255,255,255,0.08)) !important;
  border-radius: var(--radius-xl, 12px) !important;
  box-shadow: 0 8px 30px rgba(0,0,0,0.4) !important;
  padding: 0 !important;
  overflow: hidden;
}

.project-popover-overlay .n-popover__arrow {
  display: none !important;
}
</style>
