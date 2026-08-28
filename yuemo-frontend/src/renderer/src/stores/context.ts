// Context store：运行时上下文的后端 SSOT 入口
//
// 核心职责：
//   1. 启动时 GET /api/context 加载运行时状态（lastCwd/currentWorkspaceId/currentSessionId），
//      由 AppLayout 分发给 workspace store + 恢复上次会话
//   2. 提供统一的 patch 入口，session/workspace store 变更时调此方法持久化到后端
//
// 设计原则：后端是 SSOT，前端 localStorage 仅作首屏缓存（避免白屏闪烁）。
// 各 store 自己管理 localStorage 缓存的读写，本 store 只负责 API 调用。
import { defineStore } from 'pinia'
import { getContext, updateContext } from '@renderer/api/context'
import type { ContextResponse, UpdateContextRequest } from '@renderer/types/api'

export const useContextStore = defineStore('context', () => {
  /**
   * 加载运行时上下文（GET /api/context）
   *
   * 启动时由 AppLayout 调用一次，返回三字段后分发给 workspace store 并恢复会话。
   */
  async function load(): Promise<ContextResponse> {
    return getContext()
  }

  /**
   * 部分更新运行时上下文（PATCH /api/context）
   *
   * 各 store 变更时调用，仅传需要更新的字段。后端对未传字段（null）保持原值。
   * ponytail: 桌面端单用户场景，不做 PATCH 并发控制，快速连续操作时最后一次生效。
   */
  async function patch(body: UpdateContextRequest): Promise<ContextResponse> {
    return updateContext(body)
  }

  return { load, patch }
})
