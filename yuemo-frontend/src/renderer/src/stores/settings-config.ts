// Settings Config store：管理 ~/.yuemoagent/settings.json 的加载/编辑/保存
//
// 按功能段拆分（对应后端 7 个 *ConfigController）：
//   1. fetchSegment(segment)：按段懒加载，GET /api/config/{segment}，合并到聚合 settings/metadata
//   2. fetchSettings()：兼容方法，并发拉所有段（force=true，用于强制全量重载场景）
//   3. patchSettings(patches)：按 patches key 前缀路由到对应段 PATCH，按段更新聚合 settings
//   4. patchField(path, value)：单字段 PATCH 便捷方法（settings.ts 改 theme、workspace.ts 改 trustedWorkspaces 用）
//   5. saveSettings()：便捷封装，整体提交模型配置三字段（providers/defaultModel/defaultAgent）
//
// 状态策略：
//   - settings: 聚合 ChatSettingsData（8 字段），所有段合并后的完整快照，ConfigSection 按 path 取值
//   - metadata: 聚合 FieldMeta 列表（所有已加载段的元数据合并），ConfigSection 按 group 过滤
//   - segmentLoaded: per-segment 加载标记，避免重复请求（按 tab 懒加载用）
//   - loaded: 是否已成功加载任一段（调试/未来扩展用）
//   - isEmpty: 检测 providers 是否为空（调试/未来扩展用；AppLayout 启动跳转用 modelStore.models 判断）
import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import {
  getAgentsConfig,
  getAppearanceConfig,
  getAsrConfig,
  getChatConfig,
  getEmbeddingConfig,
  getMcpConfig,
  getModelConfig,
  getToolsConfig,
  getTtsConfig,
  getWebConfig,
  getWorkspacesConfig,
  getMemoryConfig,
  patchAgentsConfig,
  patchAppearanceConfig,
  patchAsrConfig,
  patchChatConfig,
  patchEmbeddingConfig,
  patchMcpConfig,
  patchModelConfig,
  patchToolsConfig,
  patchTtsConfig,
  patchWebConfig,
  patchWorkspacesConfig,
  patchMemoryConfig
} from '@renderer/api/settings-config'
import type {
  AsrSegmentValue,
  ChatSettingsData,
  ChatSettingsModel,
  ChatSettingsProvider,
  ConfigSegment,
  EmbeddingSegmentValue,
  FieldMeta,
  ModelSegmentValue,
  TtsSegmentValue
} from '@renderer/types/api'

/** 默认空配置（前端编辑时使用的初始值，11 字段兜底） */
function emptySettings(): ChatSettingsData {
  return {
    chatModels: null,
    theme: null,
    trustedWorkspaces: [],
    chat: null,
    tools: null,
    mcp: null,
    ttsModels: null,
    asrModels: null,
    embeddingModels: null,
    memory: null
  }
}

/** 段路径前缀 → 段标识映射（用于 patchSettings 按 key 前缀路由） */
const PATH_PREFIX_TO_SEGMENT: Array<{ prefix: string; segment: ConfigSegment }> = [
  // web 段必须排在 tools 段之前：tools.web.* 字段路由到独立 web 段而非 tools 段
  { prefix: 'tools.web.', segment: 'web' },
  { prefix: 'chat.', segment: 'chat' },
  { prefix: 'tools.', segment: 'tools' },
  { prefix: 'mcp.', segment: 'mcp' },
  { prefix: 'agents.', segment: 'agents' },
  { prefix: 'memory.', segment: 'memory' }
]

/** 顶层 key → 段标识映射（无点分的顶层字段） */
const TOP_KEY_TO_SEGMENT: Record<string, ConfigSegment> = {
  theme: 'appearance',
  trustedWorkspaces: 'workspaces',
  providers: 'model',
  defaultModel: 'model',
  defaultAgent: 'model'
  // ponytail: tts 段四字段（enabled/defaultModel/providers/bufferSizeChars）不放进通用路由——
  // providers/defaultModel 与 model 段字段名冲突会路由错段。TTS tab 内直接调 patchTtsConfig。
  // asr 同理。
}

