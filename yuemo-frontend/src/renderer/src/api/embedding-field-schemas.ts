// Embedding Provider 字段 schema 定义
//
// 对齐 asr-field-schemas 的设计：每种 provider type 定义其 provider 级别和 model 级别的字段 schema，
// 弹窗组件据此动态渲染输入框：
//   - 必填字段标记 *
//   - 选填字段显示默认值作为说明（默认值来自后端 EmbeddingProvider/EmbeddingModelDefinition 兜底逻辑）
//   - 去掉通用 extra 输入框，改由 schema 中具体字段替代
//
// 字段存储约定（保存时由 dialog 组件实现）：
//   - providerFields 中 key === 'apiKey'/'baseUrl'/'timeoutSeconds' → EmbeddingProviderDefinition 顶层字段
//   - providerFields 中其他 key → provider.extra[key]
//   - modelFields 全部 key → model.params[key]
//
// 后端 EmbeddingProviderFactory 支持两种 type（key 必须对齐）：
//   - openai：OpenAI 兼容协议，baseUrl 可指向火山方舟/阿里百炼/OpenAI 官方/硅基流动等，需 apiKey
//   - ollama：本地 Ollama 服务，无需 apiKey
// 模型 params 仅 model（必填）+ dimensions（可选，text-embedding-3 系列支持降维、ollama 也支持）。

/** 字段类型（驱动渲染对应 Naive UI 组件，与 TtsFieldType 一致） */
export type EmbeddingFieldType = 'text' | 'password' | 'number' | 'select' | 'textarea'

/** 单个字段 schema（provider 级 / model 级共用） */
export interface EmbeddingFieldSchema {
  /** 字段名（params 的 key 或 provider 顶层字段名） */
  key: string
  /** 中文标签 */
  label: string
  /** 字段类型 */
  type: EmbeddingFieldType
  /** 是否必填（必填项渲染时追加 * 标记） */
  required: boolean
  /** 默认值（选填字段才有，显示为说明） */
  defaultValue?: string | number
  /** 占位符 */
  placeholder?: string
  /** select 类型的选项 */
  options?: Array<{ label: string; value: string | number }>
  /** 是否允许自由输入（type 为 select 时生效，Combobox 风格：可点选也可输入自定义值） */
  allowCustom?: boolean
  /** 数字字段的最小值 */
  min?: number
  /** 数字字段的最大值 */
  max?: number
  /** 数字字段的步长 */
  step?: number
  /** 字段说明（显示在输入框下方） */
  description?: string
}

/** Provider 类型 schema（一组 providerFields + 一组 modelFields） */
export interface EmbeddingProviderTypeSchema {
  /** provider 类型标识（与后端 EmbeddingProviderFactory switch case 对齐） */
  type: string
  /** 中文标签（用于下拉选项与卡片展示） */
  label: string
  /** API 参考文档 URL（显示在 model 弹窗表单顶部） */
  docUrl?: string
  /**
   * 额度/用量控制台 URL（provider 卡片「查看额度」按钮跳转）。
   * 各厂商剩余额度无公开 API，仅能跳转控制台由用户自行查看；本地 Ollama 不配置。
   */
  quotaUrl?: string
  /**
   * Provider 级字段。
   * apiKey/baseUrl/timeoutSeconds 自动写入 EmbeddingProviderDefinition 顶层字段；
   * 其他字段写入 provider.extra[key]。
   */
  providerFields: EmbeddingFieldSchema[]
  /**
   * Model 级字段。
   * 全部写入 EmbeddingModelDefinition.params[key]。
   */
  modelFields: EmbeddingFieldSchema[]
}

/**
 * OpenAI 兼容端点常见文本向量模型（下拉候选）。
 *
 * 同一 baseUrl 的 OpenAI 兼容服务（OpenAI 官方/阿里百炼/火山方舟/硅基流动等）模型名各不相同，
 * 下拉仅列常见项，开启 allowCustom 允许直接输入自定义模型名（各平台持续上新）。
 */
