// Skill store：Skill 列表
//
// 供设置页展示所有已注册 Skill（含 EMBEDDED / GLOBAL / PROJECT 三种来源）。
// fetchSkills 接受 workspaceId 参数，用于加载当前激活 workspace 的项目级 Skill。
import { defineStore } from 'pinia'
import { ref } from 'vue'
import { listSkills } from '@renderer/api/skills'
import type { SkillInfo } from '@renderer/types/api'

export const useSkillStore = defineStore('skill', () => {
  /** Skill 列表 */
  const skills = ref<SkillInfo[]>([])
  /** 加载中 */
  const loading = ref(false)

  /**
   * 拉取 Skill 列表（GET /api/skills?workspaceId=<id>）。
   *
   * @param workspaceId 工作区 ID；传入时合并该 workspace 的项目级 Skill
   */
  async function fetchSkills(workspaceId?: string): Promise<void> {
    loading.value = true
    try {
      skills.value = await listSkills(workspaceId)
    } finally {
      loading.value = false
    }
  }

  return { skills, loading, fetchSkills }
})
