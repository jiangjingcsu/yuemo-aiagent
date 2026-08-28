// 记忆模块类型定义（对齐后端 /api/memories REST API 与 MemoryController DTO）

/** 记忆类型（9 种，对齐设计文档 §5.1） */
export type MemoryType =
  | 'USER_PROFILE'
  | 'USER_PREFERENCE'
  | 'USER_FEEDBACK'
  | 'PROJECT_DECISION'
  | 'PROJECT_PITFALL'
  | 'PROJECT_BUSINESS_RULE'
  | 'SESSION_SUMMARY'
  | 'SESSION_INSIGHT'
  | 'REFERENCE'

/** 记忆作用域（3 层，对齐设计文档 §5.2） */
export type MemoryScope = 'GLOBAL' | 'PROJECT' | 'SESSION'

/** 记忆状态（生命周期状态机，对齐设计文档 §5.4） */
export type MemoryStatus = 'ACTIVE' | 'ARCHIVED' | 'DELETED'

/** 记忆详情（GET /api/memories/{id} 响应，对齐 MemoryResponse） */
export interface MemoryInfo {
  id: string
  content: string
  type: MemoryType
  scope: MemoryScope
  status: MemoryStatus
  importance: number
  accessCount: number
  lastAccessedAt: string
  createdAt: string
  updatedAt: string
  workspaceId: string | null
  sessionId: string | null
  tags: string[]
  source: string
  /** 向量相似度（语义搜索时返回，列表/详情为 undefined） */
  vectorSimilarity?: number
  /** 综合分（向量相似度 + 关键词命中加分，语义搜索时返回，列表/详情为 undefined） */
  combinedScore?: number
}

/** 记忆统计（GET /api/memories/stats 响应，含蒸馏报告） */
export interface MemoryStats {
  total: number
  byStatus: Record<string, number>
  activeCount: number
  archivedCount: number
  deletedCount: number
  /** 蒸馏报告（后端尚未蒸馏时为 null） */
  distill: {
    activeCount: number
    totalCount: number
    daysSinceLastDistill: number
    thresholdReached: boolean
  } | null
}

/** 创建记忆请求（POST /api/memories） */
export interface CreateMemoryRequest {
  content: string
  type: MemoryType
  scope: MemoryScope
  workspaceId?: string
  sessionId?: string
  tags?: string[]
}

/** 更新记忆请求（PUT /api/memories/{id}，字段为 null 则不更新） */
export interface UpdateMemoryRequest {
  content?: string
  importance?: number
}

/** 语义搜索请求（POST /api/memories/search） */
export interface SearchMemoryRequest {
  query: string
  types?: MemoryType[]
  statuses?: MemoryStatus[]
  workspaceId?: string
  topK?: number
  /** 相似度阈值（0.0~1.0，缺省后端默认 0.6） */
  similarityThreshold?: number
}

/** 记忆类型元数据（GET /api/memories/meta 响应，label/desc 由后端唯一维护） */
export interface MemoryTypeMeta {
  name: MemoryType
  label: string
  desc: string
  defaultImportance: number
  sessionType: boolean
}

/**
 * 记忆类型展示颜色（纯视觉属性，仅前端维护）。
 * 标签文案（label/desc）改由后端 /api/memories/meta 下发，避免前后端各维护一份类型文案。
 */
export const MEMORY_TYPE_COLORS: Record<MemoryType, string> = {
  USER_PROFILE: 'success',
  USER_PREFERENCE: 'success',
  USER_FEEDBACK: 'success',
  PROJECT_DECISION: 'info',
  PROJECT_PITFALL: 'warning',
  PROJECT_BUSINESS_RULE: 'info',
  SESSION_SUMMARY: 'default',
  SESSION_INSIGHT: 'default',
  REFERENCE: 'default'
}
