import type { AsrProviderDefinition } from '@renderer/types/api'

// ASR Provider 字段 schema 定义
//
// 按用户需求："根据 api 中有哪些参数就需要创建这么多参数的输入框"。
// 每个 provider type 的 API 参数集合完全不同（DashScope 用 model/format/sampleRate，
// 百度用 format/rate/dev_pid/cuid），无法用统一字段名描述。
// 本文件为每种 provider type 定义其 provider 级别和 model 级别的字段 schema，
// 弹窗组件据此动态渲染输入框：
//   - 必填字段标记 *
//   - 选填字段显示默认值作为说明（默认值来自后端 AsrProvider 兜底逻辑）
//   - 去掉通用 extra 输入框（用户明确要求），改由 schema 中具体字段替代
//
// 字段存储约定（保存时由 dialog 组件实现）：
//   - providerFields 中 key === 'apiKey'/'baseUrl' → AsrProviderDefinition 顶层字段
//   - providerFields 中其他 key（如 baidu.secretKey） → provider.extra[key]
//   - modelFields 全部 key → model.params[key]
//
// ponytail: 后端 BaiduAsrProvider 从 provider.extra.secretKey 读取，
// 前端 schema 把它显式化为独立 password 字段而非通用 extra 输入框，对后端透明（仍写 extra.secretKey）。

/** 字段类型（驱动渲染对应 Naive UI 组件，与 TtsFieldType 类型一致） */
export type AsrFieldType = 'text' | 'password' | 'number' | 'select' | 'textarea'