const COMMON_EMBEDDING_MODEL_OPTIONS: Array<{ label: string; value: string }> = [
  { label: 'text-embedding-3-small（OpenAI，1536 维）', value: 'text-embedding-3-small' },
  { label: 'text-embedding-3-large（OpenAI，3072 维）', value: 'text-embedding-3-large' },
  { label: 'text-embedding-ada-002（OpenAI 旧版，1536 维）', value: 'text-embedding-ada-002' },
  { label: 'text-embedding-v3（阿里百炼，1024 维）', value: 'text-embedding-v3' },
  { label: 'text-embedding-v4（阿里百炼，1024 维）', value: 'text-embedding-v4' },
  { label: 'doubao-embedding-text-240715（火山方舟）', value: 'doubao-embedding-text-240715' },
  { label: 'doubao-embedding-large-text-240915（火山方舟）', value: 'doubao-embedding-large-text-240915' },
  { label: 'BAAI/bge-m3（硅基流动，1024 维）', value: 'BAAI/bge-m3' }
]

/** 所有 Embedding provider 类型的 schema 注册表 */
export const EMBEDDING_PROVIDER_SCHEMAS: Record<string, EmbeddingProviderTypeSchema> = {
  openai: {
    type: 'openai',
    label: 'OpenAI 兼容（OpenAI 官方/火山方舟/阿里百炼/硅基流动等）',
    docUrl: 'https://platform.openai.com/docs/api-reference/embeddings',
    quotaUrl: 'https://platform.openai.com/api-keys',
    providerFields: [
      {
        key: 'apiKey',
        label: 'API Key',
        type: 'password',
        required: true,
        placeholder: 'OpenAI 兼容服务的 API Key',
        description: 'OpenAI 官方/阿里百炼/火山方舟/硅基流动等兼容服务的 Key（各自控制台获取）'
      },
      {
        key: 'baseUrl',
        label: 'Base URL',
        type: 'text',
        required: false,
        defaultValue: 'https://api.openai.com/v1',
        placeholder: '留空使用默认端点',
        description: 'OpenAI 兼容端点，如阿里百炼 https://dashscope.aliyuncs.com/compatible-mode/v1、火山方舟 https://ark.cn-beijing.volces.com/api/v3'
      },
      {
        key: 'timeoutSeconds',
        label: '请求超时（秒）',
        type: 'number',
        required: false,
        defaultValue: 30,
        min: 1,
        step: 1,
        description: '连接/读取超时秒数，默认 30'
      }
    ],
    modelFields: [
      {
        key: 'model',
        label: '模型',
        type: 'select',
        required: true,
        defaultValue: 'text-embedding-3-small',
        allowCustom: true,
        options: COMMON_EMBEDDING_MODEL_OPTIONS,
        placeholder: '选择模型或输入自定义模型名',
        description: '下拉列出常见文本向量模型，也可直接输入你所用服务的模型名'
      },
      {
        key: 'dimensions',
        label: '输出维度',
        type: 'number',
        required: false,
        min: 1,
        max: 8192,
        step: 1,
        description: '可选降维（text-embedding-3 系列支持 1~8192）。留空使用模型默认维度；注意维度变更需重建向量索引'
      }
    ]
  },
  ollama: {
    type: 'ollama',
    label: 'Ollama（本地）',
    docUrl: 'https://github.com/ollama/ollama/blob/main/docs/openai.md',
    // 本地 Ollama 无需 apiKey
    providerFields: [
      {
        key: 'baseUrl',
        label: 'Ollama 地址',
        type: 'text',
        required: false,
        defaultValue: 'http://localhost:11434',
        placeholder: '留空使用默认端点',
        description: 'Ollama 服务地址（默认 http://localhost:11434，需已安装并启动 Ollama）'
      },
      {
        key: 'timeoutSeconds',
        label: '请求超时（秒）',
        type: 'number',
        required: false,
        defaultValue: 30,
        min: 1,
        step: 1,
        description: '连接/读取超时秒数，默认 30'
      }
    ],
    modelFields: [
      {
        key: 'model',
        label: '模型',
        type: 'text',
        required: true,
        placeholder: '如 nomic-embed-text、qwen3-embedding:0.6b',
        description: 'Ollama 中已拉取的 embedding 模型名（ollama pull <模型名> 安装）'
      },
      {
        key: 'dimensions',
        label: '输出维度',
        type: 'number',
        required: false,
        min: 1,
        max: 8192,
        step: 1,
        description: '可选维度（Ollama embedding 模型支持自定义输出维度）。留空使用模型默认维度；注意维度变更需重建向量索引'
      }
    ]
  }
}

