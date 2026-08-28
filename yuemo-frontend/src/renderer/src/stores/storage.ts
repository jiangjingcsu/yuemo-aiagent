// Storage store：对象存储配置的加载/编辑/保存
//
// 与 settings-config store 的关系：对象存储配置是独立段（非 SegmentResponse 包装，无 metadata），
// 故单独 store 管理，不并入 settingsConfigStore 的 segmentLoaded 机制。
//
// 与 chatModels 的 provider 一致：只维护 provider 列表，无"启用中"概念。
// 启用的 provider 由各模型通过 delivery.provider 指定，本 store 不关心。
//
// 核心职责：
//   1. fetchConfig()：GET /api/config/storage 加载完整对象存储配置
//   2. patchProvider(patches)：PATCH 部分字段（providers），返回值合并到本地 config
//   3. saveProvider(key, def)：更新单个 provider 定义并整体提交 providers 映射
//   4. addProvider(key, def) / removeProvider(key)：增删 provider（本地修改 + 整体提交）
import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { getStorageConfig, patchStorageConfig } from '@renderer/api/storage'
import type { ObjectStorageSettings, StorageProviderDefinition } from '@renderer/types/api'

/** 默认空配置（前端编辑时使用的初始值） */
function emptyConfig(): ObjectStorageSettings {
  return { providers: {} }
}

export const useStorageStore = defineStore('storage', () => {
  /** 当前对象存储配置 */
  const config = ref<ObjectStorageSettings>(emptyConfig())
  /** 加载中 */
  const loading = ref(false)
  /** 保存中 */
  const saving = ref(false)
  /** 是否已加载 */
  const loaded = ref(false)
  /** 最近一次错误（null 表示无错误） */
  const error = ref<string | null>(null)

  /** provider 列表（转为数组便于 v-for，每项含 key 与定义） */
  const providerList = computed(() =>
    Object.entries(config.value.providers).map(([key, def]) => ({ key, provider: def }))
  )

  /**
   * 加载对象存储配置（GET /api/config/storage）。
   * 已加载时默认跳过（避免重复请求），force=true 时强制重载。
   * @returns 是否加载成功
   */
  async function fetchConfig(force = false): Promise<boolean> {
    if (!force && loaded.value) return true
    loading.value = true
    error.value = null
    try {
      config.value = await getStorageConfig()
      loaded.value = true
      return true
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      return false
    } finally {
      loading.value = false
    }
  }

  /**
   * PATCH 部分字段并合并返回值到本地 config。
   * @param patches { providers: {...} } 整体替换映射
   * @returns 是否持久化成功
   */
  async function patchProvider(patches: Record<string, unknown>): Promise<boolean> {
    saving.value = true
    error.value = null
    try {
      const updated = await patchStorageConfig(patches)
      config.value = updated
      loaded.value = true
      return true
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      return false
    } finally {
      saving.value = false
    }
  }

  /**
   * 更新单个 provider 定义并整体提交 providers 映射。
   * @param key provider 标识
   * @param def 新的 provider 定义
   * @returns 是否持久化成功
   */
  async function saveProvider(key: string, def: StorageProviderDefinition): Promise<boolean> {
    const newProviders = { ...config.value.providers, [key]: def }
    return patchProvider({ providers: newProviders })
  }

  /**
   * 新增 provider（本地修改 + 整体提交 providers 映射）。
   * @param key provider 标识
   * @param def provider 定义
   * @returns 是否持久化成功
   */
  async function addProvider(key: string, def: StorageProviderDefinition): Promise<boolean> {
    if (config.value.providers[key]) {
      error.value = `Provider「${key}」已存在`
      return false
    }
    return saveProvider(key, def)
  }

  /**
   * 删除 provider（本地修改 + 整体提交 providers 映射）。
   * @param key provider 标识
   * @returns 是否持久化成功
   */
  async function removeProvider(key: string): Promise<boolean> {
    const newProviders = { ...config.value.providers }
    delete newProviders[key]
    return patchProvider({ providers: newProviders })
  }

  return {
    config,
    loading,
    saving,
    loaded,
    error,
    providerList,
    fetchConfig,
    patchProvider,
    saveProvider,
    addProvider,
    removeProvider
  }
})
