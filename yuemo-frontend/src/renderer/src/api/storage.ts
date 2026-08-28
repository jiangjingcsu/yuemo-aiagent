// 对象存储配置 REST API（对应后端 ObjectStorageConfigController）
//
// 与段级配置 API（settings-config.ts）的区别：
//   - 段级配置返回 SegmentResponse<T> = { values, metadata }，按段懒加载 + 按段路由 PATCH
//   - 对象存储配置直接返回 ObjectStorageSettings record（无 metadata 包装），PATCH 也返回完整 record
//
// 端点：
//   - GET  /api/config/storage   返回 ObjectStorageSettings（providers 映射）
//   - PATCH /api/config/storage  body 为 { providers: {...} }，返回更新后的完整配置
//
// PATCH 语义：
//   - { providers: { minio: {...} } }：整体替换 providers 映射（后端合并新映射到配置）
// 无全局"启用 provider"概念；启用的 provider 由各模型通过 delivery.provider 指定。
import { request } from './client'
import type { ObjectStorageSettings } from '@renderer/types/api'

/** 获取对象存储配置（GET /api/config/storage） */
export function getStorageConfig(): Promise<ObjectStorageSettings> {
  return request<ObjectStorageSettings>('/api/config/storage')
}

/**
 * PATCH 对象存储配置（PATCH /api/config/storage）。
 *
 * @param patches 支持 { providers: Record<string, StorageProviderDefinition> } 整体替换映射。
 * 后端保存后返回更新后的完整 ObjectStorageSettings。
 * 后端保存后发布 StorageConfigChangedEvent 触发 StorageProviderRegistry.reload 重建 provider 实例。
 */
export function patchStorageConfig(patches: Record<string, unknown>): Promise<ObjectStorageSettings> {
  return request<ObjectStorageSettings>('/api/config/storage', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}
