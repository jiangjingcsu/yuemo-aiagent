// 段级配置 REST API（对应后端 *ConfigController）
//
// 按功能段拆分 7 个独立端点，每段独立 GET/PATCH，独立校验，独立副作用事件：
//   - GET  /api/config/{segment}          返回 SegmentResponse<T> = { values, metadata }
//   - PATCH /api/config/{segment}         body 是字段路径→值 Map（相对段根，如
//                                          chat 段收 { "compaction.autoCompactThresholdPct": 0.85 }
//                                          而非 { "chat.compaction.autoCompactThresholdPct": ... }）
//                                          返回值是该段的新生效值（仅 values，不含 metadata）
//
// 段类型映射：
//   - appearance → string | null（theme 单字段）
//   - workspaces → string[]（trustedWorkspaces 列表）
//   - model      → ModelSegmentValue（providers + defaultModel + defaultAgent）
//   - tts        → TtsSegmentValue（enabled + defaultModel + providers + bufferSizeChars）
//   - embedding  → EmbeddingSegmentValue（providers，无 enabled 开关、无默认模型）
//   - chat/tools/mcp/agents → Record<string, any> | null（嵌套 section，metadata 驱动表单渲染）
import { request } from './client'
import type {
  AsrSegmentValue,
  EmbeddingSegmentValue,
  EmbeddingTestResult,
  LarkConfigValue,
  ModelSegmentValue,
  SegmentResponse,
  TtsProviderSupport,
  TtsSegmentValue
} from '@renderer/types/api'

/** 业务段值类型（chat/tools/mcp/agents 共用，后端为对应 section record） */
type SectionValue = Record<string, any> | null

// ============ appearance 段（theme 单字段，无副作用） ============

/** 获取 theme 值 + appearance 段字段元数据 */
export function getAppearanceConfig(): Promise<SegmentResponse<string | null>> {
  return request<SegmentResponse<string | null>>('/api/config/appearance')
}