/** 按 patches 的 key 前缀分组为 per-segment patches（相对段根路径） */
function groupPatchesBySegment(patches: Record<string, unknown>): Map<ConfigSegment, Record<string, unknown>> {
  const grouped = new Map<ConfigSegment, Record<string, unknown>>()
  for (const [key, value] of Object.entries(patches)) {
    const seg = resolveSegmentByKey(key)
    if (!seg) continue
    const relativeKey = stripSegmentPrefix(key, seg)
    const bucket = grouped.get(seg) ?? {}
    bucket[relativeKey] = value
    grouped.set(seg, bucket)
  }
  return grouped
}

/** 按 key 解析所属段（先匹配点分前缀，再匹配顶层 key） */
function resolveSegmentByKey(key: string): ConfigSegment | null {
  for (const { prefix, segment } of PATH_PREFIX_TO_SEGMENT) {
    if (key.startsWith(prefix)) return segment
  }
  return TOP_KEY_TO_SEGMENT[key] ?? null
}

/** 去掉段前缀得到相对段根路径（如 "chat.ask.timeoutSeconds" → "ask.timeoutSeconds"） */
function stripSegmentPrefix(key: string, segment: ConfigSegment): string {
  for (const { prefix, segment: seg } of PATH_PREFIX_TO_SEGMENT) {
    if (seg === segment && key.startsWith(prefix)) return key.slice(prefix.length)
  }
  return key // 顶层段（appearance/workspaces/model）路径即完整路径
}

