// WebSearch / WebFetch 配置字段 schema 定义
//
// 按用户需求：不同 provider 的 API 参数集合完全不同（bocha 用 apiKey/baseUrl，
// searxng 用 baseUrl，anysearch 用 apiKey/baseUrl），
// 不能对所有 provider 复用同一组参数输入框（否则参数冗余）。
// 本文件为 WebSearch 每个 provider 定义其专属字段 schema，也定义搜索公共字段、
// 兜底/高级字段与 WebFetch 抓取字段，WebSettingsPanel 据此分组动态渲染：
//   - 基础区：搜索 Provider 单选 + 搜索公共字段（timeoutMs/defaultCount/connectTimeoutCapMs）
//   - Provider 专属区：仅渲染当前选中 provider 的字段
//   - 兜底/高级区：Mega 聚合 + 防反爬 + 探针（对所有 provider 生效）
//   - WebFetch 区：抓取 public 字段
//
// 字段值/约束读取策略：
//   - 字段值从 settingsConfigStore.settings.tools.web.* 按路径读取
//   - 数值约束（min/max/step/unit）与合法值从后端 metadata（FieldMeta）按路径获取，
//     字段 label/desc 以本 schema 为准（自包含、简短，必要时用 description 补充说明）

/** 字段渲染类型（驱动 WebSettingsPanel 选择对应 Naive UI 控件） */
export type WebFieldType = 'number' | 'string' | 'password' | 'select'

/** 单个字段 schema（用于 WebSearch provider 专属区 / WebFetch 区） */
export interface WebFieldSchema {
  /** 字段值路径（相对 tools.web.search.<provider>. 之外，此处为完整 tools.web.* 路径） */
  path: string
  /** 中文标签（自包含、简短，能独立表达字段含义） */
  label: string
  /** 字段类型 */
  type: WebFieldType
  /** 占位符 */
  placeholder?: string
  /** 字段说明（显示在输入框下方，用于补充 label 无法简短表达的信息） */
  description?: string
  /** 是否密码类型（type=password 时生效，apiKey 等敏感字段） */
  masked?: boolean
  /**
   * 是否长输入框（URL / API Key / 路径等长内容）：
   * - true：占满可用宽度，description 显示在输入框下方
   * - false（默认）：固定较短宽度，description 显示在输入框右侧
   */
  long?: boolean
}

/** WebSearch Provider 类型 → 专属字段 schema 映射 */
export const WEB_PROVIDER_FIELDS: Record<string, WebFieldSchema[]> = {
  searxng: [
    {
      path: 'tools.web.search.searxng.baseUrl',
      label: 'SearXNG 实例地址',
      type: 'string',
      long: true,
      placeholder: '如 https://searx.example.com',
      description: '自建 SearXNG 元搜索引擎的根地址，需开启 JSON 输出格式'
    }
  ],
  bocha: [
    {
      path: 'tools.web.search.bocha.apiKey',
      label: '博查 API Key',
      type: 'password',
      long: true,
      placeholder: '博查平台申请的 API Key',
      description: '博查 Bocha WebSearch 平台的 API Key，用于鉴权'
    },
    {
      path: 'tools.web.search.bocha.baseUrl',
      label: '博查 API 端点',
      type: 'string',
      long: true,
      placeholder: 'https://api.bochaai.com/v1/web-search',
      description: '博查 WebSearch 接口地址，一般无需修改'
    }
  ],
  anysearch: [
    {
      path: 'tools.web.search.anysearch.apiKey',
      label: 'AnySearch API Key',
      type: 'password',
      long: true,
      placeholder: 'AnySearch 平台申请的 API Key',
      description: 'AnySearch 搜索平台的 API Key，用于鉴权'
    },
    {
      path: 'tools.web.search.anysearch.baseUrl',
      label: 'AnySearch API 端点',
      type: 'string',
      long: true,
      placeholder: 'https://api.anysearch.com/v1/search',
      description: 'AnySearch 搜索接口地址，一般无需修改'
    }
  ]
}

/** WebSearch 公共字段路径（基础区，所有 provider 通用） */
export const WEB_SEARCH_COMMON_FIELDS: string[] = [
  'tools.web.search.timeoutMs',
  'tools.web.search.defaultCount',
  'tools.web.search.connectTimeoutCapMs'
]

/** 兜底/高级区字段路径（Mega 聚合 + 防反爬 + 探针，对所有 provider 生效） */
export const WEB_SEARCH_GLOBAL_FIELDS: string[] = [
  'tools.web.search.mega.perEngineCount',
  'tools.web.search.mega.aggregateTimeoutSeconds',
  'tools.web.search.antiCrawl.delayMinMs',
  'tools.web.search.antiCrawl.delayMaxMs',
  'tools.web.search.health.intervalMs'
]

/** WebFetch 抓取区字段路径（含内容过滤配置） */
export const WEB_FETCH_FIELDS: string[] = [
  'tools.web.fetch.timeoutMs',
  'tools.web.fetch.maxBytes',
  'tools.web.fetch.connectTimeoutCapMs',
  'tools.web.fetch.filter.defaultStrategy',
  'tools.web.fetch.filter.pruning.threshold',
  'tools.web.fetch.filter.pruning.thresholdType',
  'tools.web.fetch.filter.pruning.minWordThreshold',
  'tools.web.fetch.filter.bm25.threshold',
  'tools.web.fetch.filter.bm25.topK',
  'tools.web.fetch.filter.maxFitChars'
]

/** WebSearch Provider 单选下拉选项 */
export const WEB_SEARCH_PROVIDER_OPTIONS: Array<{ label: string; value: string }> = [
  { label: 'searxng（自建元搜索引擎）', value: 'searxng' },
  { label: 'bocha（博查 Bocha）', value: 'bocha' },
  { label: 'anysearch（AnySearch）', value: 'anysearch' }
]

/** 根据 provider type 取专属字段 schema，找不到时返回空数组 */
export function getWebProviderFields(type: string): WebFieldSchema[] {
  return WEB_PROVIDER_FIELDS[type] ?? []
}