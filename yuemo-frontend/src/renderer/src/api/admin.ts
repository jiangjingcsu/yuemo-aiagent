// 资源重载 REST API（对应后端 ReloadController）
//
// 对齐后端 POST /api/admin/reload/{resource} 端点：
//   - POST /api/admin/reload/models     重载模型配置（ChatModel + ChatClient 全部重建）
//   - POST /api/admin/reload/agents     重载 Agent 定义（内置 + 用户级 + 清空项目级缓存）
//   - POST /api/admin/reload/skills     重载 Skill 定义（内置 + 用户级 + 清空项目级缓存）
//   - POST /api/admin/reload/tools      重载工具描述与 Schema（清空缓存）
//   - POST /api/admin/reload/rules      重载规则定义（全局重新读盘 + 清空所有项目级缓存）
//   - POST /api/admin/reload/yuemo-md   重载 Yuemo.md（全局重新读盘 + 清空所有项目级缓存）
//
// 与各资源 store 的 fetch* 方法的区别：
//   - fetch* 只拉前端列表数据（GET /api/xxx），后端不重新读盘
//   - reload* 通知后端重新读盘/重建缓存，再由调用方主动 fetch 拿最新数据
import { request } from './client'

/** 后端 ReloadResponse 响应（record 镜像） */
export interface ReloadResponse {
  /** 是否成功 */
  success: boolean
  /** 刷新的资源类型（models/agents/skills/tools/rules/yuemo-md） */
  resource: string
  /** 描述信息 */
  message: string
  /** 操作时间戳（ISO-8601） */
  timestamp: string
}

/** 重载模型配置（POST /api/admin/reload/models） */
export function reloadModels(): Promise<ReloadResponse> {
  return request<ReloadResponse>('/api/admin/reload/models', { method: 'POST' })
}

/** 重载 Agent 定义（POST /api/admin/reload/agents） */
export function reloadAgents(): Promise<ReloadResponse> {
  return request<ReloadResponse>('/api/admin/reload/agents', { method: 'POST' })
}

/** 重载 Skill 定义（POST /api/admin/reload/skills） */
export function reloadSkills(): Promise<ReloadResponse> {
  return request<ReloadResponse>('/api/admin/reload/skills', { method: 'POST' })
}

/** 重载 Tool 描述与 Schema（POST /api/admin/reload/tools） */
export function reloadTools(): Promise<ReloadResponse> {
  return request<ReloadResponse>('/api/admin/reload/tools', { method: 'POST' })
}

/** 重载规则定义（POST /api/admin/reload/rules） */
export function reloadRules(): Promise<ReloadResponse> {
  return request<ReloadResponse>('/api/admin/reload/rules', { method: 'POST' })
}

/** 重载 Yuemo.md（POST /api/admin/reload/yuemo-md） */
export function reloadYuemoMd(): Promise<ReloadResponse> {
  return request<ReloadResponse>('/api/admin/reload/yuemo-md', { method: 'POST' })
}

/** 重载 TTS Provider（重建全部 TtsProvider 实例，POST /api/admin/reload/tts） */
export function reloadTts(): Promise<ReloadResponse> {
  return request<ReloadResponse>('/api/admin/reload/tts', { method: 'POST' })
}

/** 重载 ASR Provider（重建全部 AsrProvider 实例，POST /api/admin/reload/asr） */
export function reloadAsr(): Promise<ReloadResponse> {
  return request<ReloadResponse>('/api/admin/reload/asr', { method: 'POST' })
}

/** 重载 Embedding Provider（重建全部 EmbeddingModel 实例 + 向量索引切换，POST /api/admin/reload/embedding） */
export function reloadEmbedding(): Promise<ReloadResponse> {
  return request<ReloadResponse>('/api/admin/reload/embedding', { method: 'POST' })
}
