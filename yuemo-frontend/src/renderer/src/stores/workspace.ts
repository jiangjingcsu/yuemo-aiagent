// Workspace store：工作区列表、当前选中工作区、信任目录管理
//
// 核心职责：
//   1. 从后端加载工作区列表（GET /workspaces）
//   2. 创建新工作区（POST /workspaces，需要 name + cwd）
//   3. 维护当前选中的工作区（后端 context.json 为 SSOT，localStorage 仅作首屏缓存）
//   4. 信任目录集合管理（后端 settings.json 的 ChatSettings.trustedWorkspaces 为 SSOT，localStorage 仅作首屏缓存）
//   5. lastCwd 统一由本 store 管理（settings.ts 不再重复持有）
//
// 与后端 Workspace 概念对应：工作区是独立的项目容器（id+name+cwd），
// 创建会话时按 workspaceId 定位会话文件，cwd 仅作工作区自身的显示属性。
import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import {
  createWorkspace as apiCreateWorkspace,
  deleteWorkspace as apiDeleteWorkspace,
  getWorkspaceSummaries as apiGetWorkspaceSummaries,
  listWorkspaces as apiListWorkspaces,
  switchWorkspace as apiSwitchWorkspace
} from '@renderer/api/workspaces'
import { useContextStore } from './context'
import { useSettingsConfigStore } from './settings-config'
import type { ChatSettingsData, ContextResponse, WorkspaceResponse, WorkspaceSummary } from '@renderer/types/api'

/** localStorage 键（首屏缓存） */
const STORAGE_KEY_TRUSTED = 'yuemo.trustedWorkspaces'
const STORAGE_KEY_CURRENT_WORKSPACE_ID = 'yuemo.currentWorkspaceId'
const STORAGE_KEY_LAST_CWD = 'yuemo.lastCwd'

/** 从 localStorage 读取字符串数组 */
function readStringArray(key: string): string[] {
  try {
    const raw = localStorage.getItem(key)
    if (!raw) return []
    const arr = JSON.parse(raw)
    return Array.isArray(arr) ? arr.filter((s) => typeof s === 'string') : []
  } catch {
    return []
  }
}

/** 写入字符串数组到 localStorage */
function writeStringArray(key: string, value: string[]): void {
  try {
    localStorage.setItem(key, JSON.stringify(value))
  } catch {
    // 忽略存储失败
  }
}

/** 从 localStorage 读取单个字符串（可能为 null） */
function readString(key: string): string | null {
  try {
    return localStorage.getItem(key)
  } catch {
    return null
  }
}

/** 写入单个字符串到 localStorage；值为 null 时移除键 */
function writeString(key: string, value: string | null): void {
  try {
    if (value) {
      localStorage.setItem(key, value)
    } else {
      localStorage.removeItem(key)
    }
  } catch {
    // 忽略存储失败
  }
}

