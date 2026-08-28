<!--
  文件预览组件：在右边栏 tabs 中展示文件内容。

  - 通过 IPC readFileContent 读取本地文件内容
  - 用 NCode + highlight.js 做代码语法高亮，根据扩展名推断语言
  - 文件信息栏显示完整路径（不仅是文件名）
  - 加载中 / 加载失败 / 截断提示
  - 仿 TRAE Work CN 文件预览面板风格
-->
<script setup lang="ts">
import { ref, watch, computed } from 'vue'
import { NCode, NSpin, NIcon, NPopover, NButton, NEmpty, useMessage, useDialog } from 'naive-ui'
import {
  AlertCircleOutline,
  DocumentTextOutline,
  TimeOutline,
  RefreshOutline,
  FolderOpenOutline
} from '@vicons/ionicons5'
import hljs from 'highlight.js/lib/common'
import 'highlight.js/styles/github-dark.css'
import type { FileReadResult } from '../../../../shared/ipc'
import ImagePreview from './ImagePreview.vue'
import { useWorkspaceStore } from '@renderer/stores/workspace'
import { useSessionStore } from '@renderer/stores/session'
import { listSnapshots, rollbackSnapshot, type SnapshotResponse } from '@renderer/api/snapshots'
import { useFileDiffsStore } from '@renderer/stores/file-diffs'
import { buildFileDiffRows, splitFileLines, type DiffRow } from '@renderer/utils/file-diff-rows'
import FileDiffLines from './FileDiffLines.vue'

const props = defineProps<{
  filePath: string
}>()

const workspaceStore = useWorkspaceStore()
const sessionStore = useSessionStore()
const message = useMessage()
const dialog = useDialog()

const loading = ref(false)
const error = ref<string | null>(null)
const result = ref<FileReadResult | null>(null)

const fileDiffsStore = useFileDiffsStore()

/** 当前会话内该文件是否有变更（决定是否进入 diff 模式） */
const hasDiff = computed(() => fileDiffsStore.hasDiffs(props.filePath))
/** diff 模式开关：默认开启（用户选择「默认直接显示 diff」），header 可切回原文 */
const diffMode = ref(true)
/** 该文件 diff 的截断/新建标记，用于提示条 */
const diffFlags = computed(() => {
  const diffs = fileDiffsStore.diffsForFile(props.filePath)
  return {
    truncated: diffs.some((d) => d.status !== 'added' && d.hunks === null),
    newFile: diffs.length > 0 && diffs[0].status === 'added'
  }
})
/** 内联 diff 行（把当前文件内容与整会话 diffs 合并） */
const diffRows = computed<DiffRow[]>(() => {
  if (!result.value) return []
  return buildFileDiffRows(splitFileLines(result.value.content), fileDiffsStore.diffsForFile(props.filePath))
})
/** 是否有真正的内联 diff 行（非全 plain）：截断/新建文件仅剩下 plain 时回落 NCode 原文 */
// 直接基于 diff 状态判断，避免在超大文件上先构建全部行再做 some（O(n) 开销）
const hasInlineDiff = computed(() =>
  fileDiffsStore.diffsForFile(props.filePath).some((d) => d.status !== 'added' && d.hunks != null && d.hunks.length > 0)
)

// ============ 文件快照 ============

/** 快照列表（点击历史按钮时按需懒加载） */
const snapshots = ref<SnapshotResponse[]>([])
/** 快照列表加载中 */
const snapshotsLoading = ref(false)
/** 快照列表是否已加载过（避免重复请求） */
const snapshotsLoaded = ref(false)
/** 回滚中（按钮 loading） */
const rollingBack = ref(false)

/** 根据文件扩展名推断 NCode 语言 */
const language = computed(() => {
  const ext = props.filePath.split('.').pop()?.toLowerCase() ?? ''
  const map: Record<string, string> = {
    ts: 'typescript',
    tsx: 'typescript',
    js: 'javascript',
    jsx: 'javascript',
    vue: 'html',
    html: 'html',
    css: 'css',
    scss: 'scss',
    json: 'json',
    md: 'markdown',
    java: 'java',
    py: 'python',
    go: 'go',
    rs: 'rust',
    xml: 'xml',
    yml: 'yaml',
    yaml: 'yaml',
    sh: 'bash',
    sql: 'sql'
  }
  return map[ext] ?? 'text'
})

