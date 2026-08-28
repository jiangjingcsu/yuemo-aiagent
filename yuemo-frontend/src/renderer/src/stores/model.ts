// Model store：Model 列表与后端默认模型
//
// 核心职责：
//   1. 加载 Model 列表（GET /models），含后端配置的默认模型
//   2. 维护后端 defaultModel（settings.json 的 defaultModel 字段，作为草稿态/session 未指定时的兜底）
//
// 注意：本 store 不再维护"当前选中模型"——sessionStore.currentModel 是唯一真相源：
//   - 已有会话：从 session.meta 的 provider/model 派生
//   - 草稿态：从 sessionStore.draftModel 派生
//   - 兜底：本 store 的 defaultModel
//
// InputBar 切换模型时不再调用 settingsConfigStore.changeDefaultModel 修改全局 defaultModel，
// 改为调 sessionStore.switchModel（草稿态更新 draftModel，已有会话调 PUT /api/session/:id/model）。
// 全局 defaultModel 仅在 Settings 设置页主动修改时变更。
import { defineStore } from 'pinia'
import { ref } from 'vue'
import { listModels } from '@renderer/api/models'
import type { ModelInfo } from '@renderer/types/session'

export const useModelStore = defineStore('model', () => {
  /** Model 列表（GET /models） */
  const models = ref<ModelInfo[]>([])
  /** 加载中 */
  const loading = ref(false)
  /** 后端配置的默认模型（从 /models 接口获取，作为草稿态/session 未指定时的兜底） */
  const defaultModel = ref<ModelInfo | null>(null)

  /** 拉取模型列表并初始化 defaultModel */
  async function fetchModels(): Promise<void> {
    loading.value = true
    try {
      const { models: list, defaultModel: dm } = await listModels()
      models.value = list
      defaultModel.value = dm
    } finally {
      loading.value = false
    }
  }

  return { models, loading, defaultModel, fetchModels }
})
