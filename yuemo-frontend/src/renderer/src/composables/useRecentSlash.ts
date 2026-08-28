/**
 * 最近使用 slash 命令/技能的 localStorage 读写 composable。
 *
 * 按 workspaceId 隔离存储，记录用户在 slash 菜单中选中的命令/技能，
 * 按 lastUsedAt 降序排列，显示时取前 3 条。
 */
import { ref } from 'vue'
import type { ResourceScope } from '@renderer/types/api'
import type { ReferenceType } from '@renderer/components/layout/slash/registry'

/** 最近使用条目 */
export interface RecentItem {
  /** 条目类型（引用类型，与 SlashMenuItem.type 对齐） */
  type: ReferenceType
  /** 命令或技能名称 */
  name: string
  /** 来源标识 */
  source: ResourceScope
  /** 最后使用时间戳（Date.now()） */
  lastUsedAt: number
}

/** localStorage 最多保留条数（显示时取前 3，多保留一些避免频繁截断） */
const MAX_RECENT = 20

/** 显示时取前 N 条 */
const DISPLAY_LIMIT = 3

/**
 * 构造指定 workspace 的 localStorage key。
 * workspaceId 为空时用 'default' 兜底（理论上不会出现，因 slash 菜单仅在已有 workspace 时触发）。
 */
function storageKey(workspaceId: string): string {
  return `yuemo:recent-slash:${workspaceId || 'default'}`
}

/** 读取 localStorage 中的最近使用列表 */
function readFromStorage(workspaceId: string): RecentItem[] {
  try {
    const raw = localStorage.getItem(storageKey(workspaceId))
    if (!raw) return []
    const parsed = JSON.parse(raw)
    if (!Array.isArray(parsed)) return []
    return parsed as RecentItem[]
  } catch {
    return []
  }
}

/** 写入 localStorage */
function writeToStorage(workspaceId: string, items: RecentItem[]): void {
  try {
    localStorage.setItem(storageKey(workspaceId), JSON.stringify(items))
  } catch {
    // localStorage 满或被禁用时静默忽略
  }
}

/**
 * 最近使用 slash 命令/技能 composable。
 *
 * 用法：
 * ```ts
 * const { recentItems, addRecent } = useRecentSlash(workspaceId)
 * // 选中某项后记录
 * addRecent({ type: 'skill', name: 'code-review', source: 'project' })
 * // 菜单展示取 recentItems.value（已按 lastUsedAt 降序，最多 DISPLAY_LIMIT 条）
 * ```
 */
export function useRecentSlash(workspaceId: string) {
  const recentItems = ref<RecentItem[]>(readFromStorage(workspaceId))

  /**
   * 添加一条最近使用记录。
   *
   * 同名同类型去重（保留最近一次），按 lastUsedAt 降序排列，截断至 MAX_RECENT。
   * 同步写入 localStorage。
   */
  function addRecent(item: Omit<RecentItem, 'lastUsedAt'>): void {
    const full: RecentItem = { ...item, lastUsedAt: Date.now() }
    // 去重：移除同名同类型的旧记录
    const filtered = recentItems.value.filter(
      (r) => !(r.type === full.type && r.name === full.name)
    )
    // 前插（最新的在最前）
    filtered.unshift(full)
    // 截断
    const truncated = filtered.slice(0, MAX_RECENT)
    recentItems.value = truncated
    writeToStorage(workspaceId, truncated)
  }

  /** 取前 DISPLAY_LIMIT 条用于菜单展示 */
  function getDisplayItems(): RecentItem[] {
    return recentItems.value.slice(0, DISPLAY_LIMIT)
  }

  return {
    /** 全部最近使用记录（按 lastUsedAt 降序） */
    recentItems,
    /** 添加一条最近使用记录 */
    addRecent,
    /** 取前 3 条用于菜单展示 */
    getDisplayItems
  }
}