/** 单个字段 schema（provider 级 / model 级共用） */
export interface AsrFieldSchema {
  /** 字段名（params 的 key 或 provider 顶层字段名） */
  key: string
  /** 中文标签 */
  label: string
  /** 字段类型 */
  type: AsrFieldType
  /** 是否必填（必填项渲染时追加 * 标记） */
  required: boolean
  /** 默认值（选填字段才有，显示为说明） */
  defaultValue?: string | number
  /** 占位符 */
  placeholder?: string
  /** select 类型的选项 */
  options?: Array<{ label: string; value: string | number }>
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
export interface AsrProviderTypeSchema {
  /** provider 类型标识（与后端 AsrProviderFactory switch case 对齐） */
  type: string
  /** 中文标签（用于下拉选项与卡片展示） */
  label: string
  /** API 参考文档 URL（显示在 model 弹窗表单顶部） */
  docUrl?: string
  /**
   * 额度/用量控制台 URL（provider 卡片「查看额度」按钮跳转）。
   * 各厂商剩余额度无公开 API，仅能跳转控制台由用户自行查看；免费/本地产物（system）不配置。
   */
  quotaUrl?: string
  /**
   * Provider 级字段。
   * apiKey/baseUrl 自动写入 AsrProviderDefinition 顶层字段；
   * 其他字段（如 baidu.secretKey）写入 provider.extra[key]。
   */
  providerFields: AsrFieldSchema[]
  /**
   * Model 级字段。
   * 全部写入 TtsModelDefinition.params[key]（后端复用 TtsModelDefinition 结构）。
   */
  modelFields: AsrFieldSchema[]
}

/** 所有 ASR provider 类型的 schema 注册表 */
// 键序即「类型」下拉的展示顺序：火山引擎置顶（用户偏好），其余按常见度排列。
export const ASR_PROVIDER_SCHEMAS: Record<string, AsrProviderTypeSchema> = {
  volcengine: {
    type: 'volcengine',
    label: '火山引擎（ByteDance 语音识别）',
    docUrl: 'https://console.volcengine.com/speech/new/setting/activate?projectName=default',
    quotaUrl: 'https://console.volcengine.com/speech/new/setting/activate?projectName=default',
    providerFields: [
      {
        key: 'apiKey',
        label: 'API Key',
        type: 'password',
        required: true,
        placeholder: '火山引擎新版控制台 API Key',
        description: 'X-Api-Key，在新版控制台「API Key」管理页创建（无需 appid）'
      },
      {
        key: 'baseUrl',
        label: 'WebSocket 端点',
        type: 'text',
        required: false,
        defaultValue: 'wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async',
        placeholder: '留空使用默认端点',
        description: '火山 v3 双向流式 WebSocket 端点（默认 wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async，优化版）'
      }
    ],
    modelFields: [
      {
        key: 'resourceId',
        label: '模型（Resource ID）',
        type: 'select',
        required: true,
        defaultValue: 'volc.seedasr.sauc.duration',
        options: [
          { label: '2.0 小时版 volc.seedasr.sauc.duration', value: 'volc.seedasr.sauc.duration' },
          { label: '2.0 并发版 volc.seedasr.sauc.concurrent', value: 'volc.seedasr.sauc.concurrent' },
          { label: '1.0 小时版 volc.bigasr.sauc.duration', value: 'volc.bigasr.sauc.duration' },
          { label: '1.0 并发版 volc.bigasr.sauc.concurrent', value: 'volc.bigasr.sauc.concurrent' }
        ],
        placeholder: '请选择模型',
        description: 'X-Api-Resource-Id，2.0 小时版按时长计费（默认），并发版按并发预付费'
      }
      // 音频格式（format/rate）不开放配置：前端固定以流式裸 PCM（16kHz s16le）或批式 WAV 投递，
      // 后端按链路硬编码声明（VolcengineAsrStreamGateway=pcm / VolcengineAsrStreamProvider=wav），
      // 用户配置 format 会造成声明与实际不符 → 火山零识别（历史故障根因）。
    ]
  },
  dashscope: {
    type: 'dashscope',
    label: 'DashScope（阿里云 Paraformer）',
    docUrl: 'https://help.aliyun.com/zh/model-studio/websocket-for-paraformer-real-time-service',
    quotaUrl: 'https://bailian.console.aliyun.com/?tab=costing-balance#/costing-balance/free-quota',
    providerFields: [
      {
        key: 'apiKey',
        label: 'API Key',
        type: 'password',
        required: true,
        placeholder: '阿里云百炼 API Key'
      },
      {
        key: 'baseUrl',
        label: 'WebSocket 端点',
        type: 'text',
        required: false,
        defaultValue: 'wss://dashscope.aliyuncs.com/api-ws/v1/inference',
        placeholder: '留空使用默认端点',
        description: 'DashScope ASR WebSocket 端点（默认 wss://dashscope.aliyuncs.com/api-ws/v1/inference）'
      }
    ],
    modelFields: [
      {
        key: 'model',
        label: '模型',
        type: 'text',
        required: false,
        defaultValue: 'paraformer-realtime-v2',
        placeholder: '如 paraformer-realtime-v2',
        description: '参考 https://help.aliyun.com/zh/model-studio/paraformer'
      },
      {
        key: 'format',
        label: '音频格式',
        type: 'select',
        required: false,
        defaultValue: 'pcm',
        options: [
          { label: 'pcm', value: 'pcm' },
          { label: 'wav', value: 'wav' },
          { label: 'mp3', value: 'mp3' },
          { label: 'm4a', value: 'm4a' }
        ]
      },
      {
        key: 'sampleRate',
        label: '采样率',
        type: 'number',
        required: false,
        defaultValue: 16000,
        min: 8000,
        max: 48000,
        step: 1000,
        description: '单位 Hz，推荐 16000'
      },
      {
        key: 'punctuation_prediction_enabled',
        label: '标点预测',
        type: 'select',
        required: false,
        defaultValue: 'true',
        options: [
          { label: '启用', value: 'true' },
          { label: '禁用', value: 'false' }
        ],
        description: '是否在识别结果中添加标点符号，默认启用'
      },
      {
        key: 'disfluency_removal_enabled',
        label: '过滤语气词',
        type: 'select',
        required: false,
        defaultValue: 'false',
        options: [
          { label: '启用', value: 'true' },
          { label: '禁用', value: 'false' }
        ],
        description: '是否过滤语气词（嗯、啊等），默认禁用'
      },
      {
        key: 'semantic_punctuation_enabled',
        label: '语义断句',
        type: 'select',
        required: false,
        defaultValue: 'false',
        options: [
          { label: '启用', value: 'true' },
          { label: '禁用', value: 'false' }
        ],
        description: '是否启用语义断句（关闭 VAD 断句），默认禁用'
      },
      {
        key: 'max_sentence_silence',
        label: 'VAD 断句静音阈值',
        type: 'number',
        required: false,
        defaultValue: 1300,
        min: 200,
        max: 6000,
        step: 100,
        description: 'VAD 断句静音阈值（ms），200-6000，默认 1300'
      },
      {
        key: 'multi_threshold_mode_enabled',
        label: '多阈值模式',
        type: 'select',
        required: false,
        defaultValue: 'false',
        options: [
          { label: '启用', value: 'true' },
          { label: '禁用', value: 'false' }
        ],
        description: '防止 VAD 断句切割过长，默认禁用'
      },
      {
        key: 'vocabulary_id',
        label: '热词列表 ID',
        type: 'text',
        required: false,
        placeholder: '留空不使用热词',
        description: '自定义热词列表 ID，参考官方文档'
      },
      {
        key: 'inverse_text_normalization_enabled',
        label: '逆文本正则化（ITN）',
        type: 'select',
        required: false,
        defaultValue: 'true',
        options: [
          { label: '启用', value: 'true' },
          { label: '禁用', value: 'false' }
        ],
        description: '将中文数字转换为阿拉伯数字，默认启用'
      },
      {
        key: 'heartbeat',
        label: '心跳包',
        type: 'select',
        required: false,
        defaultValue: 'false',
        options: [
          { label: '启用', value: 'true' },
          { label: '禁用', value: 'false' }
        ],
        description: '持续发送静音音频时保持连接不中断，默认禁用'
      }
    ]
  },
  baidu: {
    type: 'baidu',
    label: '百度短语音识别',
    docUrl: 'https://ai.baidu.com/ai-doc/SPEECH/Qk4nlz2r6',
    quotaUrl: 'https://console.bce.baidu.com/ai-engine',
    providerFields: [
      {
        key: 'apiKey',
        label: 'API Key',
        type: 'password',
        required: true,
        placeholder: '百度智能云 API Key'
      },
      {
        key: 'secretKey',
        label: 'Secret Key',
        type: 'password',
        required: true,
        placeholder: '百度智能云 Secret Key',
        description: '与 API Key 一起换取 access_token（30 天有效，后端自动刷新）'
      },
      {
        key: 'baseUrl',
        label: 'Base URL',
        type: 'text',
        required: false,
        defaultValue: 'https://vop.baidu.com/server_api',
        placeholder: '留空使用默认端点',
        description: '百度语音识别服务端点（默认 https://vop.baidu.com/server_api）'
      }
    ],
    modelFields: [
      {
        key: 'format',
        label: '音频格式',
        type: 'select',
        required: true,
        defaultValue: 'pcm',
        placeholder: '选择音频格式',
        options: [
          { label: 'pcm（推荐）', value: 'pcm' },
          { label: 'wav', value: 'wav' },
          { label: 'amr', value: 'amr' },
          { label: 'm4a', value: 'm4a' }
        ]
      },
      {
        key: 'rate',
        label: '采样率',
        type: 'select',
        required: true,
        defaultValue: 16000,
        options: [
          { label: '16000 Hz（推荐）', value: 16000 },
          { label: '8000 Hz（仅普通话）', value: 8000 }
        ]
      },
      {
        key: 'dev_pid',
        label: '语言模型',
        type: 'select',
        required: false,
        defaultValue: 1537,
        options: [
          { label: '1537 - 普通话（输入法模型，有标点）', value: 1537 },
          { label: '1737 - 英语（无标点）', value: 1737 },
          { label: '1637 - 粤语（有标点）', value: 1637 },
          { label: '1837 - 四川话（有标点）', value: 1837 }
        ],
        description: '识别模型，不填默认 1537（普通话）'
      },
      {
        key: 'cuid',
        label: '用户标识',
        type: 'text',
        required: false,
        placeholder: '留空使用默认值',
        description: '用户唯一标识，用来区分用户，建议填 MAC 地址或 IMEI'
      }
    ]
  },
  system: {
    type: 'system',
    label: 'Windows 系统自带语音识别',
    docUrl: 'https://learn.microsoft.com/zh-cn/dotnet/api/system.speech.recognition.speechrecognitionengine',
    providerFields: [],
    modelFields: [
      {
        key: 'language',
        label: '识别语言',
        type: 'select',
        required: false,
        defaultValue: '',
        options: [
          { label: '系统默认（不指定）', value: '' },
          { label: '中文（zh-CN）', value: 'zh-CN' },
          { label: '英文（en-US）', value: 'en-US' },
          { label: '繁体中文（zh-HK）', value: 'zh-HK' }
        ],
        description: '识别语言区域，需在 Windows 中已安装对应语音识别语言包；留空使用系统默认识别器。音频需为 wav 格式'
      }
    ]
  }
}

/** ASR provider 类型下拉选项（从 schema 注册表派生） */
export const ASR_PROVIDER_TYPE_OPTIONS = Object.values(ASR_PROVIDER_SCHEMAS).map((s) => ({
  label: s.label,
  value: s.type
}))

/** ASR provider 类型 → 中文标签映射（卡片展示用） */
export const ASR_TYPE_LABEL: Record<string, string> = Object.fromEntries(
  Object.values(ASR_PROVIDER_SCHEMAS).map((s) => [s.type, s.label])
)

/** 根据 provider type 取 schema，找不到时返回 null */
export function getAsrProviderSchema(type: string): AsrProviderTypeSchema | null {
  return ASR_PROVIDER_SCHEMAS[type] ?? null
}

/**
 * 从 AsrProviderDefinition 读取指定 provider 级字段值。
 *
 * apiKey/baseUrl 从顶层字段读取，其他字段从 provider.extra 读取。
 * @returns 字段值（找不到时返回 undefined）
 */
export function readAsrProviderField(
  provider: { apiKey: string | null; baseUrl: string | null; extra?: Record<string, unknown> | null },
  key: string
): unknown {
  if (key === 'apiKey') return provider.apiKey ?? ''
  if (key === 'baseUrl') return provider.baseUrl ?? ''
  return provider.extra?.[key] ?? ''
}

/**
 * 从 TtsModelDefinition 读取指定 model 级字段值。
 *
 * 所有字段从 model.params 读取，找不到时返回 undefined。
 * 后端复用 TtsModelDefinition 结构，params 为通用 Map。
 */
export function readAsrModelField(model: { params: Record<string, unknown> }, key: string): unknown {
  return model.params[key] ?? ''
}

/**
 * 把表单字段值列表写入 AsrProviderDefinition 形态的局部对象。
 *
 * apiKey/baseUrl 写入顶层字段，其他字段写入 extra。
 * @param values 字段值映射（key → value），空串/undefined 不写入
 */
export function buildAsrProviderFields(
  schema: AsrProviderTypeSchema,
  values: Record<string, unknown>
): {
  apiKey: string | null
  baseUrl: string | null
  extra: Record<string, unknown>
} {
  let apiKey: string | null = null
  let baseUrl: string | null = null
  const extra: Record<string, unknown> = {}

  for (const field of schema.providerFields) {
    const raw = values[field.key]
    if (field.key === 'apiKey') {
      const v = typeof raw === 'string' ? raw.trim() : raw
      apiKey = v ? String(v) : null
    } else if (field.key === 'baseUrl') {
      const v = typeof raw === 'string' ? raw.trim() : raw
      baseUrl = v ? String(v) : null
    } else {
      // 其他 provider 级字段（如 baidu.secretKey）写入 extra
      if (raw !== undefined && raw !== '' && raw !== null) {
        extra[field.key] = raw
      }
    }
  }
  return { apiKey, baseUrl, extra }
}

/**
 * 把表单字段值列表写入 TtsModelDefinition 形态的局部对象。
 *
 * 所有字段写入 params，空串/undefined 不写入。
 */
export function buildAsrModelFields(
  schema: AsrProviderTypeSchema,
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

/**
 * 解析 ASR 模型投递方式（delivery）。
 *
 * 优先用传入的 providerKey/modelKey；为空时回退 defaultModel。返回 "base64" 或 "url"。
 * 未显式配置时默认 "base64"（与前端「投递方式」默认 Base64 的策略一致）。
 * 供 useVoiceInput（默认模型）与 SettingsView ASR 测试（选中模型）共用，保证两端判定一致。
 */
export function resolveAsrDelivery(
  asr: {
    providers: Record<string, AsrProviderDefinition>
    defaultModel?: { provider: string; model: string } | null
  } | null | undefined,
  providerKey?: string | null,
  modelKey?: string | null
): string {
  if (!asr) return 'base64'
  const pKey = providerKey || asr.defaultModel?.provider
  const mKey =
    modelKey || (pKey && pKey === asr.defaultModel?.provider ? asr.defaultModel.model : undefined)
  const model = pKey && mKey ? asr.providers[pKey]?.models?.[mKey] : undefined
  return model?.delivery === 'url' ? 'url' : 'base64'
}