export const useSettingsConfigStore = defineStore('settingsConfig', () => {
  /** 当前编辑中的 ChatSettings（前端表单数据源，与后端同步，8 字段） */
  const settings = ref<ChatSettingsData>(emptySettings())
  /** 字段元数据列表（所有已加载段的 FieldMeta 合并，驱动表单动态渲染） */
  const metadata = ref<FieldMeta[]>([])
  /** 加载中 */
  const loading = ref(false)
  /** 保存中 */
  const saving = ref(false)
  /** 是否已成功加载任一段（首次加载完成后置 true，用于判断是否已配置） */
  const loaded = ref(false)
  /** 最近一次错误（null 表示无错误） */
  const error = ref<string | null>(null)

  /** per-segment 加载标记（避免重复请求，按 tab 懒加载用） */
  const segmentLoaded = ref<Record<ConfigSegment, boolean>>({
    appearance: false,
    workspaces: false,
    model: false,
    chat: false,
    web: false,
    tools: false,
    mcp: false,
    agents: false,
    tts: false,
    asr: false,
    embedding: false,
    memory: false
  })

  /** 是否未配置任何 provider（启动时检查跳转设置页的判定条件） */
  const isEmpty = computed(() => Object.keys(settings.value.chatModels?.providers ?? {}).length === 0)

  /**
   * 按段加载配置（GET /api/config/{segment}），合并到聚合 settings/metadata。
   *
   * 已加载的段默认跳过（避免重复请求），force=true 时强制重载。
   * 合并语义：段返回值覆盖 settings 对应字段；段 metadata 替换 metadata 中同 group 的旧条目。
   *
   * @param segment 配置段标识
   * @param force 是否强制重载（忽略 segmentLoaded 标记）
   * @returns 是否加载成功
   */
  async function fetchSegment(segment: ConfigSegment, force = false): Promise<boolean> {
    if (!force && segmentLoaded.value[segment]) return true
    loading.value = true
    error.value = null
    try {
      const resp = await doGetSegment(segment)
      applySegmentValues(segment, resp.values)
      applySegmentMetadata(segment, resp.metadata)
      segmentLoaded.value = { ...segmentLoaded.value, [segment]: true }
      loaded.value = true
      return true
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      return false
    } finally {
      loading.value = false
    }
  }

  /** 按段调用对应 GET API */
  async function doGetSegment(segment: ConfigSegment): Promise<{ values: unknown; metadata: FieldMeta[] }> {
    switch (segment) {
      case 'appearance': {
        const r = await getAppearanceConfig()
        return { values: r.values, metadata: r.metadata }
      }
      case 'workspaces': {
        const r = await getWorkspacesConfig()
        return { values: r.values, metadata: r.metadata }
      }
      case 'model': {
        const r = await getModelConfig()
        return { values: r.values, metadata: r.metadata }
      }
      case 'chat': {
        const r = await getChatConfig()
        return { values: r.values, metadata: r.metadata }
      }
      case 'web': {
        const r = await getWebConfig()
        return { values: r.values, metadata: r.metadata }
      }
      case 'tools': {
        const r = await getToolsConfig()
        return { values: r.values, metadata: r.metadata }
      }
      case 'mcp': {
        const r = await getMcpConfig()
        return { values: r.values, metadata: r.metadata }
      }
      case 'agents': {
        const r = await getAgentsConfig()
        return { values: r.values, metadata: r.metadata }
      }
      case 'tts': {
        const r = await getTtsConfig()
        return { values: r.values, metadata: r.metadata }
      }
      case 'asr': {
        const r = await getAsrConfig()
        return { values: r.values, metadata: r.metadata }
      }
      case 'embedding': {
        const r = await getEmbeddingConfig()
        return { values: r.values, metadata: r.metadata }
      }
      case 'memory': {
        const r = await getMemoryConfig()
        return { values: r.values, metadata: r.metadata }
      }
    }
  }

  /** 按段把返回值合并到聚合 settings 对应字段 */
  function applySegmentValues(segment: ConfigSegment, values: unknown): void {
    switch (segment) {
      case 'appearance':
        settings.value = { ...settings.value, theme: values as string | null }
        break
      case 'workspaces':
        settings.value = { ...settings.value, trustedWorkspaces: values as string[] }
        break
      case 'model':
        settings.value = { ...settings.value, chatModels: values as ModelSegmentValue }
        break
      case 'chat':
        settings.value = { ...settings.value, chat: values as Record<string, any> | null }
        break
      case 'web':
        // web 段返回 tools().web()（{search, fetch}），聚合到 settings.tools.web 供
        // ConfigSection 按 tools.web.* 路径取值
        settings.value = {
          ...settings.value,
          tools: { ...(settings.value.tools ?? {}), web: (values as Record<string, any>) ?? null }
        }
        break
      case 'tools':
        settings.value = { ...settings.value, tools: values as Record<string, any> | null }
        break
      case 'mcp':
        settings.value = { ...settings.value, mcp: values as Record<string, any> | null }
        break
      case 'agents':
        // ponytail: 当前 agents tab 无 ConfigSection 消费（仅展示 Agent 列表），段值不存储；
        // 未来新增 ConfigSection(group="agents") 时，在 ChatSettingsData 加 agents 字段并在此赋值
        break
      case 'tts':
        settings.value = { ...settings.value, ttsModels: values as TtsSegmentValue }
        break
      case 'asr':
        settings.value = { ...settings.value, asrModels: values as AsrSegmentValue }
        break
      case 'embedding':
        settings.value = { ...settings.value, embeddingModels: values as EmbeddingSegmentValue }
        break
      case 'memory':
        // memory 段返回 current().memory()（{enabled, embeddingModel, storePath, maxExtractLength, lifecycle}），
        // 聚合到 settings.memory 供 ConfigSection 按 memory.* 路径取值
        settings.value = { ...settings.value, memory: (values as Record<string, any>) ?? null }
        break
    }
  }

  /** 按段把 metadata 合并到聚合 metadata（替换同 group 旧条目） */
  function applySegmentMetadata(segment: ConfigSegment, segmentMetadata: FieldMeta[]): void {
    if (segmentMetadata.length === 0) return
    // 段对应的 group 名与段标识相同（appearance/chat/tools/mcp/agents），workspaces/model 段无 metadata
    const group = segment
    const filtered = metadata.value.filter((m) => m.group !== group)
    metadata.value = [...filtered, ...segmentMetadata]
  }

  /**
   * 兼容方法：并发拉取所有段（force=true 忽略 segmentLoaded 标记）。
   *
   * 当前 AppLayout 启动只拉 appearance + workspaces 两段（启动必需字段），其他段按 tab 懒加载，
   * 此方法保留用于需要强制全量重载的场景（如调试、未来批量校验）。
   */
  async function fetchSettings(): Promise<void> {
    loading.value = true
    error.value = null
    try {
      const segments: ConfigSegment[] = ['appearance', 'workspaces', 'model', 'chat', 'web', 'tools', 'mcp', 'agents', 'tts', 'asr', 'embedding', 'memory']
      await Promise.all(segments.map((s) => fetchSegment(s, true)))
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
    } finally {
      loading.value = false
    }
  }

  /**
   * 部分更新 ChatSettings（按 patches key 前缀路由到对应段 PATCH /api/config/{segment}）。
   *
   * @param patches 字段路径→值映射，如 { "chat.ask.timeoutSeconds": 60 } 或 { "providers": {...} }
   * @returns 是否持久化成功；成功时按段合并返回值到 settings.value
   *
   * ponytail: 桌面端单用户场景，不做 PATCH 并发控制，快速连续操作时最后一次生效。
   * 按段路由后，每段 PATCH 返回该段新生效值，按段更新 settings 对应字段（非整体覆盖）。
   */
  async function patchSettings(patches: Record<string, unknown>): Promise<boolean> {
    saving.value = true
    error.value = null
    try {
      const grouped = groupPatchesBySegment(patches)
      if (grouped.size === 0) {
        error.value = '未识别的配置字段路径'
        return false
      }
      // 串行执行各段 PATCH（避免并发写盘冲突；段间无依赖，但串行更安全）
      for (const [segment, segPatches] of grouped) {
        const updated = await doPatchSegment(segment, segPatches)
        applySegmentValues(segment, updated)
        // 段 PATCH 成功后标记该段已加载（值已同步）
        segmentLoaded.value = { ...segmentLoaded.value, [segment]: true }
      }
      return true
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      return false
    } finally {
      saving.value = false
    }
  }

  /** 按段调用对应 PATCH API，返回该段新生效值 */
  async function doPatchSegment(segment: ConfigSegment, patches: Record<string, unknown>): Promise<unknown> {
    switch (segment) {
      case 'appearance':
        return patchAppearanceConfig(patches)
      case 'workspaces':
        return patchWorkspacesConfig(patches)
      case 'model':
        return patchModelConfig(patches)
      case 'chat':
        return patchChatConfig(patches)
      case 'web':
        return patchWebConfig(patches)
      case 'tools':
        return patchToolsConfig(patches)
      case 'mcp':
        return patchMcpConfig(patches)
      case 'agents':
        return patchAgentsConfig(patches)
      case 'tts':
        return patchTtsConfig(patches)
      case 'asr':
        return patchAsrConfig(patches)
      case 'embedding':
        return patchEmbeddingConfig(patches)
      case 'memory':
        return patchMemoryConfig(patches)
    }
  }

  /**
   * 单字段 PATCH 便捷方法。
   *
   * @param path 字段路径（如 "theme"、"chat.ask.timeoutSeconds"）
   * @param value 字段新值
   * @returns 是否持久化成功
   */
  async function patchField(path: string, value: unknown): Promise<boolean> {
    return patchSettings({ [path]: value })
  }

  /**
   * 整体提交模型配置三字段（providers/defaultModel/defaultAgent）。
   *
   * 便捷封装：SettingsView/EditModelDialog/AddModelDialog/EditProviderDialog 等模型编辑场景
   * 完成本地增删改后调此方法持久化。内部走 PATCH /api/config/model 整体替换三字段。
   *
   * @returns 是否持久化成功
   */
  async function saveSettings(): Promise<boolean> {
    const cm = settings.value.chatModels
    // 守卫：model 段未加载时 chatModels 为 null，提交 {providers:{},defaultModel:null,defaultAgent:null}
    // 会导致后端 cleanupEmptyObjects 级联删除 chatModels（详见 chatModels 误清空 bug 分析）。拒绝提交。
    if (!cm) {
      error.value = '模型配置未加载，无法保存'
      console.warn('[saveSettings] chatModels 为 null，拒绝提交空三字段以防误清空')
      return false
    }
    return patchSettings({
      providers: cm.providers ?? {},
      defaultModel: cm.defaultModel ?? null,
      defaultAgent: cm.defaultAgent ?? null
    })
  }

  /**
   * 整体提交 TTS 配置五字段（defaultModel/providers/bufferSizeChars/triggerPolicy/maxConcurrentSynthesis）。
   *
   * 便捷封装：SettingsView TTS tab 编辑场景完成本地增删改后调此方法持久化。
   * 走 doPatchSegment('tts', ...) 整体替换五字段，后端发布 TtsConfigChangedEvent
   * 触发 TtsProviderRegistry.reload 重建所有 TtsProvider 实例。
   *
   * ponytail: tts 段字段名与 model 段冲突（providers/defaultModel），不走通用 patchSettings 路由,
   * 直接走 doPatchSegment('tts', ...) 显式指定段。
   *
   * @returns 是否持久化成功
   */
  async function saveTts(): Promise<boolean> {
    saving.value = true
    error.value = null
    try {
      const tts = settings.value.ttsModels
      if (!tts) return false
      const updated = await doPatchSegment('tts', {
        defaultModel: tts.defaultModel,
        providers: tts.providers,
        bufferSizeChars: tts.bufferSizeChars,
        triggerPolicy: tts.triggerPolicy,
        maxConcurrentSynthesis: tts.maxConcurrentSynthesis
      })
      applySegmentValues('tts', updated)
      segmentLoaded.value = { ...segmentLoaded.value, tts: true }
      return true
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      return false
    } finally {
      saving.value = false
    }
  }

  /**
   * 整体提交 ASR 配置两字段（defaultModel/providers）。
   *
   * 便捷封装：SettingsView ASR tab 编辑场景完成本地增删改后调此方法持久化。
   * 走 doPatchSegment('asr', ...) 整体替换两字段，后端发布 AsrConfigChangedEvent
   * 触发 AsrProviderRegistry.reload 重建所有 AsrProvider 实例。
   *
   * ponytail: asr 段字段名与 model 段冲突（providers/defaultModel），不走通用 patchSettings 路由，
   * 直接走 doPatchSegment('asr', ...) 显式指定段。
   *
   * @returns 是否持久化成功
   */
  async function saveAsr(): Promise<boolean> {
    saving.value = true
    error.value = null
    try {
      const asr = settings.value.asrModels
      if (!asr) return false
      const updated = await doPatchSegment('asr', {
        defaultModel: asr.defaultModel,
        providers: asr.providers
      })
      applySegmentValues('asr', updated)
      segmentLoaded.value = { ...segmentLoaded.value, asr: true }
      return true
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      return false
    } finally {
      saving.value = false
    }
  }

  /**
   * 整体提交 Embedding 配置（providers）。
   *
   * 便捷封装：SettingsView Embedding tab 编辑场景完成本地增删改后调此方法持久化。
   * 走 doPatchSegment('embedding', ...) 整体替换 providers，后端发布 EmbeddingConfigChangedEvent
   * 触发 EmbeddingProviderRegistry.reloadAndProbe 重建全部模型实例并探活 memory 段选择的模型，
   * 再由 MemoryVectorStoreConfig.reload 按模型签名决定是否重建向量索引。
   *
   * ponytail: embedding 段字段名与 model 段冲突（providers），不走通用 patchSettings 路由，
   * 直接走 doPatchSegment('embedding', ...) 显式指定段。
   *
   * @returns 是否持久化成功
   */
  async function saveEmbedding(): Promise<boolean> {
    saving.value = true
    error.value = null
    try {
      const embedding = settings.value.embeddingModels
      if (!embedding) return false
      const updated = await doPatchSegment('embedding', {
        providers: embedding.providers
      })
      applySegmentValues('embedding', updated)
      segmentLoaded.value = { ...segmentLoaded.value, embedding: true }
      return true
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      return false
    } finally {
      saving.value = false
    }
  }

  /**
   * 整体提交 memory 段配置（两级结构：storageMode + documentStore/vectorStore，扁平化提交）。
   *
   * 便捷封装：记忆页保存按钮调用。走 doPatchSegment('memory', ...) 整体替换字段，
   * 区别于通用字段级即时 PATCH——记忆页经 ConfigSection(manual) 维护本地草稿，点击保存时才提交。
   *
   * 两级结构（对齐后端 ChatSettings.MemorySection 绿地改造，替代旧 storeType/storePath/chromaStore 平铺字段）：
   *   - storageMode：document（文档型，零 embedding 依赖）/ vector（向量化，需 embedding）
   *   - documentStore：{ format, storePath }（storageMode=document 时生效）
   *   - vectorStore：{ engine, storePath, engineParams }（storageMode=vector 时生效）
   * 草稿中 documentStore/vectorStore 为嵌套对象，提交时扁平化为点分 key（如 vectorStore.engine、
   * vectorStore.engineParams.chroma.url）——与后端 patchSegmentAndSave 的扁平路径语义一致。
   *
   * @returns 是否持久化成功
   */
  async function saveMemory(): Promise<boolean> {
    saving.value = true
    error.value = null
    try {
      const memory = settings.value.memory
      if (!memory) return false
      const doc = memory.documentStore as Record<string, unknown> | null | undefined
      const vec = memory.vectorStore as Record<string, unknown> | null | undefined
      // 引擎连接参数袋（engineParams.<engine>.<param>）：通用扁平化为点分 key，
      // 与后端 patchSegmentAndSave 的扁平路径语义一致。参数按引擎命名空间隔离，
      // 切换引擎不删除其他引擎的已存参数（切回时自动恢复，且不影响目标引擎探活）
      const engineParams = (vec?.engineParams ?? {}) as Record<string, Record<string, unknown>>
      const flatEngineParams: Record<string, unknown> = {}
      for (const [engine, params] of Object.entries(engineParams)) {
        for (const [key, value] of Object.entries(params ?? {})) {
          flatEngineParams[`vectorStore.engineParams.${engine}.${key}`] = value ?? null
        }
      }
      const updated = await doPatchSegment('memory', {
        enabled: memory.enabled,
        autoRevectorizeOnModelChange: memory.autoRevectorizeOnModelChange ?? true,
        embeddingModel: memory.embeddingModel ?? null,
        storageMode: memory.storageMode ?? 'vector',
        'documentStore.format': doc?.format ?? 'markdown',
        'documentStore.storePath': doc?.storePath ?? null,
        'vectorStore.engine': vec?.engine ?? 'file',
        'vectorStore.storePath': vec?.storePath ?? null,
        ...flatEngineParams,
        maxExtractLength: memory.maxExtractLength,
        lifecycle: memory.lifecycle
      })
      applySegmentValues('memory', updated)
      segmentLoaded.value = { ...segmentLoaded.value, memory: true }
      return true
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      return false
    } finally {
      saving.value = false
    }
  }

  /**
   * 新增提供商（key 自动避免冲突）。
   * @param name 提供商标识（如 openai-compatible）
   * @param opts 可选初始配置（baseUrl/apiKey/apiFormat），未传时使用默认值
   * @returns 实际生成的 provider key（可能与 name 不同，避免冲突时追加 -2/-3 后缀）
   */
  function addProvider(name: string, opts?: { baseUrl?: string; apiKey?: string; apiFormat?: string }): string {
    const providers = settings.value.chatModels?.providers ?? {}
    const key = uniqueProviderKey(name, providers)
    providers[key] = {
      baseUrl: opts?.baseUrl ?? '',
      apiKey: opts?.apiKey ?? null,
      apiFormat: opts?.apiFormat ?? 'openai',
      models: []
    }
    // 确保 chatModels 存在
    if (!settings.value.chatModels) {
      settings.value.chatModels = { providers: {}, defaultModel: null, defaultAgent: null }
    }
    settings.value.chatModels = { ...settings.value.chatModels, providers: { ...providers } }
    return key
  }

  /** 重命名提供商 key */
  function renameProvider(oldKey: string, newKey: string): void {
    if (oldKey === newKey) return
    const cm = settings.value.chatModels
    if (!cm) return
    const providers = { ...cm.providers }
    const def = providers[oldKey]
    if (!def) return
    delete providers[oldKey]
    providers[uniqueProviderKey(newKey, providers)] = def
    settings.value.chatModels = { ...cm, providers }
  }

  /** 删除提供商 */
  function removeProvider(key: string): void {
    const cm = settings.value.chatModels
    if (!cm) return
    const providers = { ...cm.providers }
    delete providers[key]
    settings.value.chatModels = { ...cm, providers }
    // 如果删除的 provider 是 defaultModel 的 provider，清空 defaultModel（避免悬空引用）
    if (cm.defaultModel?.provider === key) {
      settings.value.chatModels = { ...settings.value.chatModels, defaultModel: null }
    }
  }

  /** 更新提供商属性（baseUrl/apiKey 等） */
  function updateProvider(key: string, patch: Partial<ChatSettingsProvider>): void {
    const cm = settings.value.chatModels
    if (!cm) return
    const def = cm.providers[key]
    if (!def) return
    const providers = { ...cm.providers, [key]: { ...def, ...patch } }
    settings.value.chatModels = { ...cm, providers }
  }

  /** 在指定 provider 下新增 model */
  function addModel(providerKey: string, model: ChatSettingsModel): void {
    const cm = settings.value.chatModels
    if (!cm) return
    const def = cm.providers[providerKey]
    if (!def) return
    const providers = {
      ...cm.providers,
      [providerKey]: { ...def, models: [...def.models, model] }
    }
    settings.value.chatModels = { ...cm, providers }
  }

  /** 更新指定 provider 下指定索引的 model */
  function updateModel(providerKey: string, index: number, patch: Partial<ChatSettingsModel>): void {
    const cm = settings.value.chatModels
    if (!cm) return
    const def = cm.providers[providerKey]
    if (!def || index < 0 || index >= def.models.length) return
    const newModels = [...def.models]
    newModels[index] = { ...newModels[index], ...patch }
    const providers = { ...cm.providers, [providerKey]: { ...def, models: newModels } }
    settings.value.chatModels = { ...cm, providers }
  }

  /** 删除指定 provider 下指定索引的 model */
  function removeModel(providerKey: string, index: number): void {
    const cm = settings.value.chatModels
    if (!cm) return
    const def = cm.providers[providerKey]
    if (!def || index < 0 || index >= def.models.length) return
    const newModels = def.models.filter((_, i) => i !== index)
    const providers = { ...cm.providers, [providerKey]: { ...def, models: newModels } }
    settings.value.chatModels = { ...cm, providers }
  }

  /**
   * 设置默认模型（仅本地更新，SettingsView 表单编辑用）。
   * 需手动调 saveSettings 持久化。
   * @param provider 提供商标识，null 时清空 defaultModel
   * @param model 模型标识，null 时清空 defaultModel
   */
  function setDefaultModel(provider: string | null, model: string | null): void {
    const cm = settings.value.chatModels
    if (!cm) return
    if (provider === null || model === null) {
      settings.value.chatModels = { ...cm, defaultModel: null }
    } else {
      settings.value.chatModels = { ...cm, defaultModel: { provider, model } }
    }
  }

  /**
   * 立即变更默认模型并持久化（InputBar 选模型时调用）。
   * 复用 {@link setDefaultModel} 更新本地字段 + PATCH /api/config/model 整体提交模型配置三字段。
   * @return 是否持久化成功
   */
  async function changeDefaultModel(provider: string, model: string): Promise<boolean> {
    setDefaultModel(provider, model)
    return await saveSettings()
  }

  // ============ 私有工具 ============

  /** 生成不冲突的 provider key（同名时追加数字后缀） */
  function uniqueProviderKey(base: string, existing?: Record<string, ChatSettingsProvider>): string {
    const src = existing ?? settings.value.chatModels?.providers
    if (!src) return base
    if (!src[base]) return base
    let i = 2
    while (src[`${base}-${i}`]) i++
    return `${base}-${i}`
  }

  return {
    settings,
    metadata,
    loading,
    saving,
    loaded,
    error,
    segmentLoaded,
    isEmpty,
    fetchSegment,
    fetchSettings,
    patchSettings,
    patchField,
    saveSettings,
    saveTts,
    saveAsr,
    saveEmbedding,
    saveMemory,
    addProvider,
    renameProvider,
    removeProvider,
    updateProvider,
    addModel,
    updateModel,
    removeModel,
    setDefaultModel,
    changeDefaultModel
  }
})