/** Embedding provider 类型下拉选项（从 schema 注册表派生） */
export const EMBEDDING_PROVIDER_TYPE_OPTIONS = Object.values(EMBEDDING_PROVIDER_SCHEMAS).map((s) => ({
  label: s.label,
  value: s.type
}))

/** Embedding provider 类型 → 中文标签映射（卡片展示用） */
export const EMBEDDING_TYPE_LABEL: Record<string, string> = Object.fromEntries(
  Object.values(EMBEDDING_PROVIDER_SCHEMAS).map((s) => [s.type, s.label])
)

/** 根据 provider type 取 schema，找不到时返回 null */
export function getEmbeddingProviderSchema(type: string): EmbeddingProviderTypeSchema | null {
  return EMBEDDING_PROVIDER_SCHEMAS[type] ?? null
}

/**
 * 从 EmbeddingProviderDefinition 读取指定 provider 级字段值。
 *
 * apiKey/baseUrl/timeoutSeconds 从顶层字段读取，其他字段从 provider.extra 读取。
 * @returns 字段值（找不到时返回 undefined）
 */
export function readEmbeddingProviderField(
  provider: {
    apiKey: string | null
    baseUrl: string | null
    timeoutSeconds?: number | null
    extra?: Record<string, unknown> | null
  },
  key: string
): unknown {
  if (key === 'apiKey') return provider.apiKey ?? ''
  if (key === 'baseUrl') return provider.baseUrl ?? ''
  if (key === 'timeoutSeconds') return provider.timeoutSeconds ?? ''
  return provider.extra?.[key] ?? ''
}

/**
 * 从 EmbeddingModelDefinition 读取指定 model 级字段值。
 *
 * 所有字段从 model.params 读取，找不到时返回 undefined。
 */
export function readEmbeddingModelField(model: { params: Record<string, unknown> }, key: string): unknown {
  return model.params[key] ?? ''
}

/**
 * 把表单字段值列表写入 EmbeddingProviderDefinition 形态的局部对象。
 *
 * apiKey/baseUrl/timeoutSeconds 写入顶层字段，其他字段写入 extra。
 * @param values 字段值映射（key → value），空串/undefined 不写入
 */
export function buildEmbeddingProviderFields(
  schema: EmbeddingProviderTypeSchema,
  values: Record<string, unknown>
): {
  apiKey: string | null
  baseUrl: string | null
  timeoutSeconds: number | null
  extra: Record<string, unknown>
} {
  let apiKey: string | null = null
  let baseUrl: string | null = null
  let timeoutSeconds: number | null = null
  const extra: Record<string, unknown> = {}

  for (const field of schema.providerFields) {
    const raw = values[field.key]
    if (field.key === 'apiKey') {
      const v = typeof raw === 'string' ? raw.trim() : raw
      apiKey = v ? String(v) : null
    } else if (field.key === 'baseUrl') {
      const v = typeof raw === 'string' ? raw.trim() : raw
      baseUrl = v ? String(v) : null
    } else if (field.key === 'timeoutSeconds') {
      // 顶层数字字段：仅当为合法正整数时写入，否则置 null（后端用默认值 30）
      const n = typeof raw === 'number' ? raw : Number(raw)
      timeoutSeconds = Number.isFinite(n) && n > 0 ? n : null
    } else {
      // 其他 provider 级字段写入 extra
      if (raw !== undefined && raw !== '' && raw !== null) {
        extra[field.key] = raw
      }
    }
  }
  return { apiKey, baseUrl, timeoutSeconds, extra }
}

/**
 * 把表单字段值列表写入 EmbeddingModelDefinition 形态的局部对象。
 *
 * 所有字段写入 params，空串/undefined 不写入。
 */
export function buildEmbeddingModelFields(
  schema: EmbeddingProviderTypeSchema,
  values: Record<string, unknown>
): Record<string, unknown> {
  const params: Record<string, unknown> = {}
  for (const field of schema.modelFields) {
    const raw = values[field.key]
    if (raw !== undefined && raw !== '' && raw !== null) {
      params[field.key] = raw
    }
  }
  return params
}
