// YuemoMd store：Yuemo.md 文件内容
//
// 供设置页「Yuemo.md」tab 展示已加载的 Yuemo.md 内容（全局级 + 项目级各自独立保留）。
import { defineStore } from 'pinia'
import { ref } from 'vue'
import { listYuemoMd } from '@renderer/api/yuemo-md'
import type { YuemoMdInfo } from '@renderer/types/api'

export const useYuemoMdStore = defineStore('yuemoMd', () => {
  /** Yuemo.md 文件列表 */
  const files = ref<YuemoMdInfo[]>([])
  /** 加载中 */
  const loading = ref(false)

  /** 拉取 Yuemo.md 文件内容（GET /api/yuemo-md?workspaceId=<id>） */
  async function fetchYuemoMd(workspaceId?: string): Promise<void> {
    loading.value = true
    try {
      files.value = await listYuemoMd(workspaceId)
    } finally {
      loading.value = false
    }
  }

  return { files, loading, fetchYuemoMd }
})
