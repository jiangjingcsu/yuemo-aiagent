// Model 列表 REST API（对应后端 ModelController）
// 后端返回 {defaultModel, providers: [{provider, providerName, models: [{model, displayName}]}]} 结构，
// 前端 api 层将 providers 拍平为扁平 ModelInfo[]，并解析 defaultModel 供前端初始化选中模型。
import { request } from './client'
import type { ModelInfo, ModelDelivery } from '@renderer/types/session'

/** 后端 /api/models 响应的原始结构 */
interface ModelResponseRaw {
  /** 默认模型（请求未指定 provider/model 时使用），未配置时为 null */
  defaultModel?: {
    provider: string
    providerName: string
    model: string
    displayName: string
    multimodal: boolean
    delivery?: ModelDelivery
  } | null
  providers: Array<{
    provider: string
    providerName: string
    models: Array<{ model: string; displayName: string; multimodal: boolean; delivery?: ModelDelivery }>
  }>
}

/** listModels 返回值：模型列表 + 默认模型 */
export interface ModelListResult {
  models: ModelInfo[]
  defaultModel: ModelInfo | null
}

/** 列出所有可用模型（GET /api/models），拍平为扁平数组，附带默认模型 */
export async function listModels(): Promise<ModelListResult> {
  const raw = await request<ModelResponseRaw>('/api/models')
  const models: ModelInfo[] = []
  for (const p of raw.providers ?? []) {
    for (const m of p.models ?? []) {
      models.push({
        model: m.model,
        displayName: m.displayName,
        provider: p.provider,
        providerName: p.providerName,
        multimodal: m.multimodal,
        delivery: m.delivery
      })
    }
  }
  const dm = raw.defaultModel
  const defaultModel: ModelInfo | null = dm
    ? {
        model: dm.model,
        displayName: dm.displayName,
        provider: dm.provider,
        providerName: dm.providerName,
        multimodal: dm.multimodal,
        delivery: dm.delivery
      }
    : null
  return { models, defaultModel }
}