/** 文件大小可读文本 */
const sizeText = computed(() => {
  if (!result.value) return ''
  const bytes = result.value.size
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
})

/** 是否图片文件：图片用 <img> 原图显示，文本才走 NCode 高亮（避免把图片当文本读到卡死渲染进程） */
const isImage = computed(() => result.value?.isImage === true)

/** 格式化快照时间戳为本地时间字符串 */
function formatSnapshotTime(ts: number): string {
  return new Date(ts).toLocaleString('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit'
  })
}

/** 格式化快照大小 */
function formatSnapshotSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

/** 加载文件快照列表（首次点击历史按钮时懒加载） */
async function loadSnapshots(): Promise<void> {
  if (snapshotsLoaded.value) return
  const wsId = workspaceStore.currentWorkspaceId
  if (!wsId) {
    message.warning('未选择工作区，无法加载快照')
    return
  }
  const sid = sessionStore.currentSessionId
  if (!sid) {
    message.warning('未选择会话，无法加载快照')
    return
  }
  snapshotsLoading.value = true
  try {
    snapshots.value = await listSnapshots(sid, wsId, props.filePath)
    snapshotsLoaded.value = true
  } catch (e) {
    message.error(`加载快照失败：${e instanceof Error ? e.message : String(e)}`)
  } finally {
    snapshotsLoading.value = false
  }
}

/** 强制刷新快照列表（忽略已加载标记，用于用户主动点击刷新按钮） */
async function refreshSnapshots(): Promise<void> {
  snapshotsLoaded.value = false
  await loadSnapshots()
}

/** 回滚到指定快照（二次确认 + 调用 API + 重新加载文件） */
function handleRollback(s: SnapshotResponse): void {
  dialog.warning({
    title: '回滚文件',
    content: `确定将文件回滚到 ${formatSnapshotTime(s.timestamp)} 的快照？当前文件内容将被覆盖，此操作不可撤销。`,
    positiveText: '回滚',
    negativeText: '取消',
    onPositiveClick: async () => {
      const wsId = workspaceStore.currentWorkspaceId
      if (!wsId) {
        message.error('未选择工作区，无法回滚')
        return
      }
      rollingBack.value = true
      try {
        await rollbackSnapshot(wsId, s.id)
        message.success('已回滚文件')
        // 回滚后重新加载文件内容 + 刷新快照列表（回滚本身可能产生新快照）
        snapshotsLoaded.value = false
        await loadFile()
        await loadSnapshots()
      } catch (e) {
        message.error(`回滚失败：${e instanceof Error ? e.message : String(e)}`)
      } finally {
        rollingBack.value = false
      }
    }
  })
}

/** 在系统文件管理器中定位并选中当前文件，方便用户查看文件所在目录 */
function openInFolder(): void {
  void window.electronAPI.showItemInFolder(props.filePath)
}

async function loadFile(): Promise<void> {
  loading.value = true
  error.value = null
  result.value = null
  try {
    const res = await window.electronAPI.readFileContent(props.filePath)
    if (!res) {
      error.value = '无法读取文件（文件不存在或无访问权限）'
    } else {
      result.value = res
    }
  } catch (e) {
    error.value = `读取失败：${e instanceof Error ? e.message : String(e)}`
  } finally {
    loading.value = false
  }
}

/** 切换文件时重置快照状态并重新加载文件内容 */
watch(
  () => props.filePath,
  () => {
    snapshots.value = []
    snapshotsLoaded.value = false
    diffMode.value = true
    loadFile()
  },
  { immediate: true }
)