export const useWorkspaceStore = defineStore('workspace', () => {
  /** 后端工作区列表 */
  const workspaces = ref<WorkspaceResponse[]>([])
  /** 工作区列表加载中 */
  const loading = ref(false)
  /** 当前选中的工作区 ID（启动时从 localStorage 恢复） */
  const currentWorkspaceId = ref<string | null>(readString(STORAGE_KEY_CURRENT_WORKSPACE_ID))
  /** 已信任的目录集合 */
  const trustedWorkspaces = ref<Set<string>>(new Set(readStringArray(STORAGE_KEY_TRUSTED)))
  /** 待确认信任的目录（弹框显示用） */
  const pendingTrustCwd = ref<string | null>(null)
  /** 上次新建工作区使用的 cwd（用于新建工作区弹窗默认填充） */
  const lastCwd = ref<string>(readString(STORAGE_KEY_LAST_CWD) ?? '')
  /**
   * 工作区摘要列表（含 session 计数）。
   *
   * 启动时由 loadWorkspaceSummaries 一次性加载，避免为每个 workspace 单独调用 listSessions。
   * 创建/删除 session 时由 session store 调用 incrementSessionCount/decrementSessionCount 增量更新。
   */
  const workspaceSummaries = ref<WorkspaceSummary[]>([])

  /** 当前选中的工作区对象（从 workspaces 列表中查找） */
  const currentWorkspace = computed<WorkspaceResponse | null>(() => {
    if (!currentWorkspaceId.value) return null
    return workspaces.value.find((w) => w.id === currentWorkspaceId.value) ?? null
  })

  /** 当前工作区名称（用于显示） */
  const currentWorkspaceName = computed<string>(() => currentWorkspace.value?.name ?? '无工作区')

  /** 目录是否已信任 */
  function isTrusted(cwd: string): boolean {
    return trustedWorkspaces.value.has(cwd)
  }

  /** 信任目录并持久化（本地缓存 + 后端 settings.json 的 ChatSettings.trustedWorkspaces） */
  function trustDirectory(cwd: string): void {
    trustedWorkspaces.value.add(cwd)
    writeStringArray(STORAGE_KEY_TRUSTED, Array.from(trustedWorkspaces.value))
    // 异步持久化到后端，失败仅记录（下次启动从后端加载会纠正）
    const settingsConfigStore = useSettingsConfigStore()
    settingsConfigStore
      .patchField('trustedWorkspaces', Array.from(trustedWorkspaces.value))
      .catch((e) => console.error('[WORKSPACE] 持久化 trustedWorkspaces 到后端失败', e))
  }

  /**
   * 移除受信任目录（本地缓存 + 后端 settings.json 同步删除）。
   *
   * 采用"先 PATCH 后删本地"策略：PATCH 成功才删除本地 Set 与 localStorage，
   * 失败时本地状态保持不变，避免 workspaceStore.trustedWorkspaces（Set）与
   * settingsConfigStore.settings.trustedWorkspaces（基于后端返回）两个状态不一致。
   *
   * ponytail: 与 trustDirectory 的"乐观更新"模式不同——trustDirectory 是 fire-and-forget
   * （无 await，无法回滚），下次启动从后端加载会纠正；本方法是 async，可精确回滚。
   *
   * @returns 是否持久化成功（用于 UI 反馈）
   */
  async function removeTrustedWorkspace(cwd: string): Promise<boolean> {
    const settingsConfigStore = useSettingsConfigStore()
    const newList = Array.from(trustedWorkspaces.value).filter((p) => p !== cwd)
    const ok = await settingsConfigStore.patchField('trustedWorkspaces', newList)
    if (!ok) {
      console.error('[WORKSPACE] 移除 trustedWorkspaces 持久化失败', settingsConfigStore.error)
      return false
    }
    // PATCH 成功后才同步本地缓存
    trustedWorkspaces.value.delete(cwd)
    writeStringArray(STORAGE_KEY_TRUSTED, Array.from(trustedWorkspaces.value))
    return true
  }

  /**
   * 切换工作目录（用于创建新工作区时选择 cwd）
   *
   * 如果目录未信任，设置 pendingTrustCwd 显示确认弹框。
   */
  function selectDirectory(cwd: string): void {
    if (!isTrusted(cwd)) {
      pendingTrustCwd.value = cwd
      return
    }
    updateLastCwd(cwd)
  }

  /** 确认信任待处理目录 */
  function confirmTrust(): void {
    const cwd = pendingTrustCwd.value
    if (!cwd) return
    trustDirectory(cwd)
    pendingTrustCwd.value = null
    updateLastCwd(cwd)
  }

  /** 更新 lastCwd（本地缓存 + 后端 context.json） */
  function updateLastCwd(cwd: string): void {
    lastCwd.value = cwd
    writeString(STORAGE_KEY_LAST_CWD, cwd)
    const contextStore = useContextStore()
    contextStore
      .patch({ lastCwd: cwd })
      .catch((e) => console.error('[WORKSPACE] 持久化 lastCwd 到后端失败', e))
  }

  /** 取消信任待处理目录 */
  function cancelTrust(): void {
    pendingTrustCwd.value = null
  }

  /** 加载工作区列表 */
  async function loadWorkspaces(): Promise<void> {
    loading.value = true
    try {
      workspaces.value = await apiListWorkspaces()
      // 自检：currentWorkspaceId 若不在新列表中（如 workspaces.json 丢失/被清空），清空避免悬空
      if (currentWorkspaceId.value && !workspaces.value.some((w) => w.id === currentWorkspaceId.value)) {
        updateCurrentWorkspaceId(null)
      }
    } finally {
      loading.value = false
    }
  }

  /**
   * 加载所有工作区摘要（含 session 计数）。
   *
   * 启动时与 loadWorkspaces 并行调用一次，后续创建/删除 session 时只做增量更新，
   * 不重复全量拉取。失败仅记录日志，不阻断启动流程（前端可继续用 workspaces 列表展示）。
   */
  async function loadWorkspaceSummaries(): Promise<void> {
    try {
      workspaceSummaries.value = await apiGetWorkspaceSummaries()
    } catch (e) {
      console.error('[WORKSPACE] 加载 workspace summary 失败', e)
    }
  }

  /**
   * 查询指定工作区的 session 计数。
   * @param workspaceId 工作区 ID
   * @returns session 计数（找不到时返回 0）
   */
  function getSessionCount(workspaceId: string): number {
    return workspaceSummaries.value.find((w) => w.id === workspaceId)?.sessionCount ?? 0
  }

  /**
   * 增加指定工作区的 session 计数（创建 session 成功后由 session store 调用）。
   * @param workspaceId 工作区 ID
   */
  function incrementSessionCount(workspaceId: string): void {
    const summary = workspaceSummaries.value.find((w) => w.id === workspaceId)
    if (summary) {
      summary.sessionCount++
    } else {
      // 工作区尚未在 summaries 中（如新增工作区后未重新拉取）：临时插入一条计数为 1 的摘要
      const ws = workspaces.value.find((w) => w.id === workspaceId)
      if (ws) {
        workspaceSummaries.value = [
          ...workspaceSummaries.value,
          { id: ws.id, name: ws.name, path: ws.cwd, sessionCount: 1 }
        ]
      }
    }
  }

  /**
   * 减少指定工作区的 session 计数（删除 session 成功后由 session store 调用）。
   * @param workspaceId 工作区 ID
   */
  function decrementSessionCount(workspaceId: string): void {
    const summary = workspaceSummaries.value.find((w) => w.id === workspaceId)
    if (summary && summary.sessionCount > 0) {
      summary.sessionCount--
    }
  }

  /**
   * 创建新工作区
   *
   * 创建成功后自动选中新工作区。
   */
  async function createWorkspace(name: string, cwd: string): Promise<WorkspaceResponse> {
    const workspace = await apiCreateWorkspace({ name, cwd })
    workspaces.value = [workspace, ...workspaces.value]
    await selectWorkspace(workspace)
    return workspace
  }

  /**
   * 选择工作区（调用后端 switch 端点：更新 currentWorkspaceId + 预热 skills/agents/rules 缓存）
   *
   * 与清空场景（updateCurrentWorkspaceId(null) 走 patch context）区分：
   * 选中走 switch 端点（带缓存预热），清空走 patch（仅更新运行时上下文）。
   */
  async function selectWorkspace(workspace: WorkspaceResponse): Promise<void> {
    await apiSwitchWorkspace(workspace.id)
    // 后端已更新 currentWorkspaceId（SSOT），本地同步更新
    currentWorkspaceId.value = workspace.id
    writeString(STORAGE_KEY_CURRENT_WORKSPACE_ID, workspace.id)
  }

  /** 删除工作区 */
  async function removeWorkspace(id: string): Promise<void> {
    await apiDeleteWorkspace(id)
    workspaces.value = workspaces.value.filter((w) => w.id !== id)
    if (currentWorkspaceId.value === id) {
      updateCurrentWorkspaceId(null)
    }
  }

  /** 清除当前工作区选择 */
  function clearWorkspace(): void {
    updateCurrentWorkspaceId(null)
  }

  /** 更新当前工作区 ID（本地缓存 + 后端 context.json） */
  function updateCurrentWorkspaceId(id: string | null): void {
    currentWorkspaceId.value = id
    writeString(STORAGE_KEY_CURRENT_WORKSPACE_ID, id)
    const contextStore = useContextStore()
    // null 用空串表示"清空"（后端约定 null=不更新，空串=清空）
    contextStore
      .patch({ currentWorkspaceId: id ?? '' })
      .catch((e) => console.error('[WORKSPACE] 持久化 currentWorkspaceId 到后端失败', e))
  }

  /**
   * 打开系统文件夹选择对话框（Electron dialog）
   * @returns 选择的目录路径，取消则返回 null
   */
  async function openDirectoryPicker(): Promise<string | null> {
    if (!window.electronAPI?.selectDirectory) {
      console.error('[WORKSPACE] electronAPI.selectDirectory 不可用')
      return null
    }
    try {
      const path = await window.electronAPI.selectDirectory()
      return path
    } catch (e) {
      console.error('[WORKSPACE] 选择目录失败', e)
      return null
    }
  }

  /**
   * 应用后端 context.json 加载的运行时状态（lastCwd + currentWorkspaceId）
   *
   * 启动时由 AppLayout 调用，用后端 SSOT 值覆盖本地首屏缓存。
   */
  function applyServerContext(ctx: ContextResponse): void {
    if (ctx.lastCwd != null) {
      lastCwd.value = ctx.lastCwd
      writeString(STORAGE_KEY_LAST_CWD, ctx.lastCwd)
    }
    // currentWorkspaceId：空串视为未选中
    const wid = ctx.currentWorkspaceId
    const resolved = wid && wid.length > 0 ? wid : null
    currentWorkspaceId.value = resolved
    writeString(STORAGE_KEY_CURRENT_WORKSPACE_ID, resolved)
  }

  /**
   * 应用后端 settings.json 加载的 trustedWorkspaces
   *
   * 启动时由 AppLayout 调用，用后端 SSOT 值覆盖本地首屏缓存。
   */
  function applyServerChatSettings(values: ChatSettingsData): void {
    if (Array.isArray(values.trustedWorkspaces)) {
      trustedWorkspaces.value = new Set(values.trustedWorkspaces)
      writeStringArray(STORAGE_KEY_TRUSTED, values.trustedWorkspaces)
    }
  }

  return {
    workspaces,
    loading,
    currentWorkspaceId,
    currentWorkspace,
    currentWorkspaceName,
    pendingTrustCwd,
    lastCwd,
    workspaceSummaries,
    isTrusted,
    selectDirectory,
    confirmTrust,
    cancelTrust,
    loadWorkspaces,
    loadWorkspaceSummaries,
    getSessionCount,
    incrementSessionCount,
    decrementSessionCount,
    createWorkspace,
    selectWorkspace,
    removeWorkspace,
    removeTrustedWorkspace,
    clearWorkspace,
    openDirectoryPicker,
    applyServerContext,
    applyServerChatSettings
  }
})
