// Agent store：Agent 列表
//
// 用户不再选择 Agent，固定使用 coder，因此移除了 selectedAgentId。
// 本 store 仅保留 Agent 列表加载能力，供设置页等场景展示。
//
// 设置页需要展示隐藏 Agent 并打"隐藏"标签，因此 fetchAgents 支持 includeHidden 参数；
// 其它消费方（如 InputBar）保持默认 false 仅返回 selectableAsPrimary 的 Agent。
//
// fetchAgents 还接受 workspaceId 参数，用于加载当前激活 workspace 的项目级 Agent。
import { defineStore } from 'pinia'
import { ref } from 'vue'
import { listAgents } from '@renderer/api/agents'
import type { Agent } from '@renderer/types/session'

export const useAgentStore = defineStore('agent', () => {
  /** Agent 列表（默认仅含 selectableAsPrimary 的 Agent） */
  const agents = ref<Agent[]>([])
  /** 加载中 */
  const loading = ref(false)

  /**
   * 拉取 Agent 列表。
   *
   * @param includeHidden 是否包含 hidden Agent（默认 false，设置页传 true 以展示隐藏 Agent）
   * @param workspaceId   工作区 ID；传入时合并该 workspace 的项目级 Agent
   */
  async function fetchAgents(includeHidden: boolean = false, workspaceId?: string): Promise<void> {
    loading.value = true
    try {
      agents.value = await listAgents(includeHidden, workspaceId)
    } finally {
      loading.value = false
    }
  }

  return { agents, loading, fetchAgents }
})
