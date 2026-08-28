<!--
  右侧面板：tabs 模式（任务摘要 + 文件预览）

  - 顶部 tabs 栏：任务摘要 tab（固定不可关闭）+ 打开的文件 tabs（可关闭）
  - 内容区：
    - 任务摘要 tab：TodoPanel + ContextPanel
    - 文件 tab：FilePreview 组件（代码高亮显示文件内容）

  仿 TRAE Work CN 右边栏 tabs 交互：点击文件名超链接在右边栏打开文件预览 tab。
-->
<script setup lang="ts">
import { computed } from 'vue'
import { NIcon, NTooltip } from 'naive-ui'
import {
  ListOutline,
  CloseOutline,
  DocumentTextOutline
} from '@vicons/ionicons5'
import TodoPanel from '@renderer/components/todo/TodoPanel.vue'
import ContextPanel from '@renderer/components/context/ContextPanel.vue'
import FilePreview from '@renderer/components/workspace/FilePreview.vue'
import { useFilePreviewStore, SUMMARY_TAB_ID } from '@renderer/stores/file-preview'

defineProps<{
  visible: boolean
}>()

const emit = defineEmits<{
  (e: 'hide'): void
}>()

const filePreviewStore = useFilePreviewStore()

/** 取文件 basename 用于 tab 标题 */
function baseName(path: string): string {
  const idx = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'))
  return idx >= 0 ? path.slice(idx + 1) : path
}

/** 当前激活的 tab 是任务摘要还是文件 */
const isSummaryActive = computed(() => filePreviewStore.isSummaryActive)

/** 隐藏任务面板：向 AppLayout 触发 hide 事件 */
function handleHide(): void {
  emit('hide')
}
</script>

<template>
  <div class="right-sidebar">
    <!-- tabs 栏 -->
    <div class="tabs-bar">
      <!-- 任务摘要 tab（固定不可关闭） -->
      <button
        class="tab-item"
        :class="{ active: isSummaryActive }"
        @click="filePreviewStore.switchTab(SUMMARY_TAB_ID)"
      >
        <NIcon :size="13" class="tab-icon"><ListOutline /></NIcon>
        <span class="tab-label">任务摘要</span>
      </button>

      <!-- 文件 tabs（可关闭） -->
      <div
        v-for="filePath in filePreviewStore.tabs"
        :key="filePath"
        class="tab-item"
        :class="{ active: filePreviewStore.activeTabId === filePath }"
        @click="filePreviewStore.switchTab(filePath)"
      >
        <NIcon :size="13" class="tab-icon"><DocumentTextOutline /></NIcon>
        <span class="tab-label" :title="filePath">{{ baseName(filePath) }}</span>
        <button
          class="tab-close"
          @click.stop="filePreviewStore.closeTab(filePath)"
        >
          <NIcon :size="12"><CloseOutline /></NIcon>
        </button>
      </div>

      <!-- 最右边的隐藏面板按钮（占位推到右侧） -->
      <div class="tabs-spacer" />
      <NTooltip placement="bottom" :delay="400">
        <template #trigger>
          <button class="hide-panel-btn" @click="handleHide">
            <svg width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round">
              <rect x="1.5" y="1.5" width="13" height="13" rx="2" />
              <line x1="11" y1="1.5" x2="11" y2="14.5" />
            </svg>
          </button>
        </template>
        隐藏任务面板
      </NTooltip>
    </div>

    <!-- 内容区 -->
    <!-- 任务摘要 tab 内容 -->
    <div v-show="isSummaryActive" class="tab-content summary-content">
      <div class="section section-todo">
        <TodoPanel />
      </div>
      <div class="section section-context">
        <ContextPanel />
      </div>
    </div>

    <!-- 文件预览 tab 内容 -->
    <div
      v-for="filePath in filePreviewStore.tabs"
      :key="'content-' + filePath"
      v-show="filePreviewStore.activeTabId === filePath"
      class="tab-content file-content-wrapper"
    >
      <FilePreview :file-path="filePath" />
    </div>
  </div>
</template>

<style scoped>
.right-sidebar {
  display: flex;
  flex-direction: column;
  height: 100%;
  /* 透明继承父容器 .right-card 的背景色，确保与中间栏一致 */
  background-color: transparent;
  overflow: hidden;
}

/* tabs 栏 */
.tabs-bar {
  display: flex;
  align-items: center;
  gap: 1px;
  padding: 6px 8px 0;
  flex-shrink: 0;
  overflow-x: auto;
  scrollbar-width: thin;
  border-bottom: 1px solid var(--border-color);
}

.tabs-bar::-webkit-scrollbar {
  height: 3px;
}

.tabs-bar::-webkit-scrollbar-thumb {
  background: var(--text-quaternary);
  border-radius: 2px;
}

.tab-item {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 5px 8px 6px;
  border-radius: var(--radius-sm) var(--radius-sm) 0 0;
  cursor: pointer;
  user-select: none;
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  transition: all 0.12s ease;
  border: none;
  background: transparent;
  white-space: nowrap;
  flex-shrink: 0;
  position: relative;
}

.tab-item:hover {
  color: var(--text-secondary);
  background: var(--bg-hover);
}

.tab-item.active {
  color: var(--text-primary);
}

.tab-item.active::after {
  content: '';
  position: absolute;
  bottom: 0;
  left: 0;
  right: 0;
  height: 2px;
  background: var(--color-primary);
  border-radius: 1px;
}

.tab-icon {
  flex-shrink: 0;
  opacity: 0.7;
}

.tab-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100px;
}

.tab-close {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 14px;
  height: 14px;
  border-radius: var(--radius-sm);
  border: none;
  background: transparent;
  color: var(--text-quaternary);
  cursor: pointer;
  flex-shrink: 0;
  transition: all 0.12s ease;
}

.tab-close:hover {
  background: var(--bg-hover);
  color: var(--text-primary);
}

/* 把隐藏按钮推到 tabs 栏最右边 */
.tabs-spacer {
  flex: 1;
  min-width: 0;
}

.hide-panel-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: var(--radius-sm);
  border: none;
  background: transparent;
  color: var(--text-quaternary);
  cursor: pointer;
  flex-shrink: 0;
  transition: all 0.12s ease;
}

.hide-panel-btn:hover {
  background: var(--bg-hover);
  color: var(--text-primary);
}

/* 内容区 */
.tab-content {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.summary-content {
  overflow: hidden;
}

/* 通用 section */
.section {
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.section-todo {
  flex-shrink: 0;
}

.section-context {
  flex: 1;
  border-top: 1px solid var(--border-color);
}

.file-content-wrapper {
  overflow: hidden;
}
</style>
