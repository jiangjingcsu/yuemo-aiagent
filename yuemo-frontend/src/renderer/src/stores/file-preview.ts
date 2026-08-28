// 文件预览 store：管理右边栏文件预览 tabs 的状态
//
// 核心职责：
//   1. 维护打开的文件 tab 列表（文件路径数组）
//   2. 维护当前激活的 tab（'summary' 任务摘要 或文件路径）
//   3. 打开文件时如果已存在则切换、否则新增 tab 并激活
//   4. 关闭 tab 时自动切换到相邻 tab 或回退到任务摘要
//
// 数据来源：ContextPanel 文件列表点击 → openFile → RightSidebar 渲染对应 FilePreview

import { defineStore } from 'pinia'
import { ref, computed } from 'vue'

/** 任务摘要 tab 的固定 ID */
export const SUMMARY_TAB_ID = '__summary__'

export const useFilePreviewStore = defineStore('filePreview', () => {
  /** 打开的文件路径列表（顺序即 tab 顺序） */
  const tabs = ref<string[]>([])

  /** 当前激活的 tab ID（SUMMARY_TAB_ID 或文件路径） */
  const activeTabId = ref<string>(SUMMARY_TAB_ID)

  /** 当前激活的 tab 是否为任务摘要 */
  const isSummaryActive = computed(() => activeTabId.value === SUMMARY_TAB_ID)

  /**
   * 打开文件 tab。
   * - 如果文件已在 tab 列表中，仅切换到该 tab
   * - 否则新增 tab 并切换
   */
  function openFile(filePath: string): void {
    if (!tabs.value.includes(filePath)) {
      tabs.value.push(filePath)
    }
    activeTabId.value = filePath
  }

  /**
   * 关闭文件 tab。
   * - 关闭后如果关闭的是当前激活的 tab，切换到相邻 tab（优先右侧，其次左侧，最后回退到任务摘要）
   */
  function closeTab(filePath: string): void {
    const idx = tabs.value.indexOf(filePath)
    if (idx < 0) return

    tabs.value.splice(idx, 1)

    // 如果关闭的不是当前激活的 tab，无需切换
    if (activeTabId.value !== filePath) return

    // 切换到相邻 tab：优先右侧，其次左侧，最后回退到任务摘要
    if (tabs.value.length === 0) {
      activeTabId.value = SUMMARY_TAB_ID
    } else if (idx < tabs.value.length) {
      // 右侧还有 tab
      activeTabId.value = tabs.value[idx]
    } else {
      // 右侧没了，取最右侧
      activeTabId.value = tabs.value[tabs.value.length - 1]
    }
  }

  /** 切换到指定 tab */
  function switchTab(tabId: string): void {
    activeTabId.value = tabId
  }

  return {
    tabs,
    activeTabId,
    isSummaryActive,
    openFile,
    closeTab,
    switchTab
  }
})