/** 切换会话时重置快照状态（同一文件在不同 session 下有不同快照，需重新加载） */
watch(
  () => sessionStore.currentSessionId,
  () => {
    snapshots.value = []
    snapshotsLoaded.value = false
    diffMode.value = true
  }
)
</script>

<template>
  <div class="file-preview">
    <!-- 文件信息栏：显示全路径，hover 时 tooltip 也显示全路径 -->
    <div class="file-info-bar">
      <NIcon :size="14" class="file-info-icon"><DocumentTextOutline /></NIcon>
      <span class="file-info-name" :title="filePath">{{ filePath }}</span>
      <span v-if="result" class="file-info-size">{{ sizeText }}</span>
      <span v-if="result?.truncated" class="file-info-truncated">（已截断，仅显示前 5MB）</span>
      <!-- 历史快照按钮：点击懒加载快照列表，NPopover 展示 -->
      <NPopover trigger="click" placement="bottom-end" :width="340" @update:show="(v) => v && loadSnapshots()">
        <template #trigger>
          <button class="snapshot-btn" title="历史快照">
            <NIcon :size="14"><TimeOutline /></NIcon>
            <span v-if="snapshots.length > 0" class="snapshot-count">{{ snapshots.length }}</span>
          </button>
        </template>
        <div class="snapshot-popover">
          <div class="snapshot-popover-header">
            <span>历史快照</span>
            <NButton
              size="tiny"
              :loading="snapshotsLoading"
              quaternary
              @click="refreshSnapshots"
            >
              <template #icon><NIcon><RefreshOutline /></NIcon></template>
              刷新
            </NButton>
          </div>
          <NSpin v-if="snapshotsLoading" size="small" class="snapshot-spin" />
          <NEmpty v-else-if="snapshots.length === 0" description="暂无快照" size="small" />
          <div v-else class="snapshot-list">
            <div v-for="s in snapshots" :key="s.id" class="snapshot-item">
              <div class="snapshot-item-info">
                <span class="snapshot-item-time">{{ formatSnapshotTime(s.timestamp) }}</span>
                <span class="snapshot-item-size">{{ formatSnapshotSize(s.size) }}</span>
              </div>
              <NButton
                size="tiny"
                type="warning"
                :loading="rollingBack"
                @click="handleRollback(s)"
              >
                回滚
              </NButton>
            </div>
          </div>
        </div>
      </NPopover>
      <!-- 打开文件所在目录：调用系统文件管理器定位当前文件 -->
      <button class="snapshot-btn" title="在文件管理器中显示" @click="openInFolder">
        <NIcon :size="14"><FolderOpenOutline /></NIcon>
      </button>
      <!-- diff 模式开关：有会话内 diff 且有内联 diff 时显示，切回原文用 -->
      <button v-if="hasDiff && hasInlineDiff" class="snapshot-btn" :title="diffMode ? '查看原文' : '显示变更'" @click="diffMode = !diffMode">
        <span class="diff-mode-label">{{ diffMode ? '原文' : '变更' }}</span>
      </button>
    </div>

    <!-- 加载中 -->
    <div v-if="loading" class="file-loading">
      <NSpin size="small" />
    </div>

    <!-- 加载失败 -->
    <div v-else-if="error" class="file-error">
      <NIcon :size="16"><AlertCircleOutline /></NIcon>
      <span>{{ error }}</span>
    </div>

    <!-- 图片文件：改用 ImagePreview 图片查看器（支持缩放/平移/同目录相邻浏览），以原始比例为主 -->
    <div v-else-if="isImage && result" class="file-image">
      <ImagePreview
        :file-path="filePath"
        :initial-content="result.content"
        :key="filePath"
      />
    </div>

    <!-- 文本文件内容：有会话内 diff 且处于 diff 模式时渲染内联 diff，否则 NCode 语法高亮 -->
    <div v-else-if="result" class="file-content">
      <template v-if="hasDiff && diffMode">
        <div v-if="diffFlags.newFile" class="diff-banner">文件已新建</div>
        <div v-if="diffFlags.truncated" class="diff-banner">文件过大，diff 详情已截断</div>
        <div v-if="hasInlineDiff" class="diff-body">
          <FileDiffLines :rows="diffRows" />
        </div>
        <NCode v-else :code="result.content" :language="language" :hljs="hljs" word-wrap :show-line-numbers="true" />
      </template>
      <NCode v-else :code="result.content" :language="language" :hljs="hljs" word-wrap :show-line-numbers="true" />
    </div>
  </div>