/** PATCH theme 字段（如 { theme: 'dark' }），返回新 theme 值 */
export function patchAppearanceConfig(patches: Record<string, unknown>): Promise<string | null> {
  return request<string | null>('/api/config/appearance', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

// ============ workspaces 段（trustedWorkspaces，无副作用，无元数据） ============

/** 获取 trustedWorkspaces 列表（metadata 为空数组） */
export function getWorkspacesConfig(): Promise<SegmentResponse<string[]>> {
  return request<SegmentResponse<string[]>>('/api/config/workspaces')
}

/** PATCH trustedWorkspaces 字段（整体替换语义，如 { trustedWorkspaces: ['/path/a'] }） */
export function patchWorkspacesConfig(patches: Record<string, unknown>): Promise<string[]> {
  return request<string[]>('/api/config/workspaces', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

// ============ model 段（providers + defaultModel + defaultAgent，副作用：reloadModels） ============

/** 获取 model 段三字段（无元数据） */
export function getModelConfig(): Promise<SegmentResponse<ModelSegmentValue>> {
  return request<SegmentResponse<ModelSegmentValue>>('/api/config/model')
}

/**
 * PATCH model 段字段（三个 key 各为整体替换）。
 * @param patches 如 { providers: {...} } 或 { defaultModel: { provider, model } } 或 { defaultAgent: 'coder' }
 * 后端保存后自动发布 ModelConfigChangedEvent → ChatModelRegistry.reload 让新配置立即生效。
 */
export function patchModelConfig(patches: Record<string, unknown>): Promise<ModelSegmentValue> {
  return request<ModelSegmentValue>('/api/config/model', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

// ============ chat 段（副作用：advisor 热更新 / ChatModel 重建） ============

/** 获取 chat 段生效值 + chat 段字段元数据 */
export function getChatConfig(): Promise<SegmentResponse<SectionValue>> {
  return request<SegmentResponse<SectionValue>>('/api/config/chat')
}

/**
 * PATCH chat 段字段（相对段根路径，如 { "compaction.autoCompactThresholdPct": 0.85 }）。
 * 后端保存后发布 ChatConfigChangedEvent：chunkTimeoutMs 变化热更新 advisor，
 * 其他 llmHttp 超时项变化重建 ChatModel。
 */
export function patchChatConfig(patches: Record<string, unknown>): Promise<SectionValue> {
  return request<SectionValue>('/api/config/chat', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

// ============ web 段（WebSearch/WebFetch，无副作用） ============

/** 获取 web 段生效值（tools().web()）+ web 段字段元数据 */
export function getWebConfig(): Promise<SegmentResponse<SectionValue>> {
  return request<SegmentResponse<SectionValue>>('/api/config/web')
}

/** PATCH web 段字段（相对段根，如 { "search.provider": "bocha" }） */
export function patchWebConfig(patches: Record<string, unknown>): Promise<SectionValue> {
  return request<SectionValue>('/api/config/web', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

// ============ tools 段（无副作用） ============

/** 获取 tools 段生效值 + tools 段字段元数据 */
export function getToolsConfig(): Promise<SegmentResponse<SectionValue>> {
  return request<SegmentResponse<SectionValue>>('/api/config/tools')
}

/** PATCH tools 段字段（相对段根，如 { "bash.timeoutSeconds": 30 }） */
export function patchToolsConfig(patches: Record<string, unknown>): Promise<SectionValue> {
  return request<SectionValue>('/api/config/tools', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

// ============ mcp 段（副作用：enabled 变化时 MCP reload） ============

/** 获取 mcp 段生效值 + mcp 段字段元数据 */
export function getMcpConfig(): Promise<SegmentResponse<SectionValue>> {
  return request<SegmentResponse<SectionValue>>('/api/config/mcp')
}

/**
 * PATCH mcp 段字段（相对段根，如 { enabled: false }）。
 * 后端保存后发布 McpConfigChangedEvent：enabled 真正变化时调 mcpClientManager.reload。
 */
export function patchMcpConfig(patches: Record<string, unknown>): Promise<SectionValue> {
  return request<SectionValue>('/api/config/mcp', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

// ============ agents 段（无副作用） ============

/** 获取 agents 段生效值 + agents 段字段元数据 */
export function getAgentsConfig(): Promise<SegmentResponse<SectionValue>> {
  return request<SegmentResponse<SectionValue>>('/api/config/agents')
}

/** PATCH agents 段字段（相对段根，如 { defaultMaxSteps: 50 }） */
export function patchAgentsConfig(patches: Record<string, unknown>): Promise<SectionValue> {
  return request<SectionValue>('/api/config/agents', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

// ============ memory 段（副作用：embeddingModel 选择变更触发向量库重建；storePath 重启生效，lifecycle/maxExtractLength 即时生效） ============

/** 获取 memory 段生效值 + memory 段字段元数据 */
export function getMemoryConfig(): Promise<SegmentResponse<SectionValue>> {
  return request<SegmentResponse<SectionValue>>('/api/config/memory')
}

/** PATCH memory 段字段（相对段根，如 { "embeddingModel": { "provider": "本地", "model": "本地2" } }） */
export function patchMemoryConfig(patches: Record<string, unknown>): Promise<SectionValue> {
  return request<SectionValue>('/api/config/memory', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

/** markdown 记忆导入/导出结果（imported=导入成功条数；exported=导出条数；skipped=跳过/失败条数） */
export interface MemoryImportExportResult {
  imported: number
  exported: number
  skipped: number
}

/**
 * 从 markdown 文档存储导入记忆到当前生效的向量库（POST /api/memory/import-from-markdown）。
 * 仅 storageMode=vector 且 embedding 可达时可用；document 范式下后端返回 422 业务错误。
 */
export function importMemoriesFromMarkdown(): Promise<MemoryImportExportResult> {
  return request<MemoryImportExportResult>('/api/memory/import-from-markdown', { method: 'POST' })
}

/**
 * 把当前向量库全部记忆导出为 markdown 文档（POST /api/memory/export-to-markdown）。
 * 仅 storageMode=vector 时可用；document 范式下后端返回 422 业务错误。
 */
export function exportMemoriesToMarkdown(): Promise<MemoryImportExportResult> {
  return request<MemoryImportExportResult>('/api/memory/export-to-markdown', { method: 'POST' })
}

// ============ lark 段（副作用：LarkChannelService.reconfigure 热生效连接） ============

/**
 * 获取飞书通道配置（GET /api/config/lark，直接返回 LarkConfigValue，无 SegmentResponse 包装）。
 */
export function getLarkConfig(): Promise<LarkConfigValue> {
  return request<LarkConfigValue>('/api/config/lark')
}

/**
 * PATCH 飞书通道配置（相对段根路径，如 { enabled: true, appId: 'cli_xxx' }）。
 * 后端原子处理：开启通道或启用中变更凭证时，先同步验证凭证，失败返回 422（可读原因）且不落盘；
 * 通过才写盘并发布 LarkConfigChangedEvent → LarkChannelService.reconfigure 热生效。
 */
export function patchLarkConfig(patches: Record<string, unknown>): Promise<LarkConfigValue> {
  return request<LarkConfigValue>('/api/config/lark', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

// ============ asr 段（副作用：AsrProviderRegistry.reload 重建所有 AsrProvider） ============

/** 获取 asr 段三字段（enabled + defaultModel + providers，无元数据） */
export function getAsrConfig(): Promise<SegmentResponse<AsrSegmentValue>> {
  return request<SegmentResponse<AsrSegmentValue>>('/api/config/asr')
}

/**
 * PATCH asr 段字段（三个 key 各为整体替换）。
 * @param patches 如 { enabled: true } 或 { defaultModel: { provider: 'dashscope', model: 'paraformer' } } 或 { providers: {...} }
 * 后端保存后发布 AsrConfigChangedEvent → AsrProviderRegistry.reload 重建所有 AsrProvider 实例。
 */
export function patchAsrConfig(patches: Record<string, unknown>): Promise<AsrSegmentValue> {
  return request<AsrSegmentValue>('/api/config/asr', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

/**
 * 枚举「系统播报」可用的系统音色名（设置页音色字段下拉）。
 *
 * 调后端 GET /api/config/tts/system-voices，返回当前系统已安装的 TTS 音色名
 * （Windows→SAPI5、macOS→say）。不支持的系统或系统无音色时返回空数组。
 *
 * @returns 系统音色名列表
 */
export function getSystemTtsVoices(): Promise<string[]> {
  return request<{ voices: string[] }>('/api/config/tts/system-voices').then((r) => r.voices)
}

/**
 * 获取所有已配置 TTS provider 的环境自检结果（设置页展示"是否支持 + 原因 + 引导"）。
 *
 * 调后端 GET /api/config/tts/status，返回 Map<providerKey, { supported, reason, guidance }>。
 * 前端在加载 TTS 配置页或选中某 provider 时调用，提前提示缺失的运行时依赖（如 edge-tts 未安装），
 * 而非等测试播放时才报错。supported=true 时 reason/guidance 为 null。
 *
 * @returns providerKey → 自检结果
 */
export function getTtsProviderStatus(): Promise<Record<string, TtsProviderSupport>> {
  return request<Record<string, TtsProviderSupport>>('/api/config/tts/status')
}

// ============ tts 段（副作用：TtsProviderRegistry.reload 重建所有 TtsProvider） ============

/** 获取 tts 段四字段（enabled + defaultModel + providers + bufferSizeChars，无元数据） */
export function getTtsConfig(): Promise<SegmentResponse<TtsSegmentValue>> {
  return request<SegmentResponse<TtsSegmentValue>>('/api/config/tts')
}

/**
 * PATCH tts 段字段（四个 key 各为整体替换）。
 * @param patches 如 { enabled: true } 或 { defaultModel: { provider: 'dashscope', model: 'cosyvoice-v1' } } 或 { providers: {...} }
 * 后端保存后发布 TtsConfigChangedEvent → TtsProviderRegistry.reload 重建所有 TtsProvider 实例。
 */
export function patchTtsConfig(patches: Record<string, unknown>): Promise<TtsSegmentValue> {
  return request<TtsSegmentValue>('/api/config/tts', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

/**
 * 测试 TTS 合成（设置页"测试播放"按钮调用）。
 *
 * 调后端 POST /api/config/tts/test，同步合成文本为音频字节，Base64 编码后返回。 后端实际调用 TtsProvider
 * 走真实 HTTP 合成链路，所以本接口同时验证：①TtsProvider 配置/API Key/网络是否正常 ②前端
 * useTtsAudioPlayer 能否解码播放 mp3。失败时 request 抛 Error，调用方 catch 后 message.error。
 *
 * @param text 待合成文本（建议短句，整句合成耗时与文本长度正相关）
 * @param provider 指定 provider key；省略时后端用 defaultModel.provider
 * @param model 指定模型 key；省略时后端用 defaultModel.model
 * @returns base64 编码的音频字节（当前为单个 mp3 文件）
 */
export function testTts(text: string, provider?: string | null, model?: string | null): Promise<string> {
  const body: Record<string, unknown> = { text }
  if (provider) body.provider = provider
  if (model) body.model = model
  console.log('[TTS-TEST] 1. 请求合成', { text, provider, model })
  return request<{ audioBase64: string }>('/api/config/tts/test', {
    method: 'POST',
    body: JSON.stringify(body)
  }).then((r) => {
    const b = r?.audioBase64
    console.log('[TTS-TEST] 2. 收到响应', {
      hasField: !!b,
      length: typeof b === 'string' ? b.length : -1,
      head: typeof b === 'string' ? b.slice(0, 32) : null
    })
    return b
  })
}

// ============ embedding 段（副作用：EmbeddingProviderRegistry 重建模型 + 向量索引切换） ============

/** 获取 embedding 段字段（providers，无元数据） */
export function getEmbeddingConfig(): Promise<SegmentResponse<EmbeddingSegmentValue>> {
  return request<SegmentResponse<EmbeddingSegmentValue>>('/api/config/embedding')
}

/**
 * PATCH embedding 段字段（providers 为整体替换）。
 * @param patches 如 { providers: {...} }
 * 后端保存后发布 EmbeddingConfigChangedEvent → EmbeddingProviderRegistry.reloadAndProbe 重建全部模型实例并探活
 * memory 段选择的模型，再由 MemoryVectorStoreConfig.reload 按模型签名决定是否重建向量索引（新模型不可用则保留旧模型旧索引）。
 */
export function patchEmbeddingConfig(patches: Record<string, unknown>): Promise<EmbeddingSegmentValue> {
  return request<EmbeddingSegmentValue>('/api/config/embedding', {
    method: 'PATCH',
    body: JSON.stringify(patches)
  })
}

/**
 * 测试 Embedding 向量化（设置页"测试"按钮调用）。
 *
 * 调后端 POST /api/config/embedding/test，对测试文本 embed 一次，返回向量维度、前 10 维分量与耗时。
 * 后端实际调用 EmbeddingModel 走真实 HTTP 向量化链路，同时验证：①provider/model 配置、API Key、网络是否正常
 * ②向量是否正常生成（维度/分量）。失败时 request 抛 Error，调用方 catch 后 message.error。
 *
 * @param text 待向量化文本（可为空串，后端默认 ""）
 * @param provider 指定 provider key；省略时后端用 memory.embeddingModel 选择的 provider，仍为空取第一个 provider
 * @param model 指定模型 key；省略时后端用 memory.embeddingModel 选择的 model，仍为空取该 provider 第一个模型
 * @returns 测试结果（向量维度 + 前 10 维分量 + 耗时 ms）
 */
export function testEmbedding(
  text: string,
  provider?: string | null,
  model?: string | null
): Promise<EmbeddingTestResult> {
  const body: Record<string, unknown> = { text }
  if (provider) body.provider = provider
  if (model) body.model = model
  return request<EmbeddingTestResult>('/api/config/embedding/test', {
    method: 'POST',
    body: JSON.stringify(body)
  })
}
