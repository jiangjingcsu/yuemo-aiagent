// Rules store：规则文件列表
//
// 供设置页「Rules」tab 展示已加载规则文件内容（全局级 + 项目级叠加）。
import { defineStore } from 'pinia'
import { ref } from 'vue'
import { listRules } from '@renderer/api/rules'
import type { RuleInfo } from '@renderer/types/api'

export const useRuleStore = defineStore('rule', () => {
  /** 规则文件列表 */
  const rules = ref<RuleInfo[]>([])
  /** 加载中 */
  const loading = ref(false)

  /** 拉取规则文件列表（GET /api/rules?workspaceId=<id>） */
  async function fetchRules(workspaceId?: string): Promise<void> {
    loading.value = true
    try {
      rules.value = await listRules(workspaceId)
    } finally {
      loading.value = false
    }
  }

  return { rules, loading, fetchRules }
})