</template>

<style scoped>
.file-preview {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

.file-info-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 12px;
  border-bottom: 1px solid var(--border-color);
  font-size: var(--font-size-xs);
  color: var(--text-secondary);
  flex-shrink: 0;
}

.file-info-icon {
  color: var(--color-primary);
  flex-shrink: 0;
}

.file-info-name {
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
  min-width: 0;
  font-family: var(--font-mono, monospace);
}

.file-info-size {
  color: var(--text-quaternary);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}

.file-info-truncated {
  color: var(--color-warning, #f59e0b);
  flex-shrink: 0;
  font-style: italic;
}

/* 历史快照按钮 */
.snapshot-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 6px;
  border-radius: var(--radius-sm, 4px);
  color: var(--text-tertiary, #9ca3af);
  font-size: 11px;
  flex-shrink: 0;
  transition: all var(--transition-fast, 120ms ease);
  position: relative;
}

.snapshot-btn:hover {
  color: var(--color-primary, #3b82f6);
  background-color: var(--bg-hover, rgba(255, 255, 255, 0.06));
}

.snapshot-count {
  font-variant-numeric: tabular-nums;
  background-color: var(--color-primary-bg, rgba(59, 130, 246, 0.15));
  color: var(--color-primary, #3b82f6);
  padding: 1px 5px;
  border-radius: 8px;
  font-size: 10px;
  line-height: 1.4;
}

/* 快照弹层 */
.snapshot-popover {
  display: flex;
  flex-direction: column;
  max-height: 360px;
}

.snapshot-popover-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 4px 8px;
  font-size: 13px;
  font-weight: 500;
  color: var(--text-primary, #ffffff);
  border-bottom: 1px solid var(--border-color, rgba(255, 255, 255, 0.08));
  margin-bottom: 4px;
}

.snapshot-spin {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px 0;
}

.snapshot-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  overflow-y: auto;
  max-height: 280px;
  padding-right: 4px;
}

.snapshot-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 8px;
  border-radius: var(--radius-sm, 4px);
  background-color: var(--bg-surface, rgba(255, 255, 255, 0.03));
  transition: background-color var(--transition-fast, 120ms ease);
}

.snapshot-item:hover {
  background-color: var(--bg-hover, rgba(255, 255, 255, 0.06));
}

.snapshot-item-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  flex: 1;
}

.snapshot-item-time {
  font-size: 12px;
  color: var(--text-primary, #ffffff);
  font-variant-numeric: tabular-nums;
}

.snapshot-item-size {
  font-size: 11px;
  color: var(--text-quaternary, #6b7280);
  font-variant-numeric: tabular-nums;
}

.file-loading {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--spacing-xl);
  flex: 1;
}

.file-error {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--spacing-sm);
  padding: var(--spacing-xl);
  color: var(--color-error, #ef4444);
  font-size: var(--font-size-sm);
  flex: 1;
  justify-content: center;
}

/* 图片预览容器：交给 ImagePreview 组件自管布局（其根元素已是满高 flex，含工具栏 + 舞台） */
.file-image {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.file-content {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 8px 0;
}

.file-content :deep(.n-code) {
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  font-size: 13px;
  line-height: 1.6;
}

.diff-mode-label {
  font-size: var(--font-size-xs);
  padding: 0 2px;
}

.diff-banner {
  padding: var(--spacing-sm) var(--spacing-md);
  color: var(--text-tertiary);
  text-align: center;
  font-size: var(--font-size-xs);
  border-bottom: 1px solid var(--border-color);
}

.diff-body {
  flex: 1;
  min-height: 0;
  overflow: auto;
}
</style>
