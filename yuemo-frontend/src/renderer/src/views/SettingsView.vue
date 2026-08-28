<!--
  设置视图：8 tabs 两栏布局
  - 左侧 tab 栏（260px）：沿用原 Sidebar 背景色 var(--bg-sidebar)
  - 右侧内容区：沿用原中间卡片背景色 #171717

  8 个 tab：
    1. 外观         - 主题切换
    2. 后端连接     - 后端地址 / 请求超时
    3. Agents       - 已注册 Agent 列表（按来源分组：内置）
    4. Skills       - 已注册 Skill 列表（按来源分组：内置/全局级/项目级）
    5. Tools        - 已注册 Tool 列表（按来源分组：内置）
    6. Models       - 已配置模型列表（按 provider 分组，支持添加/编辑/删除）
    7. Rules        - 已加载规则文件（按来源分组：全局级/项目级）
    8. Yuemo.md     - 全局 / 项目级 Yuemo.md 文件内容

  统一改造：
    - 各资源 tab 按 ResourceScope 分组显示（embedded/global/project），无对应层级的分组不显示
    - 资源项文本超长截断显示 ...，hover 通过原生 title tooltip 显示全文
    - 每个资源项添加 NSwitch 开关（默认打开，点击触发"功能开发中"提示，与现有未开发功能一致）

  颜色策略：
    - tab 栏：var(--bg-sidebar)  ← 替换原 Sidebar 视觉位置
    - 内容区：#171717  ← 替换原中间卡片视觉位置
    - 与原三栏布局颜色系统一致，保证整体观感统一
-->
<script setup lang="ts">
import { onMounted, onUnmounted, ref, computed, watch, h } from 'vue'
import { useRoute } from 'vue-router'
import type { Component, VNodeChild } from 'vue'
import {
  NForm,
  NFormItem,
  NInput,
  NInputNumber,
  NButton,
  NSpace,
  NTag,
  NIcon,
  NList,
  NListItem,
  NSwitch,
  NSelect,
  NSlider,
  NCollapse,
  NCollapseItem,
  NEmpty,
  NText,
  NModal,
  useMessage,
  useDialog
} from 'naive-ui'
import {
  ColorPaletteOutline,
  ServerOutline,
  CubeOutline,
  CheckmarkCircleOutline,
  AlertCircleOutline,
  HelpCircleOutline,
  CloseCircleOutline,
  SyncOutline,
  PersonOutline,
  ExtensionPuzzleOutline,
  HardwareChipOutline,
  DocumentTextOutline,
  BookOutline,
  AddOutline,
  FolderOpenOutline,
  GitNetworkOutline,
  ConstructOutline,
  CopyOutline,
  VolumeHighOutline,
  MicOutline,
  CloudUploadOutline,
  GlobeOutline,
  KeypadOutline,
  ContractOutline,
  AlbumsOutline,
  ShapesOutline
} from '@vicons/ionicons5'
import MemoryView from './MemoryView.vue'
import { useSettingsStore } from '@renderer/stores/settings'
import { useBackgroundStore, PRESET_BACKGROUNDS, CUSTOM_BG_MAX_BYTES, OPACITY_MIN, OPACITY_MAX } from '@renderer/stores/background'
import { useAgentStore } from '@renderer/stores/agent'
import { useModelStore } from '@renderer/stores/model'
import { useSkillStore } from '@renderer/stores/skill'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import { useRuleStore } from '@renderer/stores/rule'
import { useYuemoMdStore } from '@renderer/stores/yuemo-md'
import { useWorkspaceStore } from '@renderer/stores/workspace'
import { useTtsAudioPlayer } from '@renderer/composables/useTtsAudioPlayer'
import { useCopy } from '@renderer/composables/useCopy'
import McpPanel from '@renderer/components/mcp/McpPanel.vue'
import StoragePanel from '@renderer/components/storage/StoragePanel.vue'
import ConfigSection from '@renderer/components/settings/ConfigSection.vue'
import ConfigGroupCard from '@renderer/components/settings/ConfigGroupCard.vue'
import ConfigFieldRenderer from '@renderer/components/settings/ConfigFieldRenderer.vue'
import PathInput from '@renderer/components/settings/PathInput.vue'
import WebSettingsPanel from '@renderer/components/settings/WebSettingsPanel.vue'
import ShortcutItem from '@renderer/components/settings/ShortcutItem.vue'
import { effectiveDefinitions, resetAllOverrides } from '@renderer/shortcuts/registry'
import AddModelDialog from '@renderer/components/dialog/AddModelDialog.vue'
import AddProviderDialog from '@renderer/components/dialog/AddProviderDialog.vue'
import EditProviderDialog from '@renderer/components/dialog/EditProviderDialog.vue'
import EditModelDialog from '@renderer/components/dialog/EditModelDialog.vue'
import AddTtsProviderDialog from '@renderer/components/dialog/AddTtsProviderDialog.vue'
import EditTtsProviderDialog from '@renderer/components/dialog/EditTtsProviderDialog.vue'
import AddTtsModelDialog from '@renderer/components/dialog/AddTtsModelDialog.vue'
import EditTtsModelDialog from '@renderer/components/dialog/EditTtsModelDialog.vue'
import AddAsrProviderDialog from '@renderer/components/dialog/AddAsrProviderDialog.vue'
import EditAsrProviderDialog from '@renderer/components/dialog/EditAsrProviderDialog.vue'
import AddAsrModelDialog from '@renderer/components/dialog/AddAsrModelDialog.vue'
import EditAsrModelDialog from '@renderer/components/dialog/EditAsrModelDialog.vue'
import AddEmbeddingProviderDialog from '@renderer/components/dialog/AddEmbeddingProviderDialog.vue'
import EditEmbeddingProviderDialog from '@renderer/components/dialog/EditEmbeddingProviderDialog.vue'
import AddEmbeddingModelDialog from '@renderer/components/dialog/AddEmbeddingModelDialog.vue'
import EditEmbeddingModelDialog from '@renderer/components/dialog/EditEmbeddingModelDialog.vue'
import { listToolDetails } from '@renderer/api/tools'
import { getSandboxStatus } from '@renderer/api/sandbox'
import { getAgentTemplate } from '@renderer/api/agents'
import {
  reloadModels,
  reloadAgents,
  reloadSkills,
  reloadTools,
  reloadRules,
  reloadYuemoMd,
  reloadTts,
  reloadAsr,
  reloadEmbedding
} from '@renderer/api/admin'
import {
  testTts,
  testEmbedding,
  getLarkConfig,
  patchLarkConfig,
  importMemoriesFromMarkdown,
  exportMemoriesToMarkdown
} from '@renderer/api/settings-config'
import { transcribeAudio, uploadAudio, blobToBase64, transcribeAudioBase64 } from '@renderer/api/session'
import { utils } from '@ricky0123/vad-web'
import { getTtsProviderStatus } from '@renderer/api/settings-config'
import { TTS_TYPE_LABEL as TTS_TYPE_LABEL_SCHEMA, getTtsProviderSchema } from '@renderer/api/tts-field-schemas'
import { ASR_TYPE_LABEL as ASR_TYPE_LABEL_SCHEMA, getAsrProviderSchema, resolveAsrDelivery } from '@renderer/api/asr-field-schemas'
import { EMBEDDING_TYPE_LABEL as EMBEDDING_TYPE_LABEL_SCHEMA, getEmbeddingProviderSchema } from '@renderer/api/embedding-field-schemas'
import { MIN_REQUEST_TIMEOUT_MS, MAX_REQUEST_TIMEOUT_MS } from '@renderer/api/client'
import type { ToolDetail, ChatSettingsModel, ResourceScope, WorkspaceResponse, TtsProviderDefinition, TtsModelDefinition, AsrProviderDefinition, EmbeddingProviderDefinition, EmbeddingModelDefinition, EmbeddingTestResult, TtsProviderSupport, SandboxStatus, LarkConfigValue, FieldMeta } from '@renderer/types/api'
import type { Agent } from '@renderer/types/session'
import type { SkillInfo } from '@renderer/types/api'
import type { RuleInfo } from '@renderer/types/api'
import type { YuemoMdInfo } from '@renderer/types/api'
import type { EffectiveShortcut } from '@renderer/shortcuts/types'

/** 设置 tab 配置项 */
interface SettingsTab {
  key: TabKey
  label: string
  desc: string
  icon: Component
}

/** 13 个 tab 的 key 类型 */
type TabKey =
  | 'appearance'
  | 'backend'
  | 'chatModels'
  | 'ttsModels'
  | 'asrModels'
  | 'embeddingModels'
  | 'shortcut'
  | 'agents'
  | 'skills'
  | 'tools'
  | 'web'
  | 'mcp'
  | 'compaction'
  | 'advanced'
  | 'storage'
  | 'memory'
  | 'rules'
  | 'yuemo-md'

/**
 * tabs 列表（顺序即展示顺序）。
 *
 * ponytail: 新增 advanced tab 承载 chat 段（ask/compaction/llmHttp/debug 共 11 项），
 * 由后端 metadata group=chat 路由。Tools/MCP tab 同时展示资源列表（按 scope 分组）+ 业务配置（ConfigSection）。
 * TTS tab 独立强类型化编辑 tts 段四字段（enabled/defaultModel/providers/bufferSizeChars）。
 */
const tabs: SettingsTab[] = [
  { key: 'appearance', label: '外观',      desc: '个性化应用的视觉表现',                  icon: ColorPaletteOutline },
  { key: 'backend',   label: '网关',      desc: '配置后端服务地址与第三方工具连接参数',       icon: ServerOutline },
  { key: 'asrModels',  label: '语音识别',  desc: '语音识别配置（启用/Provider/模型）',       icon: MicOutline },
  { key: 'chatModels', label: '对话模型',  desc: '已配置的 Provider × Model 列表',         icon: CubeOutline },
  { key: 'ttsModels',  label: '文字转语音', desc: '文字转语音配置（启用/Provider/切句缓冲）', icon: VolumeHighOutline },
  { key: 'embeddingModels', label: 'Embedding', desc: '文本向量化配置（Provider/模型，选择在记忆配置中完成）', icon: ShapesOutline },
  { key: 'shortcut',   label: '快捷键',    desc: '查看与修改应用快捷键',              icon: KeypadOutline },
  { key: 'agents',    label: '智能体',    desc: '已注册的 Agent（按来源分组）',           icon: PersonOutline },
  { key: 'skills',    label: '技能',      desc: '已注册的 Skill（按来源分组）',           icon: ExtensionPuzzleOutline },
  { key: 'tools',     label: '工具',      desc: '已注册 Tool 列表 + 工具业务配置',         icon: HardwareChipOutline },
  { key: 'web',       label: '网络搜索/抓取', desc: 'WebSearch / WebFetch 的 Provider 与超时配置', icon: GlobeOutline },
  { key: 'mcp',       label: 'MCP',       desc: 'MCP server 管理 + MCP 全局参数',         icon: GitNetworkOutline },
  { key: 'compaction', label: '压缩',     desc: '上下文压缩/微压缩/裁剪等参数',          icon: ContractOutline },
  { key: 'advanced',  label: '高级',      desc: '聊天业务参数（交互/LLM HTTP/调试等）',    icon: ConstructOutline },
  { key: 'storage',   label: '对象存储',  desc: '对象存储后端配置（MinIO/OSS 等）',         icon: CloudUploadOutline },
  { key: 'memory',    label: '记忆',     desc: '记忆管理（查询/新建/编辑/删除）',          icon: AlbumsOutline },
  { key: 'rules',     label: '规则',      desc: '~/.yuemoagent/rules/*.md 规则文件',       icon: DocumentTextOutline },
  { key: 'yuemo-md',  label: 'Yuemo.md',  desc: '全局 / 项目级 Yuemo.md 文件内容',         icon: BookOutline }
]

/** 每个 tab 项高度（与 CSS 中 .tab-item height 保持一致，辉光条 top 计算用） */
const TAB_ITEM_HEIGHT = 34
/** tabs-list 顶部 padding（与 CSS 中 .tabs-list padding-top 保持一致，辉光条 top 偏移用） */
const TAB_TOP_OFFSET = 8

const settings = useSettingsStore()
const backgroundStore = useBackgroundStore()
const agentStore = useAgentStore()
const modelStore = useModelStore()
const skillStore = useSkillStore()
const settingsConfigStore = useSettingsConfigStore()
const ruleStore = useRuleStore()
const yuemoMdStore = useYuemoMdStore()
const workspaceStore = useWorkspaceStore()
const message = useMessage()
const dialog = useDialog()

/** 快捷键 tab：按 category 分组的生效快捷键（注册表驱动，新增命令自动出现） */
const shortcutGroups = computed(() => {
  const groups: { category: string; items: EffectiveShortcut[] }[] = []
  for (const item of effectiveDefinitions()) {
    const group = groups.find((g) => g.category === item.category)
    if (group) {
      group.items.push(item)
    } else {
      groups.push({ category: item.category, items: [item] })
    }
  }
  return groups
})

/**
 * 当前激活 workspace 的 id（用于 rules/yuemo-md 加载项目级资源）。
 *
 * ponytail: 直接从 workspace store 取 computed，不复制到本地 ref；workspace 为空时返回 undefined，
 * 后端会走"仅返回全局级"分支，符合"无激活 workspace 时只展示全局级规则/Yuemo.md"的语义。
 */
const activeWorkspaceId = computed<string | undefined>(
  () => workspaceStore.currentWorkspaceId ?? undefined
)

/** 当前激活 workspace 的 cwd 路径（用于设置页顶部只读展示具体目录） */
const activeWorkspaceCwd = computed<string>(() => workspaceStore.currentWorkspace?.cwd ?? '')

/** workspace 已注册列表（用于 workspace 管理 tab 列表展示） */
const workspaceOptions = computed(() => workspaceStore.workspaces)

/**
 * 当前 tab 是否需要展示 workspace 上下文指示器。
 *
 * 仅资源类 tab（agents/skills/rules/yuemo-md）按 workspace 加载项目级数据，需要指示器；
 * 其他 tab（appearance/backend/tools/models）与 workspace 无关，不展示。
 */
const SHOW_WORKSPACE_INDICATOR_TABS: ReadonlySet<TabKey> = new Set([
  'agents',
  'skills',
  'rules',
  'yuemo-md'
])
const showWorkspaceIndicator = computed<boolean>(() => SHOW_WORKSPACE_INDICATOR_TABS.has(activeTab.value))

const route = useRoute()

/** 从 route.query.tab 解析 tab key（非法/缺失返回 null） */
function resolveTabFromQuery(v: unknown): TabKey | null {
  if (typeof v !== 'string') return null
  return tabs.some((t) => t.key === v) ? (v as TabKey) : null
}

/** 当前激活的 tab key（支持 ?tab=xxx 直达，缺失回退 appearance） */
const activeTab = ref<TabKey>(resolveTabFromQuery(route.query.tab) ?? 'appearance')

/** 路由 query.tab 变化时重新激活对应 tab（重复点击同一入口可再次激活） */
watch(
  () => route.query.tab,
  (v) => {
    const key = resolveTabFromQuery(v)
    if (key) activeTab.value = key
  }
)

/** 当前激活 tab 的索引（驱动辉光条 top） */
const activeIndex = computed(() => tabs.findIndex((t) => t.key === activeTab.value))

/** 当前激活 tab 的元信息（标题/描述） */
const activeTabMeta = computed(() => tabs[activeIndex.value]!)

/** Tool 详情列表（仅 tools tab 用，独立于 store，因为只读且只在此处使用） */
const toolDetails = ref<ToolDetail[]>([])
/** Tool 详情加载中 */
const toolsLoading = ref(false)

/**
 * 后端 host：从 backendUrl 解析出 host 部分（如 http://127.0.0.1:8080 → 127.0.0.1:8080）
 *
 * ponytail: 用 URL API 解析，非法 URL 时回退原值显示。
 */
const backendHost = computed(() => {
  try {
    return new URL(settings.backendUrl).host
  } catch {
    return settings.backendUrl
  }
})

/** ponytail: 版本号硬编码，与 AboutView.vue 保持一致（项目暂未注入 __APP_VERSION__） */
const APP_VERSION = 'v0.1.0'

/** 沙箱可用性状态（GET /api/sandbox/status 启动时拉取一次） */
const sandboxStatus = ref<SandboxStatus | null>(null)
const sandboxStatusLoading = ref(false)
/** 沙箱状态拉取失败标记（区分「获取失败」与「沙箱未启用」，避免误标为未启用） */
const sandboxStatusError = ref(false)
/** 沙箱状态轮询定时器（starting=true 时每 3 秒轮询直到状态变化） */
let sandboxPollTimer: ReturnType<typeof setInterval> | null = null
/** 防止重复弹框的标记 */
const sandboxNotified = ref(false)

/**
 * 拉取沙箱状态并按需启动轮询和提示。
 * <p>
 * Docker 不可用时后端会自动尝试拉起 Docker Desktop（starting=true），前端轮询感知状态变化：
 * - starting=true：toast 提示「正在启动」并启动 3 秒轮询
 * - starting->available：toast 成功
 * - starting->!available：toast 失败
 * - installed=false：dialog 提示「未安装 Docker」
 * </p>
 */
async function refreshSandboxStatus(): Promise<void> {
  try {
    const s = await getSandboxStatus()
    const prev = sandboxStatus.value
    sandboxStatus.value = s
    sandboxStatusError.value = false

    // 正在启动 Docker：启动轮询 + 弹提示（仅首次）
    if (s.enabled && s.starting) {
      startSandboxPolling()
      if (!sandboxNotified.value) {
        sandboxNotified.value = true
        message.info('检测到 Docker 未运行，正在自动启动 Docker Desktop，请稍候...')
      }
      return
    }

    // 状态从 starting 变为非 starting：弹结果提示
    if (prev?.starting && !s.starting) {
      if (s.available) {
        message.success('Docker Desktop 已启动，沙箱可用')
      } else if (s.installed) {
        message.error('Docker Desktop 启动失败，请手动启动后刷新状态')
      }
    }

    // 未安装 Docker：弹提示（仅首次）
    if (s.enabled && !s.available && s.installed === false && !sandboxNotified.value) {
      sandboxNotified.value = true
      dialog.warning({
        title: 'Docker Desktop 未安装',
        content: '沙箱执行需要 Docker Desktop，请先安装后开启沙箱功能。',
        positiveText: '我知道了'
      })
    }

    stopSandboxPolling()
  } catch (e) {
    console.error('拉取沙箱状态失败:', e)
    sandboxStatusError.value = true
    stopSandboxPolling()
  } finally {
    sandboxStatusLoading.value = false
  }
}

/** 启动沙箱状态轮询（starting=true 时每 3 秒拉取一次） */
function startSandboxPolling(): void {
  if (sandboxPollTimer) return
  sandboxPollTimer = setInterval(async () => {
    try {
      const s = await getSandboxStatus()
      const prev = sandboxStatus.value
      sandboxStatus.value = s
      // 状态变化（不再 starting）时停止轮询并弹结果提示
      if (!s.starting) {
        stopSandboxPolling()
        if (prev?.starting) {
          if (s.available) {
            message.success('Docker Desktop 已启动，沙箱可用')
          } else if (s.installed) {
            message.error('Docker Desktop 启动失败，请手动启动后刷新状态')
          }
        }
      }
    } catch {
      // 轮询失败静默忽略，下次重试
    }
  }, 3000)
}

/** 停止沙箱状态轮询 */
function stopSandboxPolling(): void {
  if (sandboxPollTimer) {
    clearInterval(sandboxPollTimer)
    sandboxPollTimer = null
  }
}

/** ResourceScope 中文映射（embedded/global/project → 内置/全局级/项目级） */
const SCOPE_LABEL: Record<ResourceScope, string> = {
  embedded: '内置',
  global: '全局级',
  project: '项目级'
}

/**
 * scope 分组顺序（仅渲染有数据的分组）。
 *
 * ponytail: Agent/Tool 无后端 scope 字段，前端统一注入 'embedded'；Skill 有 source；Rule/YuemoMd 有 scope。
 */
const SCOPE_ORDER: ResourceScope[] = ['embedded', 'global', 'project']

/**
 * 按资源来源分组。
 *
 * ponytail: 用 Map 而非 reduce 对象，保留插入顺序，避免 scope 字段缺失时分组错乱。
 *
 * @param items 资源列表
 * @param getScope 取 scope 的函数
 * @returns Map<scope, items>，仅含有数据的 scope
 */
function groupByScope<T>(items: T[], getScope: (item: T) => ResourceScope): Map<ResourceScope, T[]> {
  const groups = new Map<ResourceScope, T[]>()
  for (const item of items) {
    const scope = getScope(item)
    const list = groups.get(scope)
    if (list) {
      list.push(item)
    } else {
      groups.set(scope, [item])
    }
  }
  return groups
}

/**
 * 将分组 Map 转为按 SCOPE_ORDER 排序的 [scope, items] 数组（仅含有数据的分组）。
 */
function sortedGroups<T>(groups: Map<ResourceScope, T[]>): Array<[ResourceScope, T[]]> {
  return SCOPE_ORDER.filter((s) => groups.has(s)).map((s) => [s, groups.get(s)!])
}

/**
 * 资源开关点击处理（功能开发中，与其他未开发功能一致）。
 *
 * ponytail: 当前仅打 message.info 提示，未来接入后端启用/禁用 API 时替换实现即可。
 * 通过阻止默认值变更让开关始终回到打开状态，避免状态错乱。
 */
function handleScopeSwitchChange(): void {
  message.info('开关功能开发中')
}

/**
 * 截断描述文本到 maxLen 字符，超出追加 "..."。
 * 配合 :title 属性显示完整文本（hover tooltip）。
 */
function truncateDesc(text: string | undefined, maxLen = 30): string {
  if (!text) return ''
  return text.length > maxLen ? text.slice(0, maxLen) + '...' : text
}

// ============ 外观 / 后端连接 ============

/**
 * 主题枚举选项（与后端 metadata 中 theme 字段的 enumValues 对齐）。
 *
 * ponytail: 直接硬编码三项，与 SettingsView 外观 tab 是单字段强绑定；
 * 不复用 metadata 驱动是因为 theme 字段需要走 settingsStore.setTheme（立即应用主题 + 异步 PATCH），
 * 而非通用 ConfigSection 的 settingsConfigStore.patchField（不会立即应用主题到 document）。
 */
const themeOptions = [
  { label: '跟随系统', value: 'system' },
  { label: '浅色', value: 'light' },
  { label: '深色', value: 'dark' }
]

/**
 * 主题选择变更：调 settingsStore.setTheme 立即应用 + 异步 PATCH。
 *
 * setTheme 内部已实现"立即更新 theme.value 触发 watch 应用 document data-theme 属性 + 异步 patchField 持久化"。
 */
function handleThemeChange(mode: string): void {
  if (mode === 'system' || mode === 'light' || mode === 'dark') {
    settings.setTheme(mode)
    message.success(`主题已切换为${mode === 'system' ? '跟随系统' : mode === 'light' ? '浅色' : '深色'}`)
  }
}

/**
 * 选择本地图片作为背景（渲染进程内读取为 base64 data URL，不经 IPC，不受 webSecurity 限制）。
 *
 * 体积限制：受 localStorage 容量约束，超过 CUSTOM_BG_MAX_BYTES 拒绝并提示，防止写满本地存储。
 */
function renderBackgroundImageData(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(reader.result as string)
    reader.onerror = () => reject(new Error('图片读取失败'))
    reader.readAsDataURL(file)
  })
}

/** 自定义背景：点击隐藏 file input 选择本地图，读为 data URL 后经 IPC 写盘，再应用其绝对路径 */
const backgroundFileInput = ref<HTMLInputElement | null>(null)
/** 删除某张自定义背景：主进程删该文件 + 从 store 集合移除（若删除的是当前展示图则自动回退） */
async function handleDeleteCustom(path: string): Promise<void> {
  const ok = await window.electronAPI.deleteBackground(path)
  if (!ok) {
    message.error('删除背景失败')
    return
  }
  backgroundStore.removeCustom(path)
  message.success('已删除自定义背景')
}
async function handleUploadBackground(e: Event): Promise<void> {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  // 重置 value，保证同一文件可重复选择
  input.value = ''
  if (!file) return
  if (!file.type.startsWith('image/')) {
    message.warning('请选择图片文件')
    return
  }
  if (file.size > CUSTOM_BG_MAX_BYTES) {
    message.warning(`图片过大，请选择 ${(CUSTOM_BG_MAX_BYTES / 1024 / 1024).toFixed(0)}MB 以内的图片`)
    return
  }
  try {
    const dataUrl = await renderBackgroundImageData(file)
    // 主进程把原图写盘并生成缩略图，返回 { originalPath, thumbPath }；成功后再应用到 store（仅存路径，不存 base64 本体）
    const saved = await window.electronAPI.saveBackground(dataUrl)
    if (!saved) {
      message.error('背景保存失败')
      return
    }
    backgroundStore.useCustom(saved.originalPath)
    message.success('已应用自定义背景')
  } catch (err) {
    message.error(err instanceof Error ? err.message : '背景设置失败')
  }
}

/** 测试连接 */
async function handleTest(): Promise<void> {
  const ok = await settings.testConnection()
  if (ok) {
    message.success('连接成功')
  } else {
    message.error(settings.testResult ?? '连接失败')
  }
}

/** 保存后端地址 */
function handleSave(): void {
  settings.setBackendUrl(settings.backendUrl)
  message.success('已保存')
}

/** 保存请求超时 */
function handleSaveTimeout(): void {
  settings.setRequestTimeoutMs(settings.requestTimeoutMs)
  message.success(`请求超时已设置为 ${settings.requestTimeoutMs}ms`)
}

// ============ 工作区列表（后端连接 tab 底部） ============

/**
 * 删除指定工作区（带确认对话框，与 ProjectSelector 风格一致）。
 *
 * 调用 workspaceStore.removeWorkspace：DELETE /api/workspaces/{id} + 本地列表同步移除。
 * 删除工作区是不可撤销操作（工作区下的会话也将无法访问），需弹框二次确认。
 */
function handleDeleteWorkspace(ws: WorkspaceResponse): void {
  dialog.warning({
    title: '删除工作区',
    content: `确定删除工作区「${ws.name}」？该工作区下的所有会话也将无法访问，此操作不可撤销。`,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      try {
        await workspaceStore.removeWorkspace(ws.id)
        message.success(`已删除工作区：${ws.name}`)
      } catch (e) {
        message.error(`删除失败：${e instanceof Error ? e.message : String(e)}`)
      }
    }
  })
}

// ============ 资源刷新（agents/skills/tools/models/rules/yuemo-md） ============

// ============ 飞书连接器（网关 tab 服务端连接器分区） ============

/**
 * 飞书连接器读写状态。
 *
 * lark 段是独立连接器配置（GET /api/config/lark 直接返回 LarkConfigValue，无 SegmentResponse
 * 包装、无 metadata），故不接入通用 segment 懒加载体系，在设置页本地持有读写状态（对齐
 * TTS/ASR 的手动编辑模式）。进入网关 tab 时懒加载，启用开关即时 PATCH，展开表单后整体保存。
 */
const larkLoading = ref(false)
const larkSaving = ref(false)
const larkExpanded = ref(false)
const larkForm = ref<LarkConfigValue>({
  enabled: false,
  appId: '',
  appSecret: '',
  allowedUserIds: [],
  allowedChatIds: [],
  patchThrottleMillis: 50,
  defaultPrivateChatDirectory: ''
})
/** 最近一次操作（开启/保存）失败原因；null 表示无错误 */
const larkError = ref<string | null>(null)
/** 最近一次「已持久化」的服务器快照；用于判定开关开启时表单凭证是否被改动过（若改动则随开关一并提交验证） */
const larkLoaded = ref<LarkConfigValue | null>(null)
/** 白名单文本（逗号分隔，展示用；保存时解析为数组） */
const larkUsersText = ref('')
const larkChatsText = ref('')

/** 飞书卡片状态文案：由 enabled + 最近操作错误驱动（后端保证 enabled=true ⇒ 凭证已验证） */
const larkStatusText = computed(() => {
  if (larkForm.value.enabled) {
    return '已连接 · 私聊直接对话，绑定项目后生效'
  }
  if (larkError.value) {
    return `无法连接：${larkError.value}`
  }
  if (!larkForm.value.appId.trim() && !larkForm.value.appSecret.trim()) {
    return '未配置 · 在下方填写 App ID / App Secret 后开启'
  }
  return '已停用 · 点击开关重新开启'
})

/** 懒加载飞书配置（进入网关 tab 时调用一次），并清空上次会话遗留的错误态 */
async function loadLarkConfig(): Promise<void> {
  larkLoading.value = true
  try {
    const config = await getLarkConfig()
    larkForm.value = config
    larkLoaded.value = config
    larkError.value = null
  } catch (e) {
    message.error(`加载飞书配置失败：${e instanceof Error ? e.message : String(e)}`)
  } finally {
    larkLoading.value = false
  }
}

/** 展开编辑表单时，把白名单数组回填为文本 */
function toggleLarkExpand(): void {
  larkExpanded.value = !larkExpanded.value
  if (larkExpanded.value) {
    larkUsersText.value = larkForm.value.allowedUserIds.join(', ')
    larkChatsText.value = larkForm.value.allowedChatIds.join(', ')
  }
}

/** 逗号分隔文本 → 去空白非空字符串数组 */
function splitIds(text: string): string[] {
  return text
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean)
}

/** 切换飞书通道开关：开启即后端原子「验证+启用」，失败回弹；关闭直接停用（免验证） */
async function handleLarkToggle(value: boolean): Promise<void> {
  larkSaving.value = true
  try {
    const patch: Record<string, unknown> = { enabled: value }
    // 开启时若表单凭证相对「已持久化快照」有改动，随开关一并提交，后端按表单凭证原子验证→避免用旧凭证误导
    if (value) {
      const loaded = larkLoaded.value
      const f = larkForm.value
      if (!loaded || f.appId !== loaded.appId || f.appSecret !== loaded.appSecret) {
        patch.appId = f.appId
        patch.appSecret = f.appSecret
      }
    }
    const updated = await patchLarkConfig(patch)
    larkForm.value = updated
    larkLoaded.value = updated
    larkError.value = null
    message.success(value ? '飞书通道已启用' : '飞书通道已停用')
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e)
    if (value) {
      // 开启失败：开关立即回弹为关闭，并记录错误原因供状态文案展示
      larkForm.value.enabled = false
      larkError.value = msg
    }
    message.error(msg)
  } finally {
    larkSaving.value = false
  }
}

/** 保存展开表单的完整飞书配置：启用中改凭证时异常经由后端校验失败（非2xx），失败保持展开态并记录错误 */
async function handleLarkSave(): Promise<void> {
  larkSaving.value = true
  try {
    const f = larkForm.value
    const updated = await patchLarkConfig({
      enabled: f.enabled,
      appId: f.appId,
      appSecret: f.appSecret,
      allowedUserIds: splitIds(larkUsersText.value),
      allowedChatIds: splitIds(larkChatsText.value),
      patchThrottleMillis: f.patchThrottleMillis,
      defaultPrivateChatDirectory: f.defaultPrivateChatDirectory
    })
    larkForm.value = updated
    larkLoaded.value = updated
    larkError.value = null
    larkExpanded.value = false
    message.success('飞书连接配置已保存并热生效')
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e)
    larkError.value = msg
    message.error(msg)
  } finally {
    larkSaving.value = false
  }
}

// ============ Agents tab：查看 Agent 定义模板 ============

/** 模板弹窗显示状态 */
const agentTemplateDialogShow = ref(false)
/** 模板内容（弹窗打开后异步填充） */
const agentTemplateContent = ref('')
/** 模板加载中 */
const agentTemplateLoading = ref(false)

/**
 * 打开 Agent 模板弹窗并拉取模板内容。
 *
 * ponytail: 模板内容固定且较少变动，但每次打开仍重新拉取以保证与后端常量同步；
 * 失败时弹 message.error 并不打开弹窗。
 */
async function handleViewAgentTemplate(): Promise<void> {
  agentTemplateLoading.value = true
  try {
    agentTemplateContent.value = await getAgentTemplate()
    agentTemplateDialogShow.value = true
  } catch (e) {
    message.error(`获取 Agent 模板失败：${e instanceof Error ? e.message : String(e)}`)
  } finally {
    agentTemplateLoading.value = false
  }
}

/** 复制工具（useCopy 统一管理剪贴板逻辑） */
const { copy } = useCopy()

/** 复制模板内容到剪贴板 */
async function handleCopyAgentTemplate(): Promise<void> {
  if (!agentTemplateContent.value) return
  const ok = await copy('agent-template', agentTemplateContent.value)
  if (ok) {
    message.success('模板已复制到剪贴板')
  } else {
    message.error('剪贴板写入失败，请手动选择文本复制')
  }
}

/** 刷新 Tool 详情列表（供 tools tab 懒加载首载共用） */
async function handleRefreshTools(): Promise<void> {
  toolsLoading.value = true
  try {
    toolDetails.value = await listToolDetails()
    message.success(`已加载 ${toolDetails.value.length} 个 Tool`)
  } finally {
    toolsLoading.value = false
  }
}

// ============ 资源重载（POST /api/admin/reload/{resource}，后端重新读盘/重建缓存后再拉列表） ============

/** 重载按钮 loading 状态（6 个资源 tab 共享，避免每 tab 单独声明） */
const reloading = ref(false)

/** 通用重载流程：调用后端 reload 端点 → 调用前端 fetch 拿最新列表 → 提示 */
async function runReload<T>(
  reloadFn: () => Promise<unknown>,
  fetchFn: () => Promise<T>,
  label: string
): Promise<void> {
  reloading.value = true
  try {
    await reloadFn()
    await fetchFn()
    message.success(`已重载 ${label}`)
  } catch (e) {
    message.error(`重载 ${label} 失败：${e instanceof Error ? e.message : String(e)}`)
  } finally {
    reloading.value = false
  }
}

/** 重载 Agent 配置（后端重新读盘） + 拉列表 */
function handleReloadAgents(): Promise<void> {
  return runReload(reloadAgents, () => agentStore.fetchAgents(true, activeWorkspaceId.value), 'Agents')
}

/** 重载 Skill 配置 + 拉列表 */
function handleReloadSkills(): Promise<void> {
  return runReload(reloadSkills, () => skillStore.fetchSkills(activeWorkspaceId.value), 'Skills')
}

/** 重载 Tool 配置 + 拉列表 */
async function handleReloadTools(): Promise<void> {
  return runReload(reloadTools, async () => {
    toolDetails.value = await listToolDetails()
  }, 'Tools')
}

/** 重载 Model 配置 + 拉列表 */
function handleReloadModels(): Promise<void> {
  return runReload(reloadModels, () => modelStore.fetchModels(), 'Models')
}

/** 重载 Rules 配置 + 拉列表 */
function handleReloadRules(): Promise<void> {
  return runReload(reloadRules, () => ruleStore.fetchRules(activeWorkspaceId.value), 'Rules')
}

/** 重载 Yuemo.md 配置 + 拉列表 */
function handleReloadYuemoMd(): Promise<void> {
  return runReload(reloadYuemoMd, () => yuemoMdStore.fetchYuemoMd(activeWorkspaceId.value), 'Yuemo.md')
}

/** 重载 TTS 配置（后端重建 TtsProvider 实例）+ 强制重拉 tts 段 */
function handleReloadTts(): Promise<void> {
  return runReload(reloadTts, () => settingsConfigStore.fetchSegment('tts', true), 'TTS')
}

/** 重载 ASR 配置（后端重建 AsrProvider 实例）+ 强制重拉 asr 段 */
function handleReloadAsr(): Promise<void> {
  return runReload(reloadAsr, () => settingsConfigStore.fetchSegment('asr', true), 'ASR')
}

/** 重载 Embedding 配置（后端重建 EmbeddingModel 实例 + 向量索引切换）+ 强制重拉 embedding 段 */
function handleReloadEmbedding(): Promise<void> {
  return runReload(reloadEmbedding, () => settingsConfigStore.fetchSegment('embedding', true), 'Embedding')
}

// ============ Models tab：按 provider 分组展示 + 弹窗控制 ============

/** Provider 分组视图（从 settingsConfigStore.settings.chatModels.providers 派生为数组，便于 v-for） */
interface ProviderGroup {
  key: string
  baseUrl: string
  apiKey: string | null
  apiFormat: string
  models: ChatSettingsModel[]
}

const providerGroups = computed<ProviderGroup[]>(() => {
  const cm = settingsConfigStore.settings.chatModels
  if (!cm) return []
  return Object.entries(cm.providers).map(([key, def]) => ({
    key,
    baseUrl: def.baseUrl,
    apiKey: def.apiKey,
    apiFormat: def.apiFormat,
    models: def.models
  }))
})

/** 所有 provider 下 model 总数 */
const totalModelCount = computed(() => {
  return providerGroups.value.reduce((sum, p) => sum + p.models.length, 0)
})

/** 判断指定 provider+model 是否为默认模型 */
function isDefaultModel(providerKey: string, modelId: string): boolean {
  const dm = settingsConfigStore.settings.chatModels?.defaultModel
  return dm?.provider === providerKey && dm.model === modelId
}

/** 判断指定 provider 是否承载当前默认模型（用于卡片头「默认 Provider」标签） */
function isDefaultChatProvider(providerKey: string): boolean {
  return settingsConfigStore.settings.chatModels?.defaultModel?.provider === providerKey
}

/**
 * 设为默认 ChatModel：复用 store.changeDefaultModel 更新本地 + 持久化 + 刷新模型列表。
 * 非破坏性操作，无需二次确认。
 */
async function handleSetDefaultChatModel(providerKey: string, modelId: string): Promise<void> {
  const ok = await settingsConfigStore.changeDefaultModel(providerKey, modelId)
  if (ok) {
    message.success(`已设为默认模型: ${providerKey}/${modelId}`)
    await modelStore.fetchModels()
  } else {
    message.error(settingsConfigStore.error ?? '保存失败')
  }
}

/** 删除 provider（带确认，删除后同步保存到后端 + 刷新 model 列表） */
async function handleDeleteProvider(key: string): Promise<void> {
  if (!confirm(`确定删除 provider "${key}" 及其所有 model？`)) return
  settingsConfigStore.removeProvider(key)
  const ok = await settingsConfigStore.saveSettings()
  if (ok) {
    message.success(`已删除 provider: ${key}`)
    await modelStore.fetchModels()
  } else {
    message.error(settingsConfigStore.error ?? '保存失败')
  }
}

/** 删除指定 provider 下的 model（带确认，删除后同步保存到后端 + 刷新 model 列表） */
async function handleDeleteModel(providerKey: string, modelId: string): Promise<void> {
  if (!confirm(`确定删除模型 "${modelId}"？`)) return
  const cm = settingsConfigStore.settings.chatModels
  if (!cm) return
  const def = cm.providers[providerKey]
  if (!def) return
  const idx = def.models.findIndex((m) => m.model === modelId)
  if (idx < 0) return
  settingsConfigStore.removeModel(providerKey, idx)
  const ok = await settingsConfigStore.saveSettings()
  if (ok) {
    message.success(`已删除模型: ${modelId}`)
    await modelStore.fetchModels()
  } else {
    message.error(settingsConfigStore.error ?? '保存失败')
  }
}

// ============ 弹窗显示状态与编辑目标 ============

/** 添加模型弹窗显示状态 */
const addModelDialogShow = ref(false)

/** 添加模型弹窗预选 provider（卡片头「添加模型」时指定，顶部按钮打开则不传） */
const addModelProviderKey = ref('')

/** 添加 Provider 弹窗显示状态 */
const addProviderDialogShow = ref(false)

/** 编辑 Provider 弹窗显示状态 + 目标 */
const editProviderDialogShow = ref(false)
const editProviderTarget = ref<ProviderGroup | null>(null)

/** 编辑模型弹窗显示状态 + 目标 */
const editModelDialogShow = ref(false)
const editModelTarget = ref<{ providerKey: string; model: ChatSettingsModel } | null>(null)

/** 打开编辑 Provider 弹窗 */
function openEditProviderDialog(provider: ProviderGroup): void {
  editProviderTarget.value = provider
  editProviderDialogShow.value = true
}

/** 打开指定 provider 下的添加模型弹窗（预选该 provider，仅添加模型） */
function openAddChatModel(providerKey: string): void {
  addModelProviderKey.value = providerKey
  addModelDialogShow.value = true
}

/** 打开编辑模型弹窗 */
function openEditModelDialog(providerKey: string, model: ChatSettingsModel): void {
  editModelTarget.value = { providerKey, model }
  editModelDialogShow.value = true
}

/** 弹窗提交成功后的统一回调：刷新 model 列表 */
async function onDialogSaved(): Promise<void> {
  await modelStore.fetchModels()
}

// ============ 计算属性：各资源 tab 的 scope 分组视图 ============

/** Agent 分组视图（按 agent.scope 字段分组，内置+全局级+项目级） */
const agentGroups = computed(() => {
  const groups = groupByScope<Agent>(agentStore.agents, (a) => a.scope)
  return sortedGroups(groups)
})

/** Skill 分组视图（按 source 字段分组） */
const skillGroups = computed(() => {
  const groups = groupByScope<SkillInfo>(skillStore.skills, (s) => s.source)
  return sortedGroups(groups)
})

/** Tool 分组视图（按 tool.scope 字段分组，当前固定为内置） */
const toolGroups = computed(() => {
  const groups = groupByScope<ToolDetail>(toolDetails.value, (t) => t.scope)
  return sortedGroups(groups)
})

/** Rule 分组视图（按 scope 字段分组） */
const ruleGroups = computed(() => {
  const groups = groupByScope<RuleInfo>(ruleStore.rules, (r) => r.scope)
  return sortedGroups(groups)
})

/** YuemoMd 分组视图（按 scope 字段分组） */
const yuemoMdGroups = computed(() => {
  const groups = groupByScope<YuemoMdInfo>(yuemoMdStore.files, (f) => f.scope)
  return sortedGroups(groups)
})

// ============ TTS tab：编辑 tts 段四字段 ============

/**
 * TTS provider 类型 → 中文标签映射（用于卡片展示，type 标签）。
 *
 * 直接复用 tts-field-schemas 中的 TTS_TYPE_LABEL，避免类型选项分散在两处维护。
 * 新增 provider 类型时只需在 tts-field-schemas.ts 注册一次。
 */
const TTS_TYPE_LABEL = TTS_TYPE_LABEL_SCHEMA

/** TTS 配置当前编辑值（从 settingsConfigStore.settings.ttsModels 派生，双向绑定到表单） */
const ttsConfig = computed(() => settingsConfigStore.settings.ttsModels)

/**
 * TTS provider 列表（转为数组便于 v-for）。
 *
 * 每项结构：{ key, provider, models }。key 用于编辑/删除/默认判断；
 * provider 是完整 TtsProviderDefinition；models 是 provider.models 转数组（便于嵌套 v-for）。
 */
const ttsProviderList = computed(() => {
  const tts = ttsConfig.value
  if (!tts) return [] as Array<{ key: string; provider: TtsProviderDefinition; models: Array<{ key: string; model: TtsModelDefinition }> }>
  return Object.entries(tts.providers).map(([key, provider]) => ({
    key,
    provider,
    // 兜底旧格式数据（多模型重构前的 provider 无 models 字段，后端未重启或 settings.json 旧数据）
    models: Object.entries(provider.models ?? {}).map(([mk, m]) => ({ key: mk, model: m }))
  }))
})

/** 模型参数摘要文本（对齐 Models tab 的行内副标题展示，保留 TTS 模型参数细节） */
function ttsModelParamsDesc(m: { model: TtsModelDefinition }): string {
  const entries = Object.entries(m.model.params ?? {})
  const paramsText = entries.length
    ? entries.map(([pk, pv]) => `${pk}: ${String(pv)}`).join(' · ')
    : '全部使用默认值'
  return `参数 ${paramsText}`
}

/**
 * 添加 TTS provider：打开弹窗（弹窗内提交时调 saveTts 持久化）。
 *
 * ponytail: 改为弹窗模式后，本函数只负责打开弹窗；表单填写与持久化逻辑都在
 * AddTtsProviderDialog 内，避免主视图承担过多表单状态。
 */
function handleAddTtsProvider(): void {
  addTtsProviderDialogShow.value = true
}

/**
 * 删除 TTS provider：若为默认 provider 则禁止删除，否则确认后移除并 saveTts。
 */
async function handleDeleteTtsProvider(key: string): Promise<void> {
  const tts = settingsConfigStore.settings.ttsModels
  if (!tts) return
  // 检查是否为默认 provider
  if (tts.defaultModel?.provider === key) {
    message.warning(`「${key}」是当前默认 TTS Provider，无法删除。请先添加其他 Provider 并设为默认。`)
    return
  }
  dialog.warning({
    title: '删除 TTS Provider',
    content: `确定删除 TTS provider「${key}」？此操作将一并删除其下所有模型，且不可撤销。`,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      const newProviders = { ...tts.providers }
      delete newProviders[key]
      tts.providers = newProviders
      const ok = await settingsConfigStore.saveTts()
      if (ok) {
        message.success(`已删除 TTS provider: ${key}`)
      } else {
        message.error(settingsConfigStore.error ?? '保存失败')
      }
    }
  })
}

/** 打开编辑 TTS provider 弹窗 */
function openEditTtsProviderDialog(key: string, provider: TtsProviderDefinition): void {
  editTtsProviderTarget.value = { key, provider }
  editTtsProviderDialogShow.value = true
}

/** 打开添加 TTS 模型弹窗（在指定 provider 下添加） */
function handleAddTtsModel(providerKey: string): void {
  addTtsModelProviderKey.value = providerKey
  addTtsModelDialogShow.value = true
}

/**
 * 删除 TTS 模型：若为默认模型则禁止删除，否则确认后移除并 saveTts。
 */
async function handleDeleteTtsModel(providerKey: string, modelKey: string): Promise<void> {
  const tts = settingsConfigStore.settings.ttsModels
  if (!tts) return
  // 检查是否为默认模型
  if (tts.defaultModel?.provider === providerKey && tts.defaultModel?.model === modelKey) {
    message.warning(`「${providerKey}/${modelKey}」是当前默认 TTS 模型，无法删除。请先添加其他模型并设为默认。`)
    return
  }
  dialog.warning({
    title: '删除 TTS 模型',
    content: `确定删除 TTS 模型「${providerKey}/${modelKey}」？此操作不可撤销。`,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      const provider = tts.providers[providerKey]
      if (!provider) return
      const newModels = { ...provider.models }
      delete newModels[modelKey]
      tts.providers = {
        ...tts.providers,
        [providerKey]: { ...provider, models: newModels }
      }
      const ok = await settingsConfigStore.saveTts()
      if (ok) {
        message.success(`已删除 TTS 模型: ${modelKey}`)
      } else {
        message.error(settingsConfigStore.error ?? '保存失败')
      }
    }
  })
}

/**
 * 设为默认 TTS 模型：直接更新 defaultModel={provider,model} 并 saveTts 持久化。
 * 非破坏性操作，无需二次确认。
 */
async function handleSetDefaultTtsModel(providerKey: string, modelKey: string): Promise<void> {
  const tts = settingsConfigStore.settings.ttsModels
  if (!tts) return
  tts.defaultModel = { provider: providerKey, model: modelKey }
  const ok = await settingsConfigStore.saveTts()
  if (ok) {
    message.success(`已设为默认 TTS 模型: ${providerKey}/${modelKey}`)
  } else {
    message.error(settingsConfigStore.error ?? '保存失败')
  }
}

/** 打开编辑 TTS 模型弹窗 */
function openEditTtsModelDialog(providerKey: string, modelKey: string, model: TtsModelDefinition): void {
  editTtsModelTarget.value = { providerKey, modelKey, model }
  editTtsModelDialogShow.value = true
}

/** 弹窗显示状态与编辑目标 */
const addTtsProviderDialogShow = ref(false)
const editTtsProviderDialogShow = ref(false)
const editTtsProviderTarget = ref<{ key: string; provider: TtsProviderDefinition } | null>(null)
const addTtsModelDialogShow = ref(false)
const addTtsModelProviderKey = ref<string | null>(null)
const editTtsModelDialogShow = ref(false)
const editTtsModelTarget = ref<{ providerKey: string; modelKey: string; model: TtsModelDefinition } | null>(null)

// ============ TTS 测试播放（复用 useTtsAudioPlayer 验证 DashScopeTtsProvider + 前端播放器） ============

/**
 * TTS 音频播放器实例（模块级单例）。
 *
 * 与 InputBar 用的同一实例，按 audioId 聚合 base64 mp3 解码播放。测试播放走相同的 onStarted→onDelta→onEnded
 * 流程，等价于真实 TTS 流，可一并验证前端播放器能否正常解码 mp3。
 */
const ttsPlayer = useTtsAudioPlayer()

/** 测试播放文本（默认一句中文短句，覆盖典型合成场景） */
const ttsTestText = ref('你好，这是 TTS 测试播放。')

/** 测试播放选定的 provider key（空字符串=走 defaultModel.provider） */
const ttsTestProvider = ref<string>('')

/** 测试播放选定的 model key（空字符串=走默认模型） */
const ttsTestModel = ref<string>('')

/** 测试播放 loading（合成请求中） */
const ttsTesting = ref(false)

/** 最近一次测试合成的错误信息（成功时为 null，用于面板内联展示） */
const ttsTestError = ref<string | null>(null)

/** NSelect 选项标签渲染：默认项在标签后追加绿色「默认」标签（对齐 Provider/模型卡片的绿色默认标签） */
function renderSelectLabel(option: { label?: string; isDefault?: boolean }): VNodeChild {
  return h('div', { class: 'select-option-with-tag' }, [
    h('span', option.label ?? ''),
    option.isDefault ? h(NTag, { size: 'small', type: 'success', bordered: false }, { default: () => '默认' }) : null
  ])
}

/** 测试播放 provider 下拉选项（从 ttsConfig.providers keys 派生，默认 provider 打绿色「默认」标签） */
const ttsProviderStatus = ref<Record<string, TtsProviderSupport>>({})

/**
 * 拉取所有已配置 TTS provider 的环境自检结果（设置页展示"是否支持 + 原因 + 引导"）。
 *
 * 在 tts 段加载完成后调用；失败静默降级为空 Map（不影响主流程，仅少展示一个提示）。
 */
async function loadTtsProviderStatus(): Promise<void> {
  try {
    ttsProviderStatus.value = await getTtsProviderStatus()
  } catch {
    ttsProviderStatus.value = {}
  }
}

/** 取指定 provider 的自检结果（未查询到视为支持，避免误报） */
function ttsSupportOf(providerKey: string): TtsProviderSupport | null {
  return ttsProviderStatus.value[providerKey] ?? null
}

const ttsTestProviderOptions = computed(() => {
  const tts = ttsConfig.value
  if (!tts) return []
  return Object.keys(tts.providers).map((k) => ({
    label: k,
    value: k,
    isDefault: tts.defaultModel?.provider === k
  }))
})

/** 测试播放模型下拉选项（根据选中的 provider 动态加载其模型列表，默认模型打绿色「默认」标签） */
const ttsTestModelOptions = computed(() => {
  const tts = ttsConfig.value
  if (!tts) return []
  const targetProvider = ttsTestProvider.value || tts.defaultModel?.provider
  if (!targetProvider || !tts.providers[targetProvider]) return []
  const provider = tts.providers[targetProvider]
  const isDefaultProvider = tts.defaultModel?.provider === targetProvider
  return Object.entries(provider.models).map(([key, m]) => ({
    label: `${key}（${m.displayName}）`,
    value: key,
    isDefault: isDefaultProvider && tts.defaultModel?.model === key
  }))
})

/** 切换 provider 时重置模型选择（仅当当前模型在新 provider 中不存在时） */
watch(ttsTestProvider, (newProvider) => {
  const tts = ttsConfig.value
  if (!tts) {
    ttsTestModel.value = ''
    return
  }
  const provider = tts.providers[newProvider]
  if (!provider || !provider.models[ttsTestModel.value]) {
    ttsTestModel.value = ''
  }
})

/** 配置加载后初始化默认选中（打开时默认选中默认 provider/model，无则不选中） */
let ttsTestInitialized = false
watch(
  ttsConfig,
  (tts) => {
    if (ttsTestInitialized || !tts) return
    ttsTestInitialized = true
    const dm = tts.defaultModel
    if (dm?.provider && tts.providers[dm.provider]) {
      ttsTestProvider.value = dm.provider
      if (dm.model && tts.providers[dm.provider].models[dm.model]) {
        ttsTestModel.value = dm.model
      }
    }
  },
  { immediate: true }
)

/**
 * 触发测试播放。
 *
 * 流程：调后端 POST /api/config/tts/test 拿到 base64 mp3 → 调 player.onStarted 创建流 → onDelta 推送 →
 * onEnded 标记结束。player 内部按 audioId 解码 base64 → decodeAudioData → 排队播放。
 * 合成失败时 player 流不创建，错误内联展示 + message.error。
 */
async function handleTestTts(): Promise<void> {
  const text = ttsTestText.value.trim()
  if (!text) {
    message.warning('请输入测试文本')
    return
  }
  // 前端拦截：未选中 Provider 或模型时不允许发起测试
  if (!ttsTestProvider.value) {
    message.warning('请先选择 Provider')
    return
  }
  if (!ttsTestModel.value) {
    message.warning('请先选择模型')
    return
  }
  // provider 环境自检：本机不支持时提前给出原因 + 引导，避免发起无效的合成请求
  const support = ttsSupportOf(ttsTestProvider.value)
  if (support && !support.supported) {
    ttsTestError.value = `${support.reason}；${support.guidance}`
    message.error(`TTS 环境不支持：${support.reason}`)
    return
  }
  ttsTesting.value = true
  ttsTestError.value = null
  // 停止上一次播放，避免叠加
  ttsPlayer.stopAll()
  try {
    console.log('[TTS-TEST] handleTestTts 开始', { provider: ttsTestProvider.value, model: ttsTestModel.value })
    const audioBase64 = await testTts(text, ttsTestProvider.value, ttsTestModel.value)
    console.log('[TTS-TEST] 3. handleTestTts 拿到 base64', { length: audioBase64?.length })
    // 生成唯一 audioId，模拟后端 AudioStarted/Delta/Ended 事件流
    const audioId = typeof crypto !== 'undefined' && 'randomUUID' in crypto
      ? `tts-test-${crypto.randomUUID()}`
      : `tts-test-${Date.now()}`
    console.log('[TTS-TEST] 4. 调用 onStarted', { audioId })
    ttsPlayer.onStarted('tts-test', audioId, 0)
    console.log('[TTS-TEST] 5. 调用 onDelta', { audioId, base64Len: audioBase64?.length })
    await ttsPlayer.onDelta('tts-test', audioId, 0, audioBase64)
    console.log('[TTS-TEST] 6. 调用 onEnded', { audioId })
    ttsPlayer.onEnded('tts-test', audioId, 0)
    message.success('TTS 合成成功，开始播放')
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e)
    console.error('[TTS-TEST] handleTestTts 异常', e)
    ttsTestError.value = msg
    message.error(`TTS 测试失败：${msg}`)
  } finally {
    ttsTesting.value = false
  }
}

/** 停止测试播放（清空 player 队列并停止当前 source） */
function handleStopTtsTest(): void {
  ttsPlayer.stopAll()
  message.info('已停止播放')
}

// ============ ASR tab：编辑 asr 段三字段（enabled/defaultModel/providers） ============

/**
 * ASR provider 类型 → 中文标签映射（用于卡片展示，type 标签）。
 *
 * 直接复用 asr-field-schemas 中的 ASR_TYPE_LABEL，避免类型选项分散在两处维护。
 */
const ASR_TYPE_LABEL = ASR_TYPE_LABEL_SCHEMA

/** ASR 配置当前编辑值（从 settingsConfigStore.settings.asrModels 派生，双向绑定到表单） */
const asrConfig = computed(() => settingsConfigStore.settings.asrModels)

/**
 * ASR provider 列表（转为数组便于 v-for）。
 *
 * 每项结构：{ key, provider, models }，对齐 TTS providerList 设计。
 */
const asrProviderList = computed(() => {
  const asr = asrConfig.value
  if (!asr) return [] as Array<{ key: string; provider: AsrProviderDefinition; models: Array<{ key: string; model: TtsModelDefinition }> }>
  return Object.entries(asr.providers).map(([key, provider]) => ({
    key,
    provider,
    models: Object.entries(provider.models ?? {}).map(([mk, m]) => ({ key: mk, model: m }))
  }))
})

/** 模型参数摘要文本（对齐 Models tab 的行内副标题展示，保留 ASR 模型参数细节） */
function asrModelParamsDesc(m: { model: TtsModelDefinition }): string {
  const entries = Object.entries(m.model.params ?? {})
  const paramsText = entries.length
    ? entries.map(([pk, pv]) => `${pk}: ${String(pv)}`).join(' · ')
    : '全部使用默认值'
  return `参数 ${paramsText}`
}

/** 添加 ASR provider：打开弹窗 */
function handleAddAsrProvider(): void {
  addAsrProviderDialogShow.value = true
}

/**
 * 删除 ASR provider：若为默认 provider 则禁止删除，否则确认后移除并 saveAsr。
 */
async function handleDeleteAsrProvider(key: string): Promise<void> {
  const asr = settingsConfigStore.settings.asrModels
  if (!asr) return
  if (asr.defaultModel?.provider === key) {
    message.warning(`「${key}」是当前默认 ASR Provider，无法删除。请先添加其他 Provider 并设为默认。`)
    return
  }
  dialog.warning({
    title: '删除 ASR Provider',
    content: `确定删除 ASR provider「${key}」？此操作将一并删除其下所有模型，且不可撤销。`,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      const newProviders = { ...asr.providers }
      delete newProviders[key]
      asr.providers = newProviders
      const ok = await settingsConfigStore.saveAsr()
      if (ok) {
        message.success(`已删除 ASR provider: ${key}`)
      } else {
        message.error(settingsConfigStore.error ?? '保存失败')
      }
    }
  })
}

/** 打开编辑 ASR provider 弹窗 */
function openEditAsrProviderDialog(key: string, provider: AsrProviderDefinition): void {
  editAsrProviderTarget.value = { key, provider }
  editAsrProviderDialogShow.value = true
}

/** 打开添加 ASR 模型弹窗（在指定 provider 下添加） */
function handleAddAsrModel(providerKey: string): void {
  addAsrModelProviderKey.value = providerKey
  addAsrModelDialogShow.value = true
}

/**
 * 删除 ASR 模型：若为默认模型则禁止删除，否则确认后移除并 saveAsr。
 */
async function handleDeleteAsrModel(providerKey: string, modelKey: string): Promise<void> {
  const asr = settingsConfigStore.settings.asrModels
  if (!asr) return
  // 检查是否为默认模型
  if (asr.defaultModel?.provider === providerKey && asr.defaultModel?.model === modelKey) {
    message.warning(`「${providerKey}/${modelKey}」是当前默认 ASR 模型，无法删除。请先添加其他模型并设为默认。`)
    return
  }
  dialog.warning({
    title: '删除 ASR 模型',
    content: `确定删除 ASR 模型「${providerKey}/${modelKey}」？此操作不可撤销。`,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      const provider = asr.providers[providerKey]
      if (!provider) return
      const newModels = { ...provider.models }
      delete newModels[modelKey]
      asr.providers = {
        ...asr.providers,
        [providerKey]: { ...provider, models: newModels }
      }
      const ok = await settingsConfigStore.saveAsr()
      if (ok) {
        message.success(`已删除 ASR 模型: ${modelKey}`)
      } else {
        message.error(settingsConfigStore.error ?? '保存失败')
      }
    }
  })
}

/**
 * 设为默认 ASR 模型：直接更新 defaultModel={provider,model} 并 saveAsr 持久化。
 * 非破坏性操作，无需二次确认。
 */
async function handleSetDefaultAsrModel(providerKey: string, modelKey: string): Promise<void> {
  const asr = settingsConfigStore.settings.asrModels
  if (!asr) return
  asr.defaultModel = { provider: providerKey, model: modelKey }
  const ok = await settingsConfigStore.saveAsr()
  if (ok) {
    message.success(`已设为默认 ASR 模型: ${providerKey}/${modelKey}`)
  } else {
    message.error(settingsConfigStore.error ?? '保存失败')
  }
}

/** 打开编辑 ASR 模型弹窗 */
function openEditAsrModelDialog(providerKey: string, modelKey: string, model: TtsModelDefinition): void {
  editAsrModelTarget.value = { providerKey, modelKey, model }
  editAsrModelDialogShow.value = true
}

/** 弹窗显示状态与编辑目标 */
const addAsrProviderDialogShow = ref(false)
const editAsrProviderDialogShow = ref(false)
const editAsrProviderTarget = ref<{ key: string; provider: AsrProviderDefinition } | null>(null)
const addAsrModelDialogShow = ref(false)
const addAsrModelProviderKey = ref<string | null>(null)
const editAsrModelDialogShow = ref(false)
const editAsrModelTarget = ref<{ providerKey: string; modelKey: string; model: TtsModelDefinition } | null>(null)

// ============ ASR 测试转录（麦克风录音 → 上传 → 转写） ============

/** 录音目标采样率（与 useVoiceInput 一致，silero VAD/ASR provider 验证过的 16kHz） */
const ASR_TEST_SAMPLE_RATE = 16000

/** 录音时长上限（秒），到点自动停止并提交转写 */
const ASR_TEST_MAX_SECONDS = 60

/** 测试转录选定的 provider key（空字符串=走 defaultModel.provider） */
const asrTestProvider = ref<string>('')

/** 测试转录选定的 model key（空字符串=走 defaultModel.model） */
const asrTestModel = ref<string>('')

/** 测试转录 loading（上传+转写 roundtrip 中） */
const asrTesting = ref(false)

/** 正在录音（MediaRecorder 已 start，麦克风占用中） */
const asrRecording = ref(false)

/** 已录秒数（0 → 60，UI 实时显示） */
const asrRecordSeconds = ref(0)

/** 最近一次测试转录的错误信息（成功时为 null） */
const asrTestError = ref<string | null>(null)

/** 最近一次测试转录的结果文本 */
const asrTestResult = ref<string | null>(null)

// —— 录音原生资源（非响应式，避免触发不必要的 re-render） ——
let mediaRecorder: MediaRecorder | null = null
let audioChunks: Blob[] = []
let mediaStream: MediaStream | null = null
let recordTimer: ReturnType<typeof setInterval> | null = null

/** 测试转录 provider 下拉选项（从 asrConfig.providers keys 派生，默认 provider 打绿色「默认」标签） */
const asrTestProviderOptions = computed(() => {
  const asr = asrConfig.value
  if (!asr) return []
  return Object.keys(asr.providers).map((k) => ({
    label: k,
    value: k,
    isDefault: asr.defaultModel?.provider === k
  }))
})

/** 测试转录 model 下拉选项（根据选中的 provider 动态派生，默认模型打绿色「默认」标签） */
const asrTestModelOptions = computed(() => {
  const asr = asrConfig.value
  if (!asr) return [] as Array<{ label: string; value: string; isDefault: boolean }>
  const providerKey = asrTestProvider.value || asr.defaultModel?.provider
  if (!providerKey) return [] as Array<{ label: string; value: string; isDefault: boolean }>
  const provider = asr.providers[providerKey]
  if (!provider) return [] as Array<{ label: string; value: string; isDefault: boolean }>
  const isDefaultProvider = asr.defaultModel?.provider === providerKey
  return Object.entries(provider.models ?? {}).map(([mk, m]) => ({
    label: `${m.displayName} (${mk})`,
    value: mk,
    isDefault: isDefaultProvider && asr.defaultModel?.model === mk
  }))
})

/** 切换 provider 时重置模型选择（仅当当前模型在新 provider 中不存在时） */
watch(asrTestProvider, (newProvider) => {
  const asr = asrConfig.value
  if (!asr) {
    asrTestModel.value = ''
    return
  }
  const provider = asr.providers[newProvider]
  if (!provider || !provider.models[asrTestModel.value]) {
    asrTestModel.value = ''
  }
})

/** 配置加载后初始化默认选中（打开时默认选中默认 provider/model，无则不选中） */
let asrTestInitialized = false
watch(
  asrConfig,
  (asr) => {
    if (asrTestInitialized || !asr) return
    asrTestInitialized = true
    const dm = asr.defaultModel
    if (dm?.provider && asr.providers[dm.provider]) {
      asrTestProvider.value = dm.provider
      if (dm.model && asr.providers[dm.provider].models[dm.model]) {
        asrTestModel.value = dm.model
      }
    }
  },
  { immediate: true }
)

/**
 * 开始录音：getUserMedia → MediaRecorder.start，启动 60s 计时器。
 * 失败（麦克风权限被拒/设备不可用）时提示用户，不静默吞错。
 */
async function handleStartRecord(): Promise<void> {
  // 前端拦截：未选中 Provider 或模型时不允许发起测试
  if (!asrTestProvider.value) {
    message.warning('请先选择 Provider')
    return
  }
  if (!asrTestModel.value) {
    message.warning('请先选择模型')
    return
  }
  // 清空上一轮结果
  asrTestResult.value = null
  asrTestError.value = null
  asrRecordSeconds.value = 0
  audioChunks = []
  try {
    mediaStream = await navigator.mediaDevices.getUserMedia({ audio: true })
    mediaRecorder = new MediaRecorder(mediaStream)
    mediaRecorder.ondataavailable = (e) => {
      if (e.data.size > 0) audioChunks.push(e.data)
    }
    mediaRecorder.onstop = () => {
      const blob = new Blob(audioChunks, { type: 'audio/webm' })
      void processRecordedAudio(blob)
    }
    mediaRecorder.start()
    asrRecording.value = true
    // 启动秒数计时器，到 60s 自动停止
    recordTimer = setInterval(() => {
      asrRecordSeconds.value += 1
      if (asrRecordSeconds.value >= ASR_TEST_MAX_SECONDS) {
        void handleStopRecord()
      }
    }, 1000)
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e)
    asrTestError.value = `麦克风启动失败：${msg}`
    message.error(`麦克风启动失败，请检查麦克风权限：${msg}`)
    // 释放可能已分配的资源
    if (mediaStream) {
      mediaStream.getTracks().forEach((t) => t.stop())
      mediaStream = null
    }
  }
}

/**
 * 停止录音：清理计时器 + stop MediaRecorder + 释放麦克风 track。
 * MediaRecorder.onstop 回调会接着调 processRecordedAudio 完成转写。
 */
async function handleStopRecord(): Promise<void> {
  if (!asrRecording.value) return
  asrRecording.value = false
  if (recordTimer) {
    clearInterval(recordTimer)
    recordTimer = null
  }
  if (mediaRecorder && mediaRecorder.state !== 'inactive') {
    mediaRecorder.requestData()
    mediaRecorder.stop()
  }
  if (mediaStream) {
    mediaStream.getTracks().forEach((t) => t.stop())
    mediaStream = null
  }
}

/**
 * 处理录音 Blob：解码 webm → 降采样到 16kHz PCM → 封装 WAV → 上传 → 转写 → 回填。
 *
 * ponytail: 复用 vad-web 自带的 utils.encodeWAV 封装 PCM→WAV，与 useVoiceInput 生产链路完全一致。
 * 天花板：线性插值降采样质量足够 ASR，不需要专业重采样库；若后续引入 OfflineAudioContext 可替换。
 */
async function processRecordedAudio(blob: Blob): Promise<void> {
  asrTesting.value = true
  asrTestError.value = null
  asrTestResult.value = null
  let audioCtx: AudioContext | null = null
  try {
    const arrayBuffer = await blob.arrayBuffer()
    audioCtx = new AudioContext()
    const audioBuffer = await audioCtx.decodeAudioData(arrayBuffer)
    // 取 channel 0
    const srcData = audioBuffer.getChannelData(0)
    const srcRate = audioBuffer.sampleRate
    // 降采样到 16kHz（线性插值）
    const ratio = srcRate / ASR_TEST_SAMPLE_RATE
    const dstLen = Math.floor(srcData.length / ratio)
    const pcm = new Float32Array(dstLen)
    for (let i = 0; i < dstLen; i++) {
      const srcIdx = i * ratio
      const i0 = Math.floor(srcIdx)
      const i1 = Math.min(i0 + 1, srcData.length - 1)
      const frac = srcIdx - i0
      pcm[i] = srcData[i0] * (1 - frac) + srcData[i1] * frac
    }
    // 封装 WAV：format=1(PCM)、16kHz、单声道、16-bit（与 useVoiceInput 一致）
    const wavBuffer = utils.encodeWAV(pcm, 1, ASR_TEST_SAMPLE_RATE, 1, 16)
    const wavBlob = new Blob([wavBuffer], { type: 'audio/wav' })
    // 按选中模型 delivery 分支：base64 直接编码推送，url 走对象存储上传
    const delivery = resolveAsrDelivery(asrConfig.value, asrTestProvider.value, asrTestModel.value)
    let text: string
    if (delivery === 'base64') {
      const audioBase64 = await blobToBase64(wavBlob)
      text = (await transcribeAudioBase64(audioBase64, asrTestProvider.value, asrTestModel.value)).text
    } else {
      const { url } = await uploadAudio(wavBlob, 'voice.wav')
      text = (await transcribeAudio(url, asrTestProvider.value, asrTestModel.value)).text
    }
    asrTestResult.value = text
    message.success('ASR 转录成功')
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e)
    asrTestError.value = msg
    message.error(`ASR 转录失败：${msg}`)
  } finally {
    asrTesting.value = false
    if (audioCtx) {
      try {
        await audioCtx.close()
      } catch {
        // 忽略关闭失败
      }
    }
    // 清空 chunks 释放内存
    audioChunks = []
  }
}

// ============ Embedding tab：编辑 embedding 段 providers（模型选择由记忆配置 memory.embeddingModel 承担） ============

/**
 * Embedding provider 类型 → 中文标签映射（用于卡片展示，type 标签）。
 *
 * 直接复用 embedding-field-schemas 中的 EMBEDDING_TYPE_LABEL，避免类型选项分散在两处维护。
 * 新增 provider 类型时只需在 embedding-field-schemas.ts 注册一次。
 */
const EMBEDDING_TYPE_LABEL = EMBEDDING_TYPE_LABEL_SCHEMA

/** Embedding 配置当前编辑值（从 settingsConfigStore.settings.embeddingModels 派生，双向绑定到表单） */
const embeddingConfig = computed(() => settingsConfigStore.settings.embeddingModels)

/**
 * Embedding provider 列表（转为数组便于 v-for）。
 *
 * 每项结构：{ key, provider, models }，对齐 TTS providerList 设计。
 */
const embeddingProviderList = computed(() => {
  const emb = embeddingConfig.value
  if (!emb) return [] as Array<{ key: string; provider: EmbeddingProviderDefinition; models: Array<{ key: string; model: EmbeddingModelDefinition }> }>
  return Object.entries(emb.providers).map(([key, provider]) => ({
    key,
    provider,
    models: Object.entries(provider.models ?? {}).map(([mk, m]) => ({ key: mk, model: m }))
  }))
})

/** 模型参数摘要文本（对齐 Models tab 的行内副标题展示，保留 Embedding 模型参数细节） */
function embeddingModelParamsDesc(m: { model: EmbeddingModelDefinition }): string {
  const entries = Object.entries(m.model.params ?? {})
  const paramsText = entries.length
    ? entries.map(([pk, pv]) => `${pk}: ${String(pv)}`).join(' · ')
    : '全部使用默认值'
  return `参数 ${paramsText}`
}

/** 添加 Embedding provider：打开弹窗（弹窗内提交时调 saveEmbedding 持久化） */
function handleAddEmbeddingProvider(): void {
  addEmbeddingProviderDialogShow.value = true
}

/**
 * 记忆当前选择的嵌入模型（memory.embeddingModel，provider + model 组合）；未选择时返回 null。
 * 用于 Embedding tab 展示「使用中」标记与删除保护。
 */
const selectedEmbeddingModel = computed<{ provider: string; model: string } | null>(() => {
  const mem = settingsConfigStore.settings.memory
  const sel = mem?.embeddingModel
  return sel && sel.provider && sel.model ? { provider: sel.provider, model: sel.model } : null
})

/** 判断指定 provider（可带 model）是否为记忆当前使用的嵌入模型 */
function isSelectedEmbeddingModel(providerKey: string, modelKey?: string): boolean {
  const sel = selectedEmbeddingModel.value
  if (!sel) return false
  if (modelKey === undefined) return sel.provider === providerKey
  return sel.provider === providerKey && sel.model === modelKey
}

/**
 * 删除 Embedding provider：若为记忆当前使用的嵌入模型所属 provider 则禁止删除，否则确认后移除并 saveEmbedding。
 */
async function handleDeleteEmbeddingProvider(key: string): Promise<void> {
  const emb = settingsConfigStore.settings.embeddingModels
  if (!emb) return
  if (isSelectedEmbeddingModel(key)) {
    message.warning(`「${key}」是记忆当前使用的嵌入模型 Provider，无法删除。请先在记忆配置中切换嵌入模型。`)
    return
  }
  dialog.warning({
    title: '删除 Embedding Provider',
    content: `确定删除 Embedding provider「${key}」？此操作将一并删除其下所有模型，且不可撤销。`,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      const newProviders = { ...emb.providers }
      delete newProviders[key]
      emb.providers = newProviders
      const ok = await settingsConfigStore.saveEmbedding()
      if (ok) {
        message.success(`已删除 Embedding provider: ${key}`)
      } else {
        message.error(settingsConfigStore.error ?? '保存失败')
      }
    }
  })
}

/** 打开编辑 Embedding provider 弹窗 */
function openEditEmbeddingProviderDialog(key: string, provider: EmbeddingProviderDefinition): void {
  editEmbeddingProviderTarget.value = { key, provider }
  editEmbeddingProviderDialogShow.value = true
}

/** 打开添加 Embedding 模型弹窗（在指定 provider 下添加） */
function handleAddEmbeddingModel(providerKey: string): void {
  addEmbeddingModelProviderKey.value = providerKey
  addEmbeddingModelDialogShow.value = true
}

/**
 * 删除 Embedding 模型：若为记忆当前使用的嵌入模型则禁止删除，否则确认后移除并 saveEmbedding。
 */
async function handleDeleteEmbeddingModel(providerKey: string, modelKey: string): Promise<void> {
  const emb = settingsConfigStore.settings.embeddingModels
  if (!emb) return
  if (isSelectedEmbeddingModel(providerKey, modelKey)) {
    message.warning(`「${providerKey}/${modelKey}」是记忆当前使用的嵌入模型，无法删除。请先在记忆配置中切换嵌入模型。`)
    return
  }
  dialog.warning({
    title: '删除 Embedding 模型',
    content: `确定删除 Embedding 模型「${providerKey}/${modelKey}」？此操作不可撤销。`,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      const provider = emb.providers[providerKey]
      if (!provider) return
      const newModels = { ...provider.models }
      delete newModels[modelKey]
      emb.providers = {
        ...emb.providers,
        [providerKey]: { ...provider, models: newModels }
      }
      const ok = await settingsConfigStore.saveEmbedding()
      if (ok) {
        message.success(`已删除 Embedding 模型: ${modelKey}`)
      } else {
        message.error(settingsConfigStore.error ?? '保存失败')
      }
    }
  })
}

/** 打开编辑 Embedding 模型弹窗 */
function openEditEmbeddingModelDialog(providerKey: string, modelKey: string, model: EmbeddingModelDefinition): void {
  editEmbeddingModelTarget.value = { providerKey, modelKey, model }
  editEmbeddingModelDialogShow.value = true
}

/** 弹窗显示状态与编辑目标 */
const addEmbeddingProviderDialogShow = ref(false)
const editEmbeddingProviderDialogShow = ref(false)
const editEmbeddingProviderTarget = ref<{ key: string; provider: EmbeddingProviderDefinition } | null>(null)
const addEmbeddingModelDialogShow = ref(false)
const addEmbeddingModelProviderKey = ref<string | null>(null)
const editEmbeddingModelDialogShow = ref(false)
const editEmbeddingModelTarget = ref<{ providerKey: string; modelKey: string; model: EmbeddingModelDefinition } | null>(null)

// ============ Embedding 测试向量化（调 POST /api/config/embedding/test 验证配置 + 网络） ============

/** 测试向量化文本（默认一句中文短句） */
const embeddingTestText = ref('你好，这是 Embedding 向量化测试。')

/** 测试向量化选定的 provider key（空字符串=走记忆配置选择的嵌入模型 provider） */
const embeddingTestProvider = ref<string>('')

/** 测试向量化选定的 model key（空字符串=走记忆配置选择的嵌入模型 model） */
const embeddingTestModel = ref<string>('')

/** 测试向量化 loading（embed 请求中） */
const embeddingTesting = ref(false)

/** 最近一次测试的错误信息（成功时为 null，用于面板内联展示） */
const embeddingTestError = ref<string | null>(null)

/** 最近一次测试的结果（向量维度 + 前 10 维分量 + 耗时） */
const embeddingTestResult = ref<EmbeddingTestResult | null>(null)

/** 测试 provider 下拉选项（从 embeddingConfig.providers keys 派生，记忆当前使用的 provider 打绿色「使用中」标签） */
const embeddingTestProviderOptions = computed(() => {
  const emb = embeddingConfig.value
  if (!emb) return []
  return Object.keys(emb.providers).map((k) => ({
    label: k,
    value: k,
    isDefault: isSelectedEmbeddingModel(k)
  }))
})

/** 测试 model 下拉选项（根据选中的 provider 动态派生，记忆当前使用的模型打绿色「使用中」标签） */
const embeddingTestModelOptions = computed(() => {
  const emb = embeddingConfig.value
  if (!emb) return [] as Array<{ label: string; value: string; isDefault: boolean }>
  const providerKey = embeddingTestProvider.value || selectedEmbeddingModel.value?.provider
  if (!providerKey) return [] as Array<{ label: string; value: string; isDefault: boolean }>
  const provider = emb.providers[providerKey]
  if (!provider) return [] as Array<{ label: string; value: string; isDefault: boolean }>
  const isDefaultProvider = isSelectedEmbeddingModel(providerKey)
  return Object.entries(provider.models ?? {}).map(([mk, m]) => ({
    label: `${mk}（${m.displayName}）`,
    value: mk,
    isDefault: isDefaultProvider && selectedEmbeddingModel.value?.model === mk
  }))
})

/** 切换 provider 时重置模型选择（仅当当前模型在新 provider 中不存在时） */
watch(embeddingTestProvider, (newProvider) => {
  const emb = embeddingConfig.value
  if (!emb) {
    embeddingTestModel.value = ''
    return
  }
  const provider = emb.providers[newProvider]
  if (!provider || !provider.models[embeddingTestModel.value]) {
    embeddingTestModel.value = ''
  }
})

/** 配置加载后初始化默认选中（打开时默认选中记忆配置选择的 provider/model，无则不选中） */
let embeddingTestInitialized = false
watch(
  embeddingConfig,
  (emb) => {
    if (embeddingTestInitialized || !emb) return
    embeddingTestInitialized = true
    const sel = selectedEmbeddingModel.value
    if (sel?.provider && emb.providers[sel.provider]) {
      embeddingTestProvider.value = sel.provider
      if (sel.model && emb.providers[sel.provider].models[sel.model]) {
        embeddingTestModel.value = sel.model
      }
    }
  },
  { immediate: true }
)

/**
 * 触发测试向量化。
 *
 * 流程：调后端 POST /api/config/embedding/test 对测试文本 embed 一次，返回向量维度 + 前 10 维分量 + 耗时。
 * 同时验证：①provider/model 配置、API Key、网络是否正常 ②向量是否正常生成。
 */
async function handleTestEmbedding(): Promise<void> {
  const text = embeddingTestText.value.trim()
  if (!text) {
    message.warning('请输入测试文本')
    return
  }
  // 前端拦截：未选中 Provider 或模型时不允许发起测试
  if (!embeddingTestProvider.value) {
    message.warning('请先选择 Provider')
    return
  }
  if (!embeddingTestModel.value) {
    message.warning('请先选择模型')
    return
  }
  embeddingTesting.value = true
  embeddingTestError.value = null
  embeddingTestResult.value = null
  try {
    const result = await testEmbedding(text, embeddingTestProvider.value, embeddingTestModel.value)
    embeddingTestResult.value = result
    message.success(`Embedding 测试成功（维度 ${result.dimensions}，耗时 ${result.costMs}ms）`)
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e)
    embeddingTestError.value = msg
    message.error(`Embedding 测试失败：${msg}`)
  } finally {
    embeddingTesting.value = false
  }
}

// ============ tab 切换的副作用加载 ============
// ===== 记忆配置：草稿 + 保存按钮 =====
/** 记忆配置「已保存」基准快照（JSON 序列化解引用，用于判定是否 dirty） */
const memorySnapshot = ref<string | null>(null)
/** 记忆配置保存中（防重复点击 / 按钮 loading） */
const memorySaving = ref(false)
/** 记忆配置是否有未保存改动（草稿 ≠ 基准） */
const memoryDirty = computed(() => {
  const cfg = settingsConfigStore.settings.memory
  return memorySnapshot.value !== null && cfg != null && JSON.stringify(cfg) !== memorySnapshot.value
})

/** 首次进入记忆 tab 时记录基准快照（memorySnapshot 已存在则跳过，避免覆盖用户未保存草稿） */
function initMemorySnapshot(): void {
  if (memorySnapshot.value !== null) return
  const cfg = settingsConfigStore.settings.memory
  memorySnapshot.value = cfg == null ? null : JSON.stringify(cfg)
  memorySavedEmbeddingSignature.value = embeddingSignature(cfg?.embeddingModel)
}

/** ConfigSection(manual) 字段变化：写入 store.settings.memory 草稿（响应式驱动显示与 dependents，但不落 PATCH） */
function onMemoryChange(path: string, value: unknown): void {
  const cfg = settingsConfigStore.settings.memory
  if (!cfg) return
  const segments = path.replace(/^memory\./, '').split('.')
  let target: Record<string, unknown> = cfg
  for (let i = 0; i < segments.length - 1; i++) {
    const next = target[segments[i]]
    if (next == null || typeof next !== 'object') return // 中间节点缺失：安全忽略
    target = next as Record<string, unknown>
  }
  target[segments[segments.length - 1]] = value
}

// ===== 记忆 tab：存储与提取（范式选择器置顶，按 storageMode/engine 分支显隐字段，不统一全显示） =====

/** 当前存储范式是否为文档型（memory.storageMode === 'document'） */
const memoryIsDocument = computed(() => settingsConfigStore.settings.memory?.storageMode === 'document')

/** 当前生效向量引擎（memory.vectorStore.engine，缺省视为 file） */
const memoryVectorEngine = computed(() => settingsConfigStore.settings.memory?.vectorStore?.engine ?? 'file')

/** 当前引擎的连接参数字段（metadata 按 engineParams.<engine>. 前缀过滤，数据驱动无引擎硬编码） */
const memoryVectorParamFields = computed<FieldMeta[]>(() =>
  settingsConfigStore.metadata.filter(
    (m) => m.path.startsWith('memory.vectorStore.engineParams.') &&
      m.path.split('.')[3] === memoryVectorEngine.value
  )
)

/** 从 metadata 按 path 取字段元数据 */
function memoryFieldMeta(path: string): FieldMeta | undefined {
  return settingsConfigStore.metadata.find((m) => m.path === path)
}

/** 从 memory 草稿按 path 取值（支持嵌套，缺省返回 null） */
function getMemoryValue(path: string): unknown {
  const segments = path.replace(/^memory\./, '').split('.')
  let acc: unknown = settingsConfigStore.settings.memory
  for (const seg of segments) {
    if (acc == null) return null
    acc = (acc as Record<string, unknown>)[seg]
  }
  return acc ?? null
}

/**
 * 存储与提取可见字段（顺序固定：范式选择器 → 范式专属字段 → 通用字段）：
 * - document → documentStore.format + documentStore.storePath（文档型：零 embedding 依赖）
 * - vector   → vectorStore.engine（file/chroma）；chroma 时显示连接参数，否则显示 storePath
 * - maxExtractLength 与范式无关，两种模式下均显示
 * 整卡随记忆开关（memoryEnabledDraft）联动隐藏，此处仅按 storageMode/engine 分支取字段；
 * 仅返回 metadata 中存在的字段，避免 schema 缺失时渲染空控件。
 */
const memoryStorageFields = computed<FieldMeta[]>(() => {
  const fields: FieldMeta[] = []
  const pushIf = (p: string): void => {
    const m = memoryFieldMeta(p)
    if (m) fields.push(m)
  }
  // 范式选择器：document（文档型）/ vector（向量化）
  pushIf('memory.storageMode')
  if (memoryIsDocument.value) {
    // 文档型：format + storePath
    pushIf('memory.documentStore.format')
    pushIf('memory.documentStore.storePath')
  } else {
    // 向量化：引擎选择器 -> 引擎连接参数（有参引擎）或 storePath（file 引擎）
    pushIf('memory.vectorStore.engine')
    if (memoryVectorParamFields.value.length > 0) {
      fields.push(...memoryVectorParamFields.value)
    } else {
      pushIf('memory.vectorStore.storePath')
    }
  }
  pushIf('memory.maxExtractLength')
  return fields
})

// ===== 记忆 tab：嵌入模型选择器（memory.embeddingModel，provider + model 组合，选择即写入草稿） =====

/** 记忆配置已保存基准的 embeddingModel 签名（provider|model，未选择/不完整为 null），用于切换弹框判定 */
const memorySavedEmbeddingSignature = ref<string | null>(null)

/** 草稿 embeddingModel → 签名（provider/model 任一缺失视为未选择） */
function embeddingSignature(sel: { provider?: string; model?: string } | null | undefined): string | null {
  if (!sel || !sel.provider || !sel.model) return null
  return `${sel.provider}|${sel.model}`
}

/** 记忆草稿嵌入模型 provider 受控值（provider 已选即可显示，不要求 model 完整） */
const memoryDraftEmbeddingProvider = computed(() => settingsConfigStore.settings.memory?.embeddingModel?.provider ?? null)

/** 记忆草稿嵌入模型 model 受控值 */
const memoryDraftEmbeddingModel = computed(() => settingsConfigStore.settings.memory?.embeddingModel?.model ?? null)

/** 嵌入模型 provider 下拉选项（从 embeddingModels.providers keys 派生） */
const memoryEmbeddingProviderOptions = computed(() =>
  embeddingProviderList.value.map((p) => ({ label: p.key, value: p.key }))
)

/** 嵌入模型 model 下拉选项（根据草稿选中的 provider 动态派生） */
const memoryEmbeddingModelOptions = computed(() => {
  const providerKey = memoryDraftEmbeddingProvider.value
  if (!providerKey) return []
  const provider = embeddingConfig.value?.providers[providerKey]
  if (!provider) return []
  return Object.entries(provider.models ?? {}).map(([mk, m]) => ({
    label: `${mk}（${m.displayName}）`,
    value: mk
  }))
})

/** 切换嵌入模型 provider：写入草稿并重置 model（受控选择器 @update:value） */
function onMemoryEmbeddingProviderChange(providerKey: string | null): void {
  const mem = settingsConfigStore.settings.memory
  if (!mem) return
  mem.embeddingModel = providerKey ? { provider: providerKey, model: '' } : null
}

/** 切换嵌入模型 model：写入草稿（受控选择器 @update:value） */
function onMemoryEmbeddingModelChange(modelKey: string | null): void {
  const mem = settingsConfigStore.settings.memory
  const sel = mem?.embeddingModel
  if (!mem || !sel?.provider) return
  mem.embeddingModel = { provider: sel.provider, model: modelKey ?? '' }
}

/** 记忆草稿开关受控值（memory.enabled） */
const memoryEnabledDraft = computed(() => settingsConfigStore.settings.memory?.enabled === true)

/**
 * 记忆开关切换（组合区块 NSwitch）：向量化范式开启时强制先选嵌入模型（provider + model 缺一不可），
 * 未选完整则提示并阻止开启；文档型范式零 embedding 依赖，不校验；关闭无约束。写入草稿随保存提交。
 */
function onMemoryEnabledChange(value: boolean): void {
  if (value && !memoryIsDocument.value && embeddingSignature(settingsConfigStore.settings.memory?.embeddingModel) == null) {
    message.warning('开启记忆前必须先选择嵌入模型（Provider + 模型）')
    return
  }
  onMemoryChange('memory.enabled', value)
}

/** 记忆草稿自动重新向量化开关受控值（memory.autoRevectorizeOnModelChange，缺省视为开启） */
const memoryAutoRevectorizeDraft = computed(
  () => settingsConfigStore.settings.memory?.autoRevectorizeOnModelChange !== false
)

/** 自动重新向量化开关切换：写入草稿随保存提交（关闭时模型切换将保留旧向量，不重新向量化） */
function onMemoryAutoRevectorizeChange(value: boolean): void {
  onMemoryChange('memory.autoRevectorizeOnModelChange', value)
}

/** 保存记忆配置：检测嵌入模型选择变化，变化时弹框确认（按自动重新向量化开关提示不同行为）后再提交 */
async function handleSaveMemory(): Promise<void> {
  if (memorySaving.value) return
  // 兜底校验：向量化范式开启但嵌入模型未选完整时禁止提交（后端同样校验并拒绝）；文档型范式无此约束
  if (
    memoryEnabledDraft.value &&
    !memoryIsDocument.value &&
    embeddingSignature(settingsConfigStore.settings.memory?.embeddingModel) == null
  ) {
    message.error('记忆开关已开启但未选择嵌入模型，请先选择嵌入模型再保存')
    return
  }
  // 嵌入模型仅向量化范式消费；document 模式不拦截
  const draftSignature = embeddingSignature(settingsConfigStore.settings.memory?.embeddingModel)
  const embeddingChanged = !memoryIsDocument.value && memorySavedEmbeddingSignature.value !== draftSignature
  if (embeddingChanged) {
    const confirmContent = memoryAutoRevectorizeDraft.value
      ? '检测到嵌入模型选择发生变化：切换后将使用最新嵌入模型对现有记忆内容进行全量重新向量化，' +
        '此过程可能较慢；若新模型向量维度不同，旧向量将失效。确定继续切换吗？'
      : '检测到嵌入模型选择发生变化：当前「自动重新向量化」已关闭，切换后将保留现有记忆的旧向量，' +
        '仅新写入的记忆使用新模型向量化（新旧向量可能混合，检索质量可能下降）。确定继续切换吗？'
    dialog.warning({
      title: '切换嵌入模型',
      content: confirmContent,
      positiveText: '确认切换',
      negativeText: '取消',
      onPositiveClick: () => {
        void doSaveMemory()
      }
    })
    return
  }
  await doSaveMemory()
}

/** 实际执行记忆配置保存（弹框确认通过或未发生模型切换时调用）；成功刷新基准快照 */
async function doSaveMemory(): Promise<void> {
  memorySaving.value = true
  try {
    const ok = await settingsConfigStore.saveMemory()
    if (ok) {
      const cfg = settingsConfigStore.settings.memory
      memorySnapshot.value = cfg == null ? null : JSON.stringify(cfg)
      memorySavedEmbeddingSignature.value = embeddingSignature(cfg?.embeddingModel)
      message.success('记忆配置已保存')
    } else {
      message.error(settingsConfigStore.error ?? '记忆配置保存失败')
    }
  } finally {
    memorySaving.value = false
  }
}

/** markdown 记忆导入/导出进行中标记（导入导出按钮禁用 + 避免重复点击） */
const memoryTransferring = ref(false)

/** 从 markdown 文档存储导入记忆到当前向量库（仅 vector 范式下按钮可用；document 范式后端返回 422 业务错误） */
async function onImportMarkdown(): Promise<void> {
  if (memoryTransferring.value) return
  memoryTransferring.value = true
  try {
    const res = await importMemoriesFromMarkdown()
    message.success(`已从 markdown 导入 ${res.imported} 条记忆（跳过 ${res.skipped} 条）`)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '从 markdown 导入记忆失败')
  } finally {
    memoryTransferring.value = false
  }
}

/** 把当前向量库记忆导出为 markdown 文档（仅 vector 范式下按钮可用） */
async function onExportMarkdown(): Promise<void> {
  if (memoryTransferring.value) return
  memoryTransferring.value = true
  try {
    const res = await exportMemoriesToMarkdown()
    message.success(`已导出 ${res.exported} 条记忆到 markdown 文档`)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '导出到 markdown 失败')
  } finally {
    memoryTransferring.value = false
  }
}

/**
 * 切换到某 tab 时按需加载资源（避免一次性拉取所有数据）。
 *
 * ponytail: 已加载过的资源不再重复加载（用户可点击刷新按钮主动重载）。
 */
watch(activeTab, async (newTab) => {
  switch (newTab) {
    case 'agents':
      // agents tab 仅展示 Agent 列表（agentStore），无 ConfigSection 业务配置，不需要拉 agents 段
      if (agentStore.agents.length === 0) await agentStore.fetchAgents(true, activeWorkspaceId.value)
      break
    case 'skills':
      if (skillStore.skills.length === 0) await skillStore.fetchSkills(activeWorkspaceId.value)
      break
    case 'tools':
      if (toolDetails.value.length === 0) await handleRefreshTools()
      // ConfigSection(group="tools") 依赖 tools 段 metadata，按段懒加载
      await settingsConfigStore.fetchSegment('tools')
      break
    case 'web':
      // 网络搜索/抓取 tab 仅含 ConfigSection(group="web")，按段懒加载 web 段
      await settingsConfigStore.fetchSegment('web')
      break
    case 'rules':
      if (ruleStore.rules.length === 0) await ruleStore.fetchRules(activeWorkspaceId.value)
      break
    case 'yuemo-md':
      if (yuemoMdStore.files.length === 0) await yuemoMdStore.fetchYuemoMd(activeWorkspaceId.value)
      break
    case 'chatModels':
      // chatModels tab 同时拉扁平列表(InputBar 用)和 model 段配置(分组展示/编辑用)
      if (modelStore.models.length === 0) await modelStore.fetchModels()
      await settingsConfigStore.fetchSegment('model')
      break
    case 'mcp':
      // McpPanel 自身有 onMounted 拉数据；ConfigSection(group="mcp") 依赖 mcp 段 metadata
      await settingsConfigStore.fetchSegment('mcp')
      break
    case 'memory':
      // 记忆 tab：顶部「记忆配置」折叠面板依赖 memory 段 metadata，按段懒加载；记录基准快照供保存按钮 dirty 判定
      await settingsConfigStore.fetchSegment('memory')
      initMemorySnapshot()
      break
    case 'backend':
      // 网关 tab 含 trustedWorkspaces 列表（按段懒加载 workspaces 段）+ 飞书连接器（独立 lark 段懒加载）
      await settingsConfigStore.fetchSegment('workspaces')
      await loadLarkConfig()
      break
    case 'advanced':
      // 高级 tab 仅含 ConfigSection(group="chat")，按段懒加载 chat 段
      await settingsConfigStore.fetchSegment('chat')
      break
    case 'compaction':
      // 压缩 tab 仅含 ConfigSection(group="chat", includeSubGroup="compaction")，按段懒加载 chat 段
      await settingsConfigStore.fetchSegment('chat')
      break
    case 'ttsModels':
      // TTS tab 强类型编辑 tts 段四字段，按段懒加载
      await settingsConfigStore.fetchSegment('tts')
      // 拉取 provider 环境自检结果（edge-tts 等是否支持），供 provider 卡片 / 测试播放区展示原因与引导
      await loadTtsProviderStatus()
      break
    case 'asrModels':
      // ASR tab 强类型编辑 asr 段三字段，按段懒加载
      await settingsConfigStore.fetchSegment('asr')
      break
    case 'embeddingModels':
      // Embedding tab 强类型编辑 embedding 段 providers（模型选择在记忆配置中完成），按段懒加载
      await settingsConfigStore.fetchSegment('embedding')
      break
    case 'appearance':
      // 外观 tab 已在 onMounted 预加载 appearance 段，此处无需重复
      // 运行期对账：用户可能在应用运行期间手动删除 ~/.yuemoagent/backgrounds 下的背景文件，
      // 进入外观 tab 时重新核验磁盘并清理残留路径，避免设置页显示空白的自定义背景框
      void backgroundStore.reconcileWithDisk()
      break
  }
})

onMounted(() => {
  // 启动时预加载 appearance 段（默认 tab + AppLayout 启动检查需要 theme）
  // 其他段按 tab 切换懒加载，减少首屏请求量
  settingsConfigStore.fetchSegment('appearance')
  // 外观是默认 tab，挂载即触发一次运行期对账（切换回来由 activeTab watch 处理），
  // 清理运行期间被外部删除的自定义背景残留路径
  void backgroundStore.reconcileWithDisk()

  // 拉取沙箱可用性状态（Docker 不可用时后端自动启动并轮询，失败标记 error 态，静默降级不影响页面）
  sandboxStatusLoading.value = true
  sandboxStatusError.value = false
  refreshSandboxStatus()
})

onUnmounted(() => {
  handleStopRecord()
  stopSandboxPolling()
})

/**
 * 当前激活 workspace 变化时清空 agents/skills/rules/yuemo-md 列表，让用户切回对应 tab 时重新拉取新 workspace 数据。
 *
 * ponytail: 仅清空与 workspaceId 强相关的 4 个 store；tools 后端不区分 workspace（仅内置），无需重置。
 */
watch(activeWorkspaceId, () => {
  agentStore.agents = []
  skillStore.skills = []
  ruleStore.rules = []
  yuemoMdStore.files = []
})
</script>

<template>
  <div class="settings-layout">
    <!-- 左侧 tabs 面板（260px，沿用原 Sidebar 背景色） -->
    <aside class="settings-tabs">
      <div class="tabs-list">
        <!-- 辉光条：绝对定位，随 activeIndex 滑动 -->
        <div
          class="tab-glow"
          :style="{ top: `${TAB_TOP_OFFSET + activeIndex * TAB_ITEM_HEIGHT}px` }"
        />
        <button
          v-for="tab in tabs"
          :key="tab.key"
          type="button"
          :class="['tab-item', { active: tab.key === activeTab }]"
          @click="activeTab = tab.key"
        >
          <NIcon :component="tab.icon" :size="16" class="tab-icon" />
          <span class="tab-label">{{ tab.label }}</span>
        </button>
      </div>

      <!-- 底部脚注：版本号 + 后端地址 + 沙箱状态 -->
      <div class="tabs-footer">
        <div class="footer-divider" />
        <p class="footer-text">{{ APP_VERSION }}</p>
        <p class="footer-text">{{ backendHost }}</p>
        <!-- 沙箱可用性状态：获取失败→灰/未知；enabled=false→灰/未启用；enabled+available→绿/可用；enabled+不可用→橙/原因 -->
        <div v-if="!sandboxStatusLoading" class="footer-sandbox-status">
          <NIcon
            :component="
              sandboxStatusError
                ? HelpCircleOutline
                : sandboxStatus?.enabled
                  ? sandboxStatus.available
                    ? CheckmarkCircleOutline
                    : sandboxStatus.starting
                      ? SyncOutline
                      : AlertCircleOutline
                  : HelpCircleOutline
            "
            :size="14"
            :class="
              sandboxStatusError
                ? 'sandbox-off'
                : sandboxStatus?.enabled
                  ? sandboxStatus.available
                    ? 'sandbox-ok'
                    : 'sandbox-warn'
                  : 'sandbox-off'
            "
          />
          <span class="footer-sandbox-text">
            {{
              sandboxStatusError
                ? '沙箱状态未知'
                : sandboxStatus?.enabled
                  ? sandboxStatus.available
                    ? '沙箱可用'
                    : sandboxStatus.starting
                      ? '正在启动 Docker...'
                      : sandboxStatus.installed === false
                        ? '未安装 Docker'
                        : `沙箱不可用: ${sandboxStatus.message || '未知原因'}`
                  : '沙箱未启用'
            }}
          </span>
        </div>
      </div>
    </aside>

    <!-- 右侧内容区（#171717，沿用原中间卡片背景色） -->
    <main class="settings-content">
      <Transition name="fade" mode="out-in">
        <section :key="activeTab" class="content-section">
          <h1 class="content-title">{{ activeTabMeta.label }}</h1>
          <p class="content-desc">{{ activeTabMeta.desc }}</p>
          <div class="content-divider" />

          <!-- ============ 当前激活 workspace 指示器（仅资源类 tab 显示，只读目录） ============ -->
          <div v-if="showWorkspaceIndicator" class="workspace-indicator">
            <div class="workspace-indicator-label">
              <NIcon :size="14"><FolderOpenOutline /></NIcon>
              <span>当前 workspace</span>
            </div>
            <span class="workspace-indicator-path" :title="activeWorkspaceCwd">
              {{ activeWorkspaceCwd || '未选择 workspace' }}
            </span>
          </div>

          <!-- ============ 外观 ============ -->
          <NForm v-if="activeTab === 'appearance'" label-placement="left" :label-width="140">
            <NFormItem label="主题">
              <NSelect
                :value="settings.theme"
                :options="themeOptions"
                style="width: 200px"
                @update:value="handleThemeChange"
              />
            </NFormItem>
            <NFormItem label=" ">
              <div class="text-secondary text-sm">
                system 跟随系统设置，light/dark 强制浅色/深色
              </div>
            </NFormItem>

            <!-- 面板透明度（全局滑杆，实时联动聊天区/侧边栏/设置页面板） -->
            <NFormItem label="面板透明度">
              <NSlider
                v-model:value="backgroundStore.config.opacity"
                :min="OPACITY_MIN"
                :max="OPACITY_MAX"
                :step="0.05"
                :tooltip="false"
                style="max-width: 420px"
                @update:value="backgroundStore.setOpacity"
              />
              <div class="text-tertiary text-sm mt-2">
                调节聊天区/侧边栏/设置页面板的不透明度，值越低窗口背景图越明显
              </div>
            </NFormItem>

            <!-- 窗口背景图（纯前端 UI 偏好，存 localStorage） -->
            <NFormItem label="背景图片">
              <div class="bg-picker">
                <div v-if="backgroundStore.config.kind !== 'none'" class="bg-preview">
                  <img
                    :src="
                      backgroundStore.config.kind === 'custom'
                        ? backgroundStore.activeFullDataUrl
                        : PRESET_BACKGROUNDS.find((p) => p.id === backgroundStore.config.presetId)?.url
                    "
                    alt="当前背景预览"
                  />
                </div>
                <div class="bg-presets">
                  <button
                    v-for="preset in PRESET_BACKGROUNDS"
                    :key="preset.id"
                    class="bg-thumb"
                    :class="{ active: backgroundStore.config.kind === 'preset' && backgroundStore.config.presetId === preset.id }"
                    :title="preset.name"
                    @click="backgroundStore.usePreset(preset.id)"
                  >
                    <img :src="preset.url" :alt="preset.name" />
                  </button>
                  <!-- 自定义背景预览框列表：上传一张陈列一张；点击切换启用/关闭，右上角 × 删除该张 -->
                  <button
                    v-for="path in backgroundStore.customPaths"
                    :key="path"
                    class="bg-thumb bg-custom"
                    :class="{ active: backgroundStore.config.kind === 'custom' && backgroundStore.config.customPath === path }"
                    :title="backgroundStore.config.kind === 'custom' && backgroundStore.config.customPath === path ? '关闭自定义背景' : '切换为自定义背景'"
                    @click="
                      backgroundStore.config.kind === 'custom' && backgroundStore.config.customPath === path
                        ? backgroundStore.useNone()
                        : backgroundStore.useCustom(path)
                    "
                  >
                    <img :src="backgroundStore.customThumbs[path] ?? ''" alt="自定义背景" />
                    <span
                      class="bg-thumb-del"
                      title="删除该自定义背景"
                      @click.stop="handleDeleteCustom(path)"
                    >
                      ×
                    </span>
                  </button>
                  <button
                    class="bg-thumb bg-upload"
                    :class="{ active: backgroundStore.config.kind === 'custom' }"
                    title="选择本地图片"
                    @click="backgroundFileInput?.click()"
                  >
                    <span>+</span>
                  </button>
                  <input
                    ref="backgroundFileInput"
                    type="file"
                    accept="image/*"
                    style="display: none"
                    @change="handleUploadBackground"
                  />
                </div>
                <div class="bg-actions">
                  <NButton
                    size="small"
                    quaternary
                    :disabled="backgroundStore.config.kind === 'none'"
                    @click="backgroundStore.useNone()"
                  >
                    恢复纯色
                  </NButton>
                  <span class="text-tertiary text-sm">内置预设或本地图片，卡片将轻微透出背景</span>
                </div>
              </div>
            </NFormItem>
          </NForm>

          <!-- ============ 网关（本地连接 + 服务端连接器） ============ -->
          <div v-else-if="activeTab === 'backend'" class="gateway-wrap">
            <!-- 分区一：本地连接 -->
            <section class="gateway-section">
              <div class="gateway-section-title">
                <NText strong>本地连接</NText>
                <NText depth="3" class="gateway-section-sub">后端服务地址与请求参数</NText>
              </div>
              <NForm label-placement="left" :label-width="100">
                <NFormItem label="后端地址">
                  <NInput
                    v-model:value="settings.backendUrl"
                    placeholder="http://127.0.0.1:8080"
                  />
                </NFormItem>
                <NFormItem label=" ">
                  <NSpace>
                    <NButton type="primary" @click="handleSave">保存</NButton>
                    <NButton
                      :loading="settings.testing"
                      @click="handleTest"
                    >
                      测试连接
                    </NButton>
                  </NSpace>
                </NFormItem>
                <NFormItem v-if="settings.testResult" label="测试结果">
                  <div class="test-result" :class="{ success: settings.testResult.includes('成功'), error: settings.testResult.includes('失败') }">
                    <NIcon>
                      <CheckmarkCircleOutline v-if="settings.testResult.includes('成功')" />
                      <CloseCircleOutline v-else />
                    </NIcon>
                    {{ settings.testResult }}
                  </div>
                </NFormItem>
                <NFormItem label="请求超时">
                  <NSpace align="center">
                    <NInputNumber
                      v-model:value="settings.requestTimeoutMs"
                      :min="MIN_REQUEST_TIMEOUT_MS"
                      :max="MAX_REQUEST_TIMEOUT_MS"
                      :step="5000"
                      style="width: 160px"
                    >
                      <template #suffix>ms</template>
                    </NInputNumber>
                    <NButton @click="handleSaveTimeout">保存</NButton>
                  </NSpace>
                </NFormItem>
                <NFormItem label=" ">
                  <div class="text-secondary text-sm">
                    后端响应超过此时间将中断请求并报错。范围 {{ MIN_REQUEST_TIMEOUT_MS }}-{{ MAX_REQUEST_TIMEOUT_MS }}ms。
                  </div>
                </NFormItem>
              </NForm>
              <div class="trusted-section">
                <h3 class="config-section-title">
                  工作区
                  <NText depth="3" style="font-size: 12px; font-weight: normal; margin-left: 8px;">
                    共 {{ workspaceOptions.length }} 个
                  </NText>
                </h3>
                <NEmpty v-if="workspaceOptions.length === 0" description="暂无工作区，点击左上角项目选择器创建" />
                <NList v-else bordered>
                  <NListItem v-for="ws in workspaceOptions" :key="ws.id">
                    <div class="list-item-content">
                      <div class="list-item-main">
                        <span class="list-item-title text-ellipsis" :title="ws.cwd">{{ ws.name }}</span>
                        <span class="list-item-desc text-ellipsis" :title="ws.cwd">{{ ws.cwd }}</span>
                      </div>
                      <NButton size="tiny" type="error" ghost @click="handleDeleteWorkspace(ws)">
                        删除
                      </NButton>
                    </div>
                  </NListItem>
                </NList>
              </div>
            </section>

            <!-- 分区二：服务端连接器 -->
            <section class="gateway-section">
              <div class="gateway-section-title">
                <NText strong>服务端连接器</NText>
                <NText depth="3" class="gateway-section-sub">第三方工具接入（如飞书，复用本地后端的能力）</NText>
              </div>

              <!-- 飞书连接器卡片 -->
              <div class="connector-card" :loading="larkLoading">
                <div class="connector-head" @click="toggleLarkExpand">
                  <div class="connector-brand">飞</div>
                  <div class="connector-info">
                    <div class="connector-name">飞书</div>
                    <div class="connector-desc">
                      {{ larkStatusText }}
                    </div>
                  </div>
                  <div class="connector-actions" @click.stop>
                    <NSwitch
                      :value="larkForm.enabled"
                      :loading="larkSaving"
                      size="small"
                      @update:value="handleLarkToggle"
                    />
                    <NButton quaternary size="small" @click="toggleLarkExpand">
                      {{ larkExpanded ? '收起' : '配置' }}
                    </NButton>
                  </div>
                </div>
                <div v-if="larkExpanded" class="connector-body">
                  <NAlert type="info" :bordered="false" class="tts-support-alert" style="margin-bottom: 12px">
                    <div>当前版本仅支持私聊：与机器人私聊直接对话即可使用（无需 @ 机器人）；群聊场景将在后续版本支持。</div>
                  </NAlert>
                  <NForm label-placement="left" :label-width="110" size="small">
                    <NFormItem label="App ID">
                      <NInput v-model:value="larkForm.appId" placeholder="cli_xxx" />
                    </NFormItem>
                    <NFormItem label="App Secret">
                      <NInput
                        v-model:value="larkForm.appSecret"
                        type="password"
                        show-password-on="click"
                        placeholder="应用密钥"
                      />
                    </NFormItem>
                    <NFormItem label="节流间隔">
                      <NInputNumber
                        v-model:value="larkForm.patchThrottleMillis"
                        :min="50"
                        :step="50"
                        style="width: 160px"
                      >
                        <template #suffix>ms</template>
                      </NInputNumber>
                    </NFormItem>
                    <NFormItem label="私聊目录">
                      <PathInput
                        v-model="larkForm.defaultPrivateChatDirectory"
                        allow-clear
                        placeholder="留空表示未指定，点击「浏览」选择目录"
                      />
                    </NFormItem>
                    <NFormItem label="允许用户">
                      <NInput v-model:value="larkUsersText" placeholder="逗号分隔的 open_id，留空表示不限制" />
                    </NFormItem>
                    <NFormItem label="允许会话">
                      <NInput v-model:value="larkChatsText" placeholder="逗号分隔的 chat_id，留空表示不限制" />
                    </NFormItem>
                    <NFormItem label=" ">
                      <NButton type="primary" :loading="larkSaving" @click="handleLarkSave">
                        保存配置并热生效
                      </NButton>
                    </NFormItem>
                  </NForm>
                </div>
              </div>
            </section>
          </div>

          <!-- ============ Agents（按来源分组） ============ -->
          <div v-else-if="activeTab === 'agents'" class="resource-tab">
            <div class="section-header">
              <h2 class="section-title">
                Agents
                <span class="section-count">{{ agentStore.agents.length }}</span>
              </h2>
              <NSpace :size="8">
                <NButton size="small" :loading="reloading" @click="handleReloadAgents">
                  <template #icon><NIcon><SyncOutline /></NIcon></template>
                  重载
                </NButton>
                <NButton size="small" :loading="agentTemplateLoading" @click="handleViewAgentTemplate">
                  <template #icon><NIcon><DocumentTextOutline /></NIcon></template>
                  查看模板
                </NButton>
              </NSpace>
            </div>
            <NEmpty v-if="!agentStore.loading && agentStore.agents.length === 0" description="暂无已注册 Agent" />
            <div v-else class="scope-groups">
              <div v-for="[scope, agents] in agentGroups" :key="scope" class="scope-group">
                <div class="scope-group-header">
                  <span class="scope-tag" :class="`scope-tag-${scope}`">{{ SCOPE_LABEL[scope] }}</span>
                  <span class="scope-group-count">{{ agents.length }}</span>
                </div>
                <NList bordered>
                  <NListItem v-for="agent in agents" :key="agent.name">
                    <div class="list-item-content">
                      <div class="list-item-main">
                        <div class="list-item-title-row">
                          <span class="list-item-title text-ellipsis" :title="agent.name">{{ agent.name }}</span>
                          <NTag v-if="agent.hidden" size="small" type="warning" :bordered="false">隐藏</NTag>
                        </div>
                        <span class="list-item-desc" :title="agent.description">{{ truncateDesc(agent.description) }}</span>
                      </div>
                      <NSpace>
                        <NTag v-if="agent.modelName" size="small" :bordered="false" type="info">{{ agent.modelName }}</NTag>
                        <NTag size="small" :bordered="false">{{ agent.tools.length }} tools</NTag>
                        <NSwitch :value="true" @update:value="handleScopeSwitchChange" />
                      </NSpace>
                    </div>
                  </NListItem>
                </NList>
              </div>
            </div>
          </div>

          <!-- ============ Skills（按来源分组） ============ -->
          <div v-else-if="activeTab === 'skills'" class="resource-tab">
            <div class="section-header">
              <h2 class="section-title">
                Skills
                <span class="section-count">{{ skillStore.skills.length }}</span>
              </h2>
              <NSpace :size="8">
                <NButton size="small" :loading="reloading" @click="handleReloadSkills">
                  <template #icon><NIcon><SyncOutline /></NIcon></template>
                  重载
                </NButton>
              </NSpace>
            </div>
            <NEmpty v-if="!skillStore.loading && skillStore.skills.length === 0" description="暂无已注册 Skill" />
            <div v-else class="scope-groups">
              <div v-for="[scope, skills] in skillGroups" :key="scope" class="scope-group">
                <div class="scope-group-header">
                  <span class="scope-tag" :class="`scope-tag-${scope}`">{{ SCOPE_LABEL[scope] }}</span>
                  <span class="scope-group-count">{{ skills.length }}</span>
                </div>
                <NList bordered>
                  <NListItem v-for="skill in skills" :key="skill.name">
                    <div class="list-item-content">
                      <div class="list-item-main">
                        <div class="list-item-title-row">
                          <span class="list-item-title text-ellipsis" :title="skill.name">{{ skill.name }}</span>
                        </div>
                        <span class="list-item-desc" :title="skill.description">{{ truncateDesc(skill.description) }}</span>
                      </div>
                      <NSpace>
                        <NTag v-if="skill.argumentNames.length" size="small" :bordered="false">
                          {{ skill.argumentNames.length }} 参数
                        </NTag>
                        <NTag v-if="skill.allowedTools.length" size="small" :bordered="false" type="info">
                          {{ skill.allowedTools.length }} 工具
                        </NTag>
                        <NSwitch :value="true" @update:value="handleScopeSwitchChange" />
                      </NSpace>
                    </div>
                  </NListItem>
                </NList>
              </div>
            </div>
          </div>

          <!-- ============ Tools（按来源分组，仅内置） ============ -->
          <div v-else-if="activeTab === 'tools'" class="resource-tab">
            <!-- 工具业务配置折叠面板：置于顶部（同记忆 tab 的「记忆配置」交互），默认收缩只留标题行，
                 点击箭头展开即可看到配置，避免配置沉底被忽略 -->
            <NCollapse :default-expanded-names="[]" arrow-placement="right">
              <NCollapseItem name="toolsConfig" title="工具配置">
                <ConfigSection group="tools" title="工具业务配置" />
              </NCollapseItem>
            </NCollapse>

            <div class="section-header">
              <h2 class="section-title">
                Tools
                <span class="section-count">{{ toolDetails.length }}</span>
              </h2>
              <NSpace :size="8">
                <NButton size="small" :loading="reloading" @click="handleReloadTools">
                  <template #icon><NIcon><SyncOutline /></NIcon></template>
                  重载
                </NButton>
              </NSpace>
            </div>
            <NEmpty v-if="!toolsLoading && toolDetails.length === 0" description="暂无已注册 Tool" />
            <div v-else class="scope-groups">
              <div v-for="[scope, tools] in toolGroups" :key="scope" class="scope-group">
                <div class="scope-group-header">
                  <span class="scope-tag" :class="`scope-tag-${scope}`">{{ SCOPE_LABEL[scope] }}</span>
                  <span class="scope-group-count">{{ tools.length }}</span>
                </div>
                <NList bordered>
                  <NListItem v-for="tool in tools" :key="tool.name">
                    <div class="list-item-content">
                      <div class="list-item-main">
                        <span class="list-item-title text-ellipsis" :title="tool.name">{{ tool.name }}</span>
                        <span class="list-item-desc" :title="tool.description">{{ truncateDesc(tool.description) }}</span>
                      </div>
                      <NSwitch :value="true" @update:value="handleScopeSwitchChange" />
                    </div>
                  </NListItem>
                </NList>
              </div>
            </div>
          </div>

          <!-- ============ Web（WebSearch / WebFetch，独立 tab） ============ -->
          <div v-else-if="activeTab === 'web'" class="resource-tab">
            <div class="section-description">
              配置 WebSearch 与 WebFetch 工具的 Provider、超时与抓取参数。默认值来自 yml，settings.json 中可覆盖。
              不同 Provider 使用各自专属参数面板，避免参数冗余；切换 Provider 后仅展示其相关配置。
            </div>
            <div class="content-divider" />
            <WebSettingsPanel />
          </div>

          <!-- ============ ChatModels（按 provider 分组） ============ -->
          <div v-else-if="activeTab === 'chatModels'" class="resource-tab">
            <div class="section-header">
              <h2 class="section-title">
                Providers
                <span class="section-count">{{ totalModelCount }}</span>
              </h2>
              <NSpace :size="8">
                <NButton size="small" type="primary" @click="addProviderDialogShow = true">
                  <template #icon><NIcon><AddOutline /></NIcon></template>
                  添加 Provider
                </NButton>
                <NButton size="small" :loading="reloading" @click="handleReloadModels">
                  <template #icon><NIcon><SyncOutline /></NIcon></template>
                  重载
                </NButton>
              </NSpace>
            </div>
            <NEmpty v-if="!modelStore.loading && providerGroups.length === 0" description="暂无已配置 Provider，点击「添加 Provider」按钮开始配置" />
            <div v-else class="provider-groups">
              <div v-for="provider in providerGroups" :key="provider.key" class="provider-card">
                <div class="provider-card-header">
                  <span class="provider-key">{{ provider.key }}</span>
                  <NTag size="small" :bordered="false">{{ provider.apiFormat }}</NTag>
                  <NTag v-if="isDefaultChatProvider(provider.key)" size="small" type="success" :bordered="false">默认 Provider</NTag>
                  <span class="tts-provider-base-url text-ellipsis" :title="provider.baseUrl ?? '使用 provider 默认端点'">
                    {{ provider.baseUrl || '默认端点' }}
                  </span>
                  <NSpace :size="8">
                    <NButton size="tiny" type="primary" ghost @click="openAddChatModel(provider.key)">
                      <template #icon><NIcon><AddOutline /></NIcon></template>
                      添加模型
                    </NButton>
                    <NButton size="tiny" @click="openEditProviderDialog(provider)">编辑</NButton>
                    <NButton size="tiny" type="error" ghost @click="handleDeleteProvider(provider.key)">删除</NButton>
                  </NSpace>
                </div>

                <!-- Provider 摘要：apiKey 简要展示（与 ASR/TTS 对齐） -->
                <div class="tts-provider-summary">
                  <span class="tts-summary-item">
                    <span class="tts-summary-label">API Key:</span>
                    <span class="tts-summary-value">{{ provider.apiKey ? '已配置' : '未配置' }}</span>
                  </span>
                </div>

                <NList bordered>
                  <NListItem v-for="model in provider.models" :key="model.model">
                    <div class="list-item-content">
                      <div class="list-item-main">
                        <div class="list-item-title-row">
                          <span class="list-item-title text-ellipsis" :title="model.displayName">{{ model.displayName }}</span>
                          <NTag v-if="isDefaultModel(provider.key, model.model)" size="small" type="success" :bordered="false">默认</NTag>
                        </div>
                        <span class="list-item-desc text-ellipsis" :title="`${model.model} · temp: ${model.temperature ?? '默认'}`">
                          {{ model.model }} · temp: {{ model.temperature ?? '默认' }}
                        </span>
                      </div>
                      <NSpace>
                        <NButton
                          v-if="!isDefaultModel(provider.key, model.model)"
                          size="tiny"
                          type="info"
                          ghost
                          @click="handleSetDefaultChatModel(provider.key, model.model)"
                        >设为默认</NButton>
                        <NButton size="tiny" @click="openEditModelDialog(provider.key, model)">编辑</NButton>
                        <NButton size="tiny" type="error" ghost @click="handleDeleteModel(provider.key, model.model)">删除</NButton>
                      </NSpace>
                    </div>
                  </NListItem>
                </NList>
              </div>
            </div>
            <!-- 弹窗组件：添加 Provider / 添加模型 / 编辑 Provider / 编辑模型 -->
            <AddProviderDialog v-model:show="addProviderDialogShow" @saved="onDialogSaved" />
            <AddModelDialog
              v-model:show="addModelDialogShow"
              :preset-provider-key="addModelProviderKey"
              @saved="onDialogSaved"
            />
            <EditProviderDialog v-model:show="editProviderDialogShow" :target="editProviderTarget" @saved="onDialogSaved" />
            <EditModelDialog v-model:show="editModelDialogShow" :target="editModelTarget" @saved="onDialogSaved" />
          </div>

          <!-- ============ MCP（Model Context Protocol） ============ -->
          <div v-else-if="activeTab === 'mcp'" class="resource-tab">
            <McpPanel />

            <!-- MCP 全局参数（enabled/defaultTimeoutMs/defaultInitTimeoutMs/oauth.callbackPort 共 4 项，由后端 metadata group=mcp 路由） -->
            <div class="content-divider" />
            <ConfigSection group="mcp" title="MCP 全局参数" />
            <p class="memory-config-note mcp-config-note">
              说明：enabled 开关立即生效；defaultTimeoutMs / defaultInitTimeoutMs 修改仅对<strong>新的连接</strong>生效，
              已建立的 MCP 连接继续使用连接建立时的旧超时，需重新连接（或重启后端）后生效。
            </p>
          </div>

          <!-- ============ 压缩（chat.compaction 段子组：自动压缩/微压缩/裁剪/会话保留 共 18 项） ============ -->
          <div v-else-if="activeTab === 'compaction'" class="resource-tab">
            <div class="section-description">
              配置上下文压缩与微压缩（Layer 1 规则裁剪 / Layer 2 LLM 摘要 / Layer 3 强制全量）及工具输出裁剪参数。
              默认值来自 yml，settings.json 中可覆盖。
            </div>
            <div class="content-divider" />
            <ConfigSection
              group="chat"
              include-sub-group="compaction"
              title="压缩与微压缩配置"
              :dependents="{
                'chat.compaction.pruneEnabled': [
                  'chat.compaction.microcompactKeepRecent',
                  'chat.compaction.microcompactToolWhitelist',
                  'chat.compaction.microcompactTokenThreshold',
                  'chat.compaction.pruneProtectTokens',
                  'chat.compaction.pruneMinimumTokens',
                  'chat.compaction.perTurnBudgetChars',
                  'chat.compaction.budgetPreviewChars'
                ]
              }"
            />
            <div class="content-divider" />
            <div class="section-description">
              会话保留（两阶段 retention）：不活跃会话先按「自动归档」天数归档（仅改状态、数据保留、可手动恢复），
              再按「物理删除」天数彻底清除数据（含已归档会话）。两者设为 0 分别表示永不自动归档 / 永不删除，
              建议「物理删除」≥「自动归档」。
            </div>
            <div class="content-divider" />
            <ConfigSection group="chat" include-sub-group="sessionRetention" title="会话保留配置" />
          </div>

          <!-- ============ 高级（chat 段：ask/llmHttp/debug 等，压缩/会话保留已独立到「压缩」tab） ============ -->
          <div v-else-if="activeTab === 'advanced'" class="resource-tab">
            <ConfigSection
              group="chat"
              :exclude-sub-group="['compaction', 'sessionRetention']"
              title="聊天业务配置"
              :confirm-before-patch="{
                'chat.permissionMode': {
                  bypass_permissions: '将新会话默认权限模式设为「完全访问」后，所有新建会话将跳过权限提示（危险）。确定切换吗？'
                }
              }"
              :disabled-dependents="{
                'chat.debug.llmHttpEnabled': [
                  'chat.debug.llmHttpRequestEnabled',
                  'chat.debug.llmHttpResponseEnabled'
                ]
              }"
            />
          </div>

          <!-- ============ Storage（对象存储后端配置：MinIO/OSS 等） ============ -->
          <div v-else-if="activeTab === 'storage'" class="resource-tab">
            <StoragePanel />
          </div>

          <!-- ============ TTS（tts 段：defaultModel/bufferSizeChars/triggerPolicy/providers） ============ -->
          <div v-else-if="activeTab === 'ttsModels'" class="resource-tab">
            <div v-if="ttsConfig" class="tts-section">
              <!-- 基础配置折叠面板：defaultModel / bufferSizeChars / triggerPolicy（TTS 开关已 per-session 化，无全局启用开关）。
                   置于顶部并默认收缩，只留标题行，点击箭头展开——同工具 tab 的「工具配置」交互，避免占用垂直空间 -->
              <NCollapse :default-expanded-names="[]" arrow-placement="right">
                <NCollapseItem name="ttsConfig" title="TTS 基础配置">
                  <NForm label-placement="left" :label-width="140">
                    <NFormItem label="播报模式">
                      <NSelect
                        :value="ttsConfig.triggerPolicy ?? 'STREAMING'"
                        :options="[
                          { label: '流式分段（边说边播）', value: 'STREAMING' },
                          { label: '全量收齐后播（完整播报）', value: 'FULL_TEXT' }
                        ]"
                        style="width: 280px"
                        @update:value="(v: string) => (ttsConfig!.triggerPolicy = v)"
                      />
                    </NFormItem>
                    <NFormItem label=" ">
                      <div class="text-secondary text-sm">
                        流式分段：收到一部分就截取一部分播报（首音延迟低）；全量收齐后播：累积到最终一起播报（语句完整无停顿）
                      </div>
                    </NFormItem>
                    <NFormItem label="切句缓冲大小">
                      <NInputNumber
                        :value="ttsConfig.bufferSizeChars"
                        :min="10"
                        :max="500"
                        :step="10"
                        placeholder="默认 50"
                        style="width: 200px"
                        @update:value="(v: number | null) => (ttsConfig!.bufferSizeChars = v)"
                      >
                        <template #suffix>字符</template>
                      </NInputNumber>
                    </NFormItem>
                    <NFormItem label=" ">
                      <div class="text-secondary text-sm">
                        流式切句的缓冲区大小，超此长度强制切分合成（默认 50 字符）
                      </div>
                    </NFormItem>
                    <NFormItem label="并发合成上限">
                      <NInputNumber
                        :value="ttsConfig.maxConcurrentSynthesis"
                        :min="1"
                        :max="500"
                        :step="10"
                        placeholder="默认 100"
                        style="width: 200px"
                        @update:value="(v: number | null) => (ttsConfig!.maxConcurrentSynthesis = v)"
                      />
                    </NFormItem>
                    <NFormItem label=" ">
                      <div class="text-secondary text-sm">
                        同一时刻最多同时进行的 TTS 合成数，多会话场景限制并发避免资源突发（默认 100）
                      </div>
                    </NFormItem>
                  </NForm>
                </NCollapseItem>
              </NCollapse>

              <!-- Provider 列表（卡片 + 嵌套模型列表，对齐 Models tab 风格） -->
              <div class="section-header">
                <h2 class="section-title">
                  Providers
                  <span class="section-count">{{ ttsProviderList.length }}</span>
                </h2>
                <NSpace :size="8">
                  <NButton size="small" type="primary" @click="handleAddTtsProvider">
                    <template #icon><NIcon><AddOutline /></NIcon></template>
                    添加 Provider
                  </NButton>
                  <NButton size="small" :loading="reloading" @click="handleReloadTts">
                    <template #icon><NIcon><SyncOutline /></NIcon></template>
                    重载
                  </NButton>
                </NSpace>
              </div>

              <NEmpty v-if="ttsProviderList.length === 0" description="暂无 TTS provider，点击「添加 Provider」开始配置" />
              <div v-else class="provider-groups">
                <div v-for="item in ttsProviderList" :key="item.key" class="provider-card">
                  <!-- Provider 卡片头部 -->
                  <div class="provider-card-header">
                    <span class="provider-key">{{ item.key }}</span>
                    <NTag size="small" :bordered="false">{{ TTS_TYPE_LABEL[item.provider.type] ?? item.provider.type }}</NTag>
                    <NTag v-if="ttsConfig.defaultModel?.provider === item.key" size="small" type="success" :bordered="false">默认 Provider</NTag>
                    <span class="tts-provider-base-url text-ellipsis" :title="item.provider.baseUrl ?? '使用 provider 默认端点'">
                      {{ item.provider.baseUrl || '默认端点' }}
                    </span>
                    <NSpace :size="8">
                      <a
                        v-if="getTtsProviderSchema(item.provider.type)?.quotaUrl"
                        :href="getTtsProviderSchema(item.provider.type)!.quotaUrl"
                        target="_blank"
                        rel="noopener noreferrer"
                        class="quota-link"
                      >查看额度</a>
                      <NButton size="tiny" type="primary" ghost @click="handleAddTtsModel(item.key)">
                        <template #icon><NIcon><AddOutline /></NIcon></template>
                        添加模型
                      </NButton>
                      <NButton size="tiny" @click="openEditTtsProviderDialog(item.key, item.provider)">编辑</NButton>
                      <NButton size="tiny" type="error" ghost @click="handleDeleteTtsProvider(item.key)">删除</NButton>
                    </NSpace>
                  </div>

                  <!-- Provider 摘要：apiKey/extra 简要展示 -->
                  <div class="tts-provider-summary">
                    <span class="tts-summary-item">
                      <span class="tts-summary-label">API Key:</span>
                      <span class="tts-summary-value">{{ item.provider.apiKey ? '已配置' : '未配置' }}</span>
                    </span>
                    <span v-if="item.provider.extra && Object.keys(item.provider.extra).length > 0" class="tts-summary-item">
                      <span class="tts-summary-label">扩展参数:</span>
                      <span class="tts-summary-value tts-summary-extra" :title="JSON.stringify(item.provider.extra)">
                        {{ Object.keys(item.provider.extra).join(', ') }}
                      </span>
                    </span>
                  </div>

                  <!-- Provider 环境自检提示：不支持时展示原因 + 安装引导 -->
                  <NAlert
                    v-if="ttsSupportOf(item.key) && !ttsSupportOf(item.key)!.supported"
                    type="warning"
                    :bordered="false"
                    class="tts-support-alert"
                  >
                    <div class="tts-support-reason">{{ ttsSupportOf(item.key)!.reason }}</div>
                    <div class="tts-support-guidance">{{ ttsSupportOf(item.key)!.guidance }}</div>
                  </NAlert>

                  <!-- 模型列表（对齐 Models tab 的 NList 风格，保留模型参数展示） -->
                  <NEmpty v-if="item.models.length === 0" size="small" description="暂无模型，点击「添加模型」开始配置" />
                  <NList v-else bordered>
                    <NListItem v-for="m in item.models" :key="m.key">
                      <div class="list-item-content">
                        <div class="list-item-main">
                          <div class="list-item-title-row">
                            <span class="list-item-title text-ellipsis" :title="m.model.displayName">{{ m.model.displayName }}</span>
                            <NTag v-if="ttsConfig.defaultModel?.provider === item.key && ttsConfig.defaultModel?.model === m.key" size="small" type="success" :bordered="false">默认</NTag>
                          </div>
                          <span class="list-item-desc text-ellipsis" :title="ttsModelParamsDesc(m)">{{ ttsModelParamsDesc(m) }}</span>
                        </div>
                        <NSpace>
                          <NButton
                            v-if="!(ttsConfig.defaultModel?.provider === item.key && ttsConfig.defaultModel?.model === m.key)"
                            size="tiny"
                            type="info"
                            ghost
                            @click="handleSetDefaultTtsModel(item.key, m.key)"
                          >设为默认</NButton>
                          <NButton size="tiny" @click="openEditTtsModelDialog(item.key, m.key, m.model)">编辑</NButton>
                          <NButton size="tiny" type="error" ghost @click="handleDeleteTtsModel(item.key, m.key)">删除</NButton>
                        </NSpace>
                      </div>
                    </NListItem>
                  </NList>
                </div>
              </div>

              <!-- 弹窗组件：添加 / 编辑 TTS Provider 与 Model（弹窗内自行 saveTts 持久化） -->
              <AddTtsProviderDialog v-model:show="addTtsProviderDialogShow" />
              <EditTtsProviderDialog
                v-model:show="editTtsProviderDialogShow"
                :target="editTtsProviderTarget"
              />
              <AddTtsModelDialog
                v-model:show="addTtsModelDialogShow"
                :provider-key="addTtsModelProviderKey"
              />
              <EditTtsModelDialog
                v-model:show="editTtsModelDialogShow"
                :target="editTtsModelTarget"
              />

              <!-- ============ 测试播放区块（验证 DashScopeTtsProvider + 前端音频播放器） ============ -->
              <div class="content-divider" />
              <div class="tts-test-section">
                <h3 class="config-section-title">
                  <NIcon :size="16"><VolumeHighOutline /></NIcon>
                  <span style="margin-left: 6px;">测试播放</span>
                </h3>
                <p class="tts-test-desc">
                  调后端 POST /api/config/tts/test 真实合成 mp3 → 前端 useTtsAudioPlayer 解码播放。
                  可同时验证：①DashScopeTtsProvider 配置/API Key/网络 ②前端播放器能否解码 mp3。
                </p>
                <NForm label-placement="left" :label-width="100" size="small">
                  <NFormItem label="测试文本">
                    <NInput
                      v-model:value="ttsTestText"
                      type="textarea"
                      :autosize="{ minRows: 2, maxRows: 4 }"
                      placeholder="输入要合成的文本"
                    />
                  </NFormItem>
                  <NFormItem label="Provider">
                    <NSelect
                      v-model:value="ttsTestProvider"
                      :options="ttsTestProviderOptions"
                      :render-label="renderSelectLabel"
                      style="width: 280px"
                      placeholder="请选择 Provider"
                    />
                  </NFormItem>
                  <NFormItem label="模型">
                    <NSelect
                      v-model:value="ttsTestModel"
                      :options="ttsTestModelOptions"
                      :render-label="renderSelectLabel"
                      style="width: 280px"
                      placeholder="请选择模型"
                    />
                  </NFormItem>
                  <NFormItem label=" ">
                    <NSpace>
                      <NButton
                        type="primary"
                        :loading="ttsTesting"
                        :disabled="!ttsTestText.trim()"
                        @click="handleTestTts"
                      >
                        <template #icon><NIcon><VolumeHighOutline /></NIcon></template>
                        {{ ttsTesting ? '合成中...' : '测试播放' }}
                      </NButton>
                      <NButton
                        :disabled="!ttsPlayer.playing.value"
                        @click="handleStopTtsTest"
                      >
                        停止
                      </NButton>
                    </NSpace>
                  </NFormItem>
                  <NFormItem v-if="ttsPlayer.playing.value" label="播放状态">
                    <span class="tts-test-playing">▶ 正在播放...</span>
                  </NFormItem>
                  <NFormItem v-if="ttsTestError" label="错误">
                    <div class="tts-test-error">{{ ttsTestError }}</div>
                  </NFormItem>
                </NForm>
              </div>
            </div>
          </div>

          <!-- ============ ASR（asr 段：defaultModel/providers） ============ -->
          <div v-else-if="activeTab === 'asrModels'" class="resource-tab">
            <div v-if="asrConfig" class="asr-section">
              <!-- Provider 列表（卡片 + 嵌套模型列表，对齐 TTS 风格） -->
              <div class="section-header">
                <h2 class="section-title">
                  Providers
                  <span class="section-count">{{ asrProviderList.length }}</span>
                </h2>
                <NSpace :size="8">
                  <NButton size="small" type="primary" @click="handleAddAsrProvider">
                    <template #icon><NIcon><AddOutline /></NIcon></template>
                    添加 Provider
                  </NButton>
                  <NButton size="small" :loading="reloading" @click="handleReloadAsr">
                    <template #icon><NIcon><SyncOutline /></NIcon></template>
                    重载
                  </NButton>
                </NSpace>
              </div>

              <NEmpty v-if="asrProviderList.length === 0" description="暂无 ASR provider，点击「添加 Provider」开始配置" />
              <div v-else class="provider-groups">
                <div v-for="item in asrProviderList" :key="item.key" class="provider-card">
                  <!-- Provider 卡片头部 -->
                  <div class="provider-card-header">
                    <span class="provider-key">{{ item.key }}</span>
                    <NTag size="small" :bordered="false">{{ ASR_TYPE_LABEL[item.provider.type] ?? item.provider.type }}</NTag>
                    <NTag v-if="asrConfig.defaultModel?.provider === item.key" size="small" type="success" :bordered="false">默认 Provider</NTag>
                    <span class="tts-provider-base-url text-ellipsis" :title="item.provider.baseUrl ?? '使用 provider 默认端点'">
                      {{ item.provider.baseUrl || '默认端点' }}
                    </span>
                    <NSpace :size="8">
                      <a
                        v-if="getAsrProviderSchema(item.provider.type)?.quotaUrl"
                        :href="getAsrProviderSchema(item.provider.type)!.quotaUrl"
                        target="_blank"
                        rel="noopener noreferrer"
                        class="quota-link"
                      >查看额度</a>
                      <NButton size="tiny" type="primary" ghost @click="handleAddAsrModel(item.key)">
                        <template #icon><NIcon><AddOutline /></NIcon></template>
                        添加模型
                      </NButton>
                      <NButton size="tiny" @click="openEditAsrProviderDialog(item.key, item.provider)">编辑</NButton>
                      <NButton size="tiny" type="error" ghost @click="handleDeleteAsrProvider(item.key)">删除</NButton>
                    </NSpace>
                  </div>

                  <!-- Provider 摘要：apiKey 简要展示 -->
                  <div class="tts-provider-summary">
                    <span class="tts-summary-item">
                      <span class="tts-summary-label">API Key:</span>
                      <span class="tts-summary-value">{{ item.provider.apiKey ? '已配置' : '未配置' }}</span>
                    </span>
                  </div>

                  <!-- 模型列表（对齐 Models tab 的 NList 风格，保留模型参数展示） -->
                  <NEmpty v-if="item.models.length === 0" size="small" description="暂无模型，点击「添加模型」开始配置" />
                  <NList v-else bordered>
                    <NListItem v-for="m in item.models" :key="m.key">
                      <div class="list-item-content">
                        <div class="list-item-main">
                          <div class="list-item-title-row">
                            <span class="list-item-title text-ellipsis" :title="m.model.displayName">{{ m.model.displayName }}</span>
                            <NTag v-if="asrConfig.defaultModel?.provider === item.key && asrConfig.defaultModel?.model === m.key" size="small" type="success" :bordered="false">默认</NTag>
                          </div>
                          <span class="list-item-desc text-ellipsis" :title="asrModelParamsDesc(m)">{{ asrModelParamsDesc(m) }}</span>
                        </div>
                        <NSpace>
                          <NButton
                            v-if="!(asrConfig.defaultModel?.provider === item.key && asrConfig.defaultModel?.model === m.key)"
                            size="tiny"
                            type="info"
                            ghost
                            @click="handleSetDefaultAsrModel(item.key, m.key)"
                          >设为默认</NButton>
                          <NButton size="tiny" @click="openEditAsrModelDialog(item.key, m.key, m.model)">编辑</NButton>
                          <NButton size="tiny" type="error" ghost @click="handleDeleteAsrModel(item.key, m.key)">删除</NButton>
                        </NSpace>
                      </div>
                    </NListItem>
                  </NList>
                </div>
              </div>

              <!-- 弹窗组件：添加 / 编辑 ASR Provider 与 Model（弹窗内自行 saveAsr 持久化） -->
              <AddAsrProviderDialog v-model:show="addAsrProviderDialogShow" />
              <EditAsrProviderDialog
                v-model:show="editAsrProviderDialogShow"
                :target="editAsrProviderTarget"
              />
              <AddAsrModelDialog
                v-model:show="addAsrModelDialogShow"
                :provider-key="addAsrModelProviderKey"
              />
              <EditAsrModelDialog
                v-model:show="editAsrModelDialogShow"
                :target="editAsrModelTarget"
              />

              <!-- ============ 测试转录区块（麦克风录音 → 上传 → 转写） ============ -->
              <div class="content-divider" />
              <div class="tts-test-section">
                <h3 class="config-section-title">
                  <NIcon :size="16"><MicOutline /></NIcon>
                  <span style="margin-left: 6px;">测试转录</span>
                </h3>
                <p class="tts-test-desc">
                  点击「开始录音」对麦克风说话，停止后自动上传转写。录音上限 {{ ASR_TEST_MAX_SECONDS }} 秒。
                  可验证：①AsrProvider 配置/API Key/网络 ②ASR 转录结果是否有效。
                </p>
                <NForm label-placement="left" :label-width="100" size="small">
                  <NFormItem label="Provider">
                    <NSelect
                      v-model:value="asrTestProvider"
                      :options="asrTestProviderOptions"
                      :render-label="renderSelectLabel"
                      style="width: 280px"
                      placeholder="请选择 Provider"
                    />
                  </NFormItem>
                  <NFormItem label="模型">
                    <NSelect
                      v-model:value="asrTestModel"
                      :options="asrTestModelOptions"
                      :render-label="renderSelectLabel"
                      style="width: 280px"
                      placeholder="请选择模型"
                      clearable
                    />
                  </NFormItem>
                  <NFormItem label=" ">
                    <NSpace align="center">
                      <NButton
                        :type="asrRecording ? 'error' : 'primary'"
                        :class="{ 'asr-record-btn-recording': asrRecording }"
                        :loading="asrTesting"
                        :disabled="asrTesting"
                        @click="asrRecording ? handleStopRecord() : handleStartRecord()"
                      >
                        <template #icon><NIcon><MicOutline /></NIcon></template>
                        {{ asrTesting ? '转录中...' : (asrRecording ? `停止录音 (${asrRecordSeconds}s)` : '开始录音') }}
                      </NButton>
                      <span v-if="asrRecording" class="asr-record-timer">{{ asrRecordSeconds }}s / {{ ASR_TEST_MAX_SECONDS }}s</span>
                    </NSpace>
                  </NFormItem>
                  <NFormItem v-if="asrTestResult" label="转录结果">
                    <div class="asr-test-result">{{ asrTestResult }}</div>
                  </NFormItem>
                  <NFormItem v-if="asrTestError" label="错误">
                    <div class="tts-test-error">{{ asrTestError }}</div>
                  </NFormItem>
                </NForm>
              </div>
            </div>
          </div>

          <!-- ============ Embedding（embedding 段：providers，模型选择在记忆配置中完成） ============ -->
          <div v-else-if="activeTab === 'embeddingModels'" class="resource-tab">
            <div v-if="embeddingConfig" class="embedding-section">
              <!-- 顶部说明：无 yml 默认，纯用户配置，选择在记忆 tab 完成，向量索引随模型维度变更重建 -->
              <div class="section-description">
                文本向量化配置（记忆语义召回使用）。无出厂默认值，需自行添加 Provider 与模型；
                记忆使用的嵌入模型在「记忆」tab 的记忆配置中选择（切换将全量重新向量化并二次确认）。
                修改模型维度后向量索引会自动重建（旧数据可能失效，请谨慎变更维度）。
              </div>
              <div class="content-divider" />

              <!-- Provider 列表（卡片 + 嵌套模型列表，对齐 ASR 风格） -->
              <div class="section-header">
                <h2 class="section-title">
                  Providers
                  <span class="section-count">{{ embeddingProviderList.length }}</span>
                </h2>
                <NSpace :size="8">
                  <NButton size="small" type="primary" @click="handleAddEmbeddingProvider">
                    <template #icon><NIcon><AddOutline /></NIcon></template>
                    添加 Provider
                  </NButton>
                  <NButton size="small" :loading="reloading" @click="handleReloadEmbedding">
                    <template #icon><NIcon><SyncOutline /></NIcon></template>
                    重载
                  </NButton>
                </NSpace>
              </div>

              <NEmpty v-if="embeddingProviderList.length === 0" description="暂无 Embedding provider，点击「添加 Provider」开始配置" />
              <div v-else class="provider-groups">
                <div v-for="item in embeddingProviderList" :key="item.key" class="provider-card">
                  <!-- Provider 卡片头部 -->
                  <div class="provider-card-header">
                    <span class="provider-key">{{ item.key }}</span>
                    <NTag size="small" :bordered="false">{{ EMBEDDING_TYPE_LABEL[item.provider.type] ?? item.provider.type }}</NTag>
                    <NTag v-if="isSelectedEmbeddingModel(item.key)" size="small" type="success" :bordered="false">使用中</NTag>
                    <span class="tts-provider-base-url text-ellipsis" :title="item.provider.baseUrl ?? '使用 provider 默认端点'">
                      {{ item.provider.baseUrl || '默认端点' }}
                    </span>
                    <NSpace :size="8">
                      <a
                        v-if="getEmbeddingProviderSchema(item.provider.type)?.quotaUrl"
                        :href="getEmbeddingProviderSchema(item.provider.type)!.quotaUrl"
                        target="_blank"
                        rel="noopener noreferrer"
                        class="quota-link"
                      >查看额度</a>
                      <NButton size="tiny" type="primary" ghost @click="handleAddEmbeddingModel(item.key)">
                        <template #icon><NIcon><AddOutline /></NIcon></template>
                        添加模型
                      </NButton>
                      <NButton size="tiny" @click="openEditEmbeddingProviderDialog(item.key, item.provider)">编辑</NButton>
                      <NButton size="tiny" type="error" ghost @click="handleDeleteEmbeddingProvider(item.key)">删除</NButton>
                    </NSpace>
                  </div>

                  <!-- Provider 摘要：apiKey 简要展示 -->
                  <div class="tts-provider-summary">
                    <span class="tts-summary-item">
                      <span class="tts-summary-label">API Key:</span>
                      <span class="tts-summary-value">{{ item.provider.apiKey ? '已配置' : '未配置' }}</span>
                    </span>
                  </div>

                  <!-- 模型列表（对齐 Models tab 的 NList 风格，保留模型参数展示） -->
                  <NEmpty v-if="item.models.length === 0" size="small" description="暂无模型，点击「添加模型」开始配置" />
                  <NList v-else bordered>
                    <NListItem v-for="m in item.models" :key="m.key">
                      <div class="list-item-content">
                        <div class="list-item-main">
                          <div class="list-item-title-row">
                            <span class="list-item-title text-ellipsis" :title="m.model.displayName">{{ m.model.displayName }}</span>
                            <NTag v-if="isSelectedEmbeddingModel(item.key, m.key)" size="small" type="success" :bordered="false">使用中</NTag>
                          </div>
                          <span class="list-item-desc text-ellipsis" :title="embeddingModelParamsDesc(m)">{{ embeddingModelParamsDesc(m) }}</span>
                        </div>
                        <NSpace>
                          <NButton size="tiny" @click="openEditEmbeddingModelDialog(item.key, m.key, m.model)">编辑</NButton>
                          <NButton size="tiny" type="error" ghost @click="handleDeleteEmbeddingModel(item.key, m.key)">删除</NButton>
                        </NSpace>
                      </div>
                    </NListItem>
                  </NList>
                </div>
              </div>

              <!-- 弹窗组件：添加 / 编辑 Embedding Provider 与 Model（弹窗内自行 saveEmbedding 持久化） -->
              <AddEmbeddingProviderDialog v-model:show="addEmbeddingProviderDialogShow" />
              <EditEmbeddingProviderDialog
                v-model:show="editEmbeddingProviderDialogShow"
                :target="editEmbeddingProviderTarget"
              />
              <AddEmbeddingModelDialog
                v-model:show="addEmbeddingModelDialogShow"
                :provider-key="addEmbeddingModelProviderKey"
              />
              <EditEmbeddingModelDialog
                v-model:show="editEmbeddingModelDialogShow"
                :target="editEmbeddingModelTarget"
              />

              <!-- ============ 测试向量化区块（调 POST /api/config/embedding/test 验证配置 + 网络） ============ -->
              <div class="content-divider" />
              <div class="tts-test-section">
                <h3 class="config-section-title">
                  <NIcon :size="16"><ShapesOutline /></NIcon>
                  <span style="margin-left: 6px;">测试向量化</span>
                </h3>
                <p class="tts-test-desc">
                  调后端 POST /api/config/embedding/test 对测试文本 embed 一次，返回向量维度、前 10 维分量与耗时。
                  可同时验证：①provider/model 配置、API Key、网络是否正常 ②向量是否正常生成。
                </p>
                <NForm label-placement="left" :label-width="100" size="small">
                  <NFormItem label="测试文本">
                    <NInput
                      v-model:value="embeddingTestText"
                      type="textarea"
                      :autosize="{ minRows: 2, maxRows: 4 }"
                      placeholder="输入要向量化的文本"
                    />
                  </NFormItem>
                  <NFormItem label="Provider">
                    <NSelect
                      v-model:value="embeddingTestProvider"
                      :options="embeddingTestProviderOptions"
                      :render-label="renderSelectLabel"
                      style="width: 280px"
                      placeholder="请选择 Provider"
                    />
                  </NFormItem>
                  <NFormItem label="模型">
                    <NSelect
                      v-model:value="embeddingTestModel"
                      :options="embeddingTestModelOptions"
                      :render-label="renderSelectLabel"
                      style="width: 280px"
                      placeholder="请选择模型"
                    />
                  </NFormItem>
                  <NFormItem label=" ">
                    <NButton
                      type="primary"
                      :loading="embeddingTesting"
                      :disabled="!embeddingTestText.trim()"
                      @click="handleTestEmbedding"
                    >
                      <template #icon><NIcon><ShapesOutline /></NIcon></template>
                      {{ embeddingTesting ? '向量化中...' : '测试向量化' }}
                    </NButton>
                  </NFormItem>
                  <NFormItem v-if="embeddingTestResult" label="结果">
                    <div class="embedding-test-result">
                      <span class="embedding-test-result-item">维度: {{ embeddingTestResult.dimensions }}</span>
                      <span class="embedding-test-result-item">耗时: {{ embeddingTestResult.costMs }}ms</span>
                      <div class="embedding-test-sample">
                        前 10 维: [{{ embeddingTestResult.sample.map((n) => n.toFixed(4)).join(', ') }}]
                      </div>
                    </div>
                  </NFormItem>
                  <NFormItem v-if="embeddingTestError" label="错误">
                    <div class="tts-test-error">{{ embeddingTestError }}</div>
                  </NFormItem>
                </NForm>
              </div>
            </div>
          </div>

          <!-- ============ 快捷键（注册表驱动，统一修改组件） ============ -->
          <div v-else-if="activeTab === 'shortcut'" class="resource-tab">
            <div class="shortcut-toolbar">
              <NButton size="small" @click="resetAllOverrides">恢复全部默认</NButton>
            </div>

            <div v-for="group in shortcutGroups" :key="group.category" class="shortcut-group">
              <div class="shortcut-group-title">{{ group.category }}</div>
              <ShortcutItem v-for="item in group.items" :key="item.commandId" :item="item" />
            </div>

            <div class="content-divider" />

            <div class="shortcut-hint">
              <NIcon :size="14"><KeypadOutline /></NIcon>
              <span>全局快捷键在任意应用下生效；语音对话激活期间将锁定当前会话，无法切换其他会话。标记「固定」的为系统内置行为，不可修改。</span>
            </div>
          </div>

          <!-- ============ Rules（按来源分组） ============ -->
          <div v-else-if="activeTab === 'rules'" class="resource-tab">
            <div class="section-header">
              <h2 class="section-title">
                Rules
                <span class="section-count">{{ ruleStore.rules.length }}</span>
              </h2>
              <NSpace :size="8">
                <NButton size="small" :loading="reloading" @click="handleReloadRules">
                  <template #icon><NIcon><SyncOutline /></NIcon></template>
                  重载
                </NButton>
              </NSpace>
            </div>
            <NEmpty v-if="!ruleStore.loading && ruleStore.rules.length === 0" description="暂无规则文件，可在 ~/.yuemoagent/rules/*.md 创建" />
            <div v-else class="scope-groups">
              <div v-for="[scope, rules] in ruleGroups" :key="scope" class="scope-group">
                <div class="scope-group-header">
                  <span class="scope-tag" :class="`scope-tag-${scope}`">{{ SCOPE_LABEL[scope] }}</span>
                  <span class="scope-group-count">{{ rules.length }}</span>
                </div>
                <div class="rule-list">
                  <div v-for="rule in rules" :key="`${scope}-${rule.name}`" class="rule-item">
                    <div class="rule-item-header">
                      <NIcon :size="16"><DocumentTextOutline /></NIcon>
                      <span class="rule-name text-ellipsis" :title="rule.name">{{ rule.name }}</span>
                      <NSwitch :value="true" @update:value="handleScopeSwitchChange" />
                    </div>
                    <pre class="rule-content">{{ rule.content }}</pre>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <!-- ============ Yuemo.md（按来源分组） ============ -->
          <div v-else-if="activeTab === 'yuemo-md'" class="resource-tab">
            <div class="section-header">
              <h2 class="section-title">
                Yuemo.md
                <span class="section-count">{{ yuemoMdStore.files.length }}</span>
              </h2>
              <NSpace :size="8">
                <NButton size="small" :loading="reloading" @click="handleReloadYuemoMd">
                  <template #icon><NIcon><SyncOutline /></NIcon></template>
                  重载
                </NButton>
              </NSpace>
            </div>
            <NEmpty v-if="!yuemoMdStore.loading && yuemoMdStore.files.length === 0" description="暂无 Yuemo.md 文件，可在 ~/.yuemoagent/Yuemo.md 创建" />
            <div v-else class="scope-groups">
              <div v-for="[scope, files] in yuemoMdGroups" :key="scope" class="scope-group">
                <div class="scope-group-header">
                  <span class="scope-tag" :class="`scope-tag-${scope}`">{{ SCOPE_LABEL[scope] }}</span>
                  <span class="scope-group-count">{{ files.length }}</span>
                </div>
                <div class="rule-list">
                  <div v-for="(file, idx) in files" :key="`${scope}-${idx}`" class="rule-item">
                    <div class="rule-item-header">
                      <NIcon :size="16"><BookOutline /></NIcon>
                      <span class="rule-name text-ellipsis" title="Yuemo.md">Yuemo.md</span>
                      <NSwitch :value="true" @update:value="handleScopeSwitchChange" />
                    </div>
                    <pre class="rule-content">{{ file.content }}</pre>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <!-- ============ 记忆（配置折叠面板 + 记忆列表嵌入） ============ -->
          <div v-else-if="activeTab === 'memory'" class="resource-tab">
            <NCollapse :default-expanded-names="[]" arrow-placement="right">
              <NCollapseItem name="config" title="记忆配置">
                <!-- 保存按钮置于「记忆配置」标题右侧（折叠收起时也可见可点）；@click.stop 阻止触发折叠切换；有未保存改动时脉冲动画提醒 -->
                <template #header-extra>
                  <NButton
                    class="memory-save-btn"
                    :class="{ 'memory-save-btn-dirty': memoryDirty && !memorySaving }"
                    type="primary"
                    size="small"
                    :disabled="!memoryDirty || memorySaving"
                    :loading="memorySaving"
                    @click.stop="handleSaveMemory"
                  >
                    保存记忆配置
                  </NButton>
                </template>
                <!-- 基础设置卡片：记忆开关 + 自动重新向量化 + 嵌入模型（ConfigGroupCard 与下方参数卡片同体系；开启记忆前必须选择嵌入模型，保存时后端探活验证，不可用则配置不生效；文档型范式零 embedding 依赖，隐藏嵌入模型选择器） -->
                <ConfigGroupCard title="基础设置" :count="memoryIsDocument ? 2 : 3">
                  <NForm label-placement="left" :label-width="160" class="config-form">
                    <NFormItem label="记忆开关">
                      <div class="memory-basic-control">
                        <NSwitch :value="memoryEnabledDraft" @update:value="onMemoryEnabledChange" />
                        <NText v-if="!memoryIsDocument" depth="3" class="memory-basic-desc">
                          开启前必须先选择嵌入模型，保存时后端验证可用性
                        </NText>
                        <NText v-else depth="3" class="memory-basic-desc">
                          当前为文档型存储：无需嵌入模型，记忆以 markdown 文档形式存储
                        </NText>
                      </div>
                    </NFormItem>
                    <NFormItem label="自动重新向量化">
                      <NSwitch :value="memoryAutoRevectorizeDraft" @update:value="onMemoryAutoRevectorizeChange" />
                      <NText depth="3" class="memory-basic-desc-block">
                        切换嵌入模型后自动对全部记忆重新向量化（默认开启）；关闭则保留旧向量，仅新写入记忆使用新模型（新旧向量可能混合，检索质量可能下降）
                      </NText>
                    </NFormItem>
                    <NFormItem v-if="!memoryIsDocument">
                      <template #label>
                        嵌入模型<NText type="error" style="margin-left: 2px;">*</NText>
                      </template>
                      <div class="memory-basic-control">
                        <NSelect
                          :value="memoryDraftEmbeddingProvider"
                          :options="memoryEmbeddingProviderOptions"
                          placeholder="选择 Provider"
                          clearable
                          style="width: 180px"
                          @update:value="onMemoryEmbeddingProviderChange"
                        />
                        <NSelect
                          :value="memoryDraftEmbeddingModel"
                          :options="memoryEmbeddingModelOptions"
                          placeholder="选择模型"
                          clearable
                          style="width: 260px"
                          @update:value="onMemoryEmbeddingModelChange"
                        />
                        <NText v-if="memoryEmbeddingProviderOptions.length === 0" depth="3" class="memory-basic-desc">
                          暂无 Embedding Provider，请先在「Embedding」tab 添加。
                        </NText>
                      </div>
                    </NFormItem>
                  </NForm>
                </ConfigGroupCard>
                <!-- 存储与提取：范式选择器置顶（document=文档型 / vector=向量化），vector 下再按 engine 分支显示（file=本地目录 / chroma=连接参数），随记忆开关联动隐藏 -->
                <ConfigGroupCard v-if="memoryEnabledDraft" title="存储与提取" :count="memoryStorageFields.length">
                  <NForm label-placement="left" :label-width="160" class="config-form">
                    <ConfigFieldRenderer
                      v-for="meta in memoryStorageFields"
                      :key="meta.path"
                      :meta="meta"
                      :model-value="getMemoryValue(meta.path)"
                      @update:model-value="onMemoryChange(meta.path, $event)"
                    />
                  </NForm>
                  <!-- 导入导出：仅向量化范式可用（markdown 文档 ↔ 当前生效向量库）；文档型范式为存储本体，提示迁移需切回向量化 -->
                  <NSpace v-if="!memoryIsDocument" style="margin-top: 12px;">
                    <NButton
                      size="small"
                      :disabled="memoryTransferring || memorySaving"
                      :loading="memoryTransferring"
                      @click="onImportMarkdown"
                    >
                      从 markdown 导入
                    </NButton>
                    <NButton
                      size="small"
                      :disabled="memoryTransferring || memorySaving"
                      :loading="memoryTransferring"
                      @click="onExportMarkdown"
                    >
                      导出到 markdown
                    </NButton>
                  </NSpace>
                  <NText v-else depth="3" style="display: block; margin-top: 12px; font-size: 12px;">
                    当前已为文档型存储；如需迁移请切回向量化存储
                  </NText>
                </ConfigGroupCard>
                <ConfigSection
                  group="memory"
                  manual
                  :exclude-paths="['memory.enabled']"
                  :exclude-sub-group="['storage']"
                  @change="onMemoryChange"
                  :dependents="{
                    'memory.enabled': [
                      'memory.lifecycle.archiveScoreBelow',
                      'memory.lifecycle.archiveAfterDays',
                      'memory.lifecycle.purgeDeletedAfterDays',
                      'memory.lifecycle.minImportance'
                    ]
                  }"
                />
              </NCollapseItem>
            </NCollapse>
            <MemoryView />
          </div>
        </section>
      </Transition>
    </main>

    <!-- ============ Agent 定义模板弹窗 ============ -->
    <NModal
      v-model:show="agentTemplateDialogShow"
      :mask-closable="true"
      :close-on-esc="true"
      preset="card"
      style="width: 720px; max-width: 90vw; max-height: 85vh; overflow: auto;"
      :bordered="false"
    >
      <template #header>
        <NSpace align="center" :size="8">
          <NIcon size="18"><DocumentTextOutline /></NIcon>
          <span>Agent 定义模板</span>
        </NSpace>
      </template>
      <template #header-extra>
        <NButton size="small" @click="handleCopyAgentTemplate">
          <template #icon><NIcon><CopyOutline /></NIcon></template>
          复制
        </NButton>
      </template>
      <pre class="rule-content">{{ agentTemplateContent }}</pre>
    </NModal>
  </div>
</template>

<style scoped>
/* === 整体两栏布局 === */
.settings-layout {
  height: 100%;
  display: flex;
  overflow: hidden;
  /* 颜色策略：tab 栏沿用原 Sidebar 背景色（随 --sidebar-bg 在背景图下联动透出），内容区沿用中间卡片背景色 */
  --settings-tab-bg: var(--sidebar-bg);
  --settings-content-bg: var(--card-bg);
}

/* === 背景图片选择器（外观 tab） === */
.bg-picker {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-sm);
  width: 100%;
}
.bg-preview {
  width: 100%;
  max-width: 420px;
  height: 96px;
  border-radius: var(--radius-md);
  overflow: hidden;
  border: 1px solid var(--border-color);
  background-color: var(--bg-card);
}
.bg-preview img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}
.bg-presets {
  display: flex;
  gap: var(--spacing-sm);
  flex-wrap: wrap;
}
.bg-thumb {
  width: 72px;
  height: 48px;
  border-radius: var(--radius-sm);
  overflow: hidden;
  border: 2px solid var(--border-color);
  background: none;
  cursor: pointer;
  padding: 0;
  transition: border-color var(--transition-fast);
}
.bg-thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}
.bg-thumb:hover {
  border-color: var(--border-color-hover);
}
.bg-thumb.active {
  border-color: var(--color-primary);
}
/* 自定义背景预览框：覆盖在缩略图上以便定位右上角删除钮 */
.bg-custom {
  position: relative;
}
.bg-thumb-del {
  position: absolute;
  top: 2px;
  right: 2px;
  width: 16px;
  height: 16px;
  line-height: 14px;
  text-align: center;
  font-size: 12px;
  color: #fff;
  background-color: rgba(0, 0, 0, 0.55);
  border-radius: 50%;
  cursor: pointer;
  z-index: 1;
}
.bg-thumb-del:hover {
  background-color: var(--color-error);
}
.bg-upload {
  display: flex;
  align-items: center;
  justify-content: center;
  background-color: var(--bg-card);
  border-style: dashed;
}
.bg-upload span {
  font-size: 20px;
  color: var(--text-secondary);
  line-height: 1;
}
.bg-actions {
  display: flex;
  align-items: center;
  gap: var(--spacing-md);
}

/* === 左侧 tabs 面板：260px 沿用原 Sidebar 宽度与背景色 === */
.settings-tabs {
  width: 260px;
  flex-shrink: 0;
  background-color: var(--settings-tab-bg);
  display: flex;
  flex-direction: column;
}

.tabs-list {
  position: relative;
  padding: var(--spacing-sm) 0;
  flex: 1;
  overflow-y: auto;
}

/* 辉光条：绝对定位，随 activeIndex 滑动 */
.tab-glow {
  position: absolute;
  left: 0;
  right: 0;
  height: 34px;
  background-color: var(--bg-elevated);
  border-left: 2px solid var(--color-primary);
  box-shadow: var(--shadow-glow);
  transition: top var(--transition-normal);
  pointer-events: none;
  z-index: 0;
}

.tab-item {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  width: 100%;
  height: 34px;
  padding: 0 var(--spacing-md);
  border-radius: var(--radius-sm);
  font-size: var(--font-size-base);
  color: var(--text-secondary);
  font-weight: 400;
  transition: background var(--transition-fast), color var(--transition-fast);
}

.tab-item:hover {
  background-color: var(--bg-hover);
  color: var(--text-primary);
}

.tab-item .tab-icon {
  color: var(--text-tertiary);
  transition: color var(--transition-fast);
}

.tab-item:hover .tab-icon {
  color: var(--text-secondary);
}

.tab-item.active {
  color: var(--text-primary);
  font-weight: 600;
  background-color: transparent;
}

.tab-item.active .tab-icon {
  color: var(--color-primary);
}

/* === 底部脚注 === */
.tabs-footer {
  padding: var(--spacing-md);
  flex-shrink: 0;
}

.footer-divider {
  height: 1px;
  background-color: var(--border-color);
  margin-bottom: var(--spacing-md);
}

.footer-text {
  font-size: var(--font-size-xs);
  color: var(--text-quaternary);
  line-height: 1.4;
  margin: 0;
  word-break: break-all;
}

/* 沙箱状态行：图标 + 文本，超长省略 */
.footer-sandbox-status {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 4px;
  font-size: var(--font-size-xs);
  line-height: 1.4;
}

.footer-sandbox-text {
  flex: 1;
  min-width: 0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.sandbox-ok {
  color: var(--success-color, #18a058);
  flex-shrink: 0;
}

.sandbox-warn {
  color: var(--warning-color, #f0a020);
  flex-shrink: 0;
}

.sandbox-off {
  color: var(--text-tertiary);
  flex-shrink: 0;
}

/* === 右侧内容区：透明时沿用中间卡片背景色（背景图下随 --card-bg 透出） === */
.settings-content {
  flex: 1;
  min-width: 0;
  background-color: var(--settings-content-bg);
  overflow-y: auto;
  padding: var(--spacing-xl) var(--spacing-2xl);
  color: var(--text-primary);
}

.content-section {
  max-width: 960px;
  margin: 0 auto;
}

.content-title {
  font-size: var(--font-size-xl);
  font-weight: 600;
  color: var(--text-primary);
  margin: 0 0 var(--spacing-xs);
  line-height: var(--line-height-tight);
}

.content-desc {
  font-size: var(--font-size-sm);
  color: var(--text-secondary);
  margin: 0;
  line-height: var(--line-height-normal);
}

.content-divider {
  height: 1px;
  background-color: var(--border-color);
  margin: var(--spacing-lg) 0;
}

/* 分区顶部说明文案（Web tab 等用） */
.section-description {
  font-size: var(--font-size-sm);
  color: var(--text-secondary);
  line-height: var(--line-height-normal);
}

/* === 受信任工作区分区（后端连接 tab 底部） === */
.trusted-section {
  margin-top: var(--spacing-lg);
  display: flex;
  flex-direction: column;
  gap: var(--spacing-sm);
}

/* === 记忆 tab：基础设置卡片内行布局（对齐 ConfigFieldRenderer 的控件+说明排列） === */
.memory-basic-control {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.memory-basic-desc {
  font-size: 12px;
  line-height: 1.4;
}

.memory-basic-desc-block {
  display: block;
  width: 100%;
  font-size: 12px;
  line-height: 1.4;
  margin-top: 4px;
}

/* 基础设置卡片表单纵向排列（与 ConfigSection 内 .config-form 一致，其样式为 scoped 无法跨组件复用） */
.config-form {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

/* === 记忆 tab：参数区头部右侧保存按钮（dirty 时脉冲动画提醒未保存改动） === */
.memory-save-btn {
  margin-left: auto;
}

.memory-save-btn-dirty {
  animation: memory-save-pulse 1.5s ease-in-out infinite;
}

@keyframes memory-save-pulse {
  0%,
  100% {
    box-shadow: 0 0 0 0 rgba(64, 194, 133, 0.5);
  }
  50% {
    box-shadow: 0 0 0 7px rgba(64, 194, 133, 0);
  }
}

.memory-config-note {
  margin: 0;
  padding: 8px 12px;
  border-radius: var(--radius-sm);
  background-color: var(--bg-elevated);
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 18px;
}

/* MCP tab：全局参数说明（置于 ConfigSection 下方，加顶部间距） */
.mcp-config-note {
  margin-top: 8px;
}

/* === 配置分区标题（ConfigSection / trusted-section 共用） === */
.config-section-title {
  margin: 0 0 4px 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary);
  display: flex;
  align-items: center;
}

/* === 当前激活 workspace 指示器 === */
.workspace-indicator {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  padding: var(--spacing-sm) var(--spacing-md);
  margin-bottom: var(--spacing-lg);
  background-color: var(--bg-secondary);
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
}

.workspace-indicator-label {
  display: flex;
  align-items: center;
  gap: 4px;
  color: var(--text-secondary);
  font-size: 12px;
  white-space: nowrap;
}

/* 只读目录路径：等宽字体、单行省略，title 悬浮显示完整路径 */
.workspace-indicator-path {
  flex: 1;
  font-family: 'JetBrains Mono', 'Fira Code', monospace;
  font-size: 12px;
  color: var(--text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* === 快捷键 tab：提示行 === */
.shortcut-hint {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
}

.shortcut-toolbar {
  display: flex;
  justify-content: flex-end;
  margin-bottom: var(--spacing-sm);
}

.shortcut-group-title {
  color: var(--text-tertiary);
  font-size: var(--font-size-sm);
  margin: var(--spacing-md) 0 var(--spacing-xs);
}

/* === 测试结果 === */
.test-result {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  font-size: var(--font-size-sm);
}

.test-result.success {
  color: var(--color-success);
}

.test-result.error {
  color: var(--color-error);
}

/* === 网关 tab：本地连接 + 服务端连接器 纵向分区卡片 === */
.gateway-wrap {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-lg);
}

.gateway-section {
  padding: var(--spacing-lg);
  background-color: var(--bg-elevated);
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
}

.gateway-section-title {
  display: flex;
  align-items: baseline;
  gap: var(--spacing-sm);
  font-size: 14px;
  margin: 0 0 var(--spacing-md) 0;
}

.gateway-section-sub {
  font-size: 12px;
}

/* === 连接器卡片（飞书） === */
.connector-card {
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
  background-color: var(--bg-secondary);
  overflow: hidden;
}

.connector-head {
  display: flex;
  align-items: center;
  gap: var(--spacing-md);
  padding: var(--spacing-md);
  cursor: pointer;
  transition: background-color 0.15s ease;
}

.connector-card:not([loading='true']) .connector-head:hover {
  background-color: var(--bg-hover);
}

.connector-brand {
  width: 36px;
  height: 36px;
  border-radius: 10px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 18px;
  font-weight: 700;
  color: #fff;
  background: linear-gradient(135deg, #3370ff 0%, #5a5af0 100%);
}

.connector-info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.connector-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary);
}

.connector-desc {
  font-size: 12px;
  color: var(--text-tertiary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.connector-actions {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  flex-shrink: 0;
}

.connector-body {
  padding: var(--spacing-md);
  border-top: 1px solid var(--border-color);
}

.connector-add {
  width: 100%;
  margin-top: var(--spacing-md);
  border-style: dashed;
  color: var(--text-secondary);
}

/* === 资源 tab 通用 === */
.resource-tab {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--spacing-sm);
}

.section-title {
  font-size: var(--font-size-base);
  font-weight: 600;
  color: var(--text-primary);
  margin: 0;
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
}

.section-count {
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  font-weight: 400;
  background-color: var(--bg-hover);
  padding: 2px 8px;
  border-radius: 10px;
}

.provider-card {
  border: 1px solid var(--border-color);
  border-radius: var(--radius-sm);
  padding: var(--spacing-md);
  background-color: var(--bg-elevated);
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
}

.provider-card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.provider-key {
  font-weight: 600;
  font-size: var(--font-size-sm);
  color: var(--color-primary);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
}

/* === TTS tab 样式 === */
.tts-section {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
}

.tts-hint {
  margin-left: var(--spacing-sm);
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
}

.tts-provider-groups {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
}

.tts-provider-card {
  border: 1px solid var(--border-color);
  border-radius: var(--radius-sm);
  padding: var(--spacing-md);
  background-color: var(--bg-elevated);
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
}

.tts-provider-card-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
}

.tts-provider-base-url {
  flex: 1;
  min-width: 0;
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
}

/* === provider 卡片「查看额度」链接（跳转厂商控制台查看剩余额度） === */
.quota-link {
  font-size: var(--font-size-xs);
  color: var(--color-primary);
  white-space: nowrap;
  cursor: pointer;
}
.quota-link:hover {
  color: var(--color-primary-hover);
  text-decoration: underline;
}

/* === TTS provider 卡片摘要信息行（只读展示关键字段，编辑走弹窗） === */
.tts-provider-summary {
  display: flex;
  flex-wrap: wrap;
  gap: var(--spacing-sm) var(--spacing-md);
  padding-top: var(--spacing-xs);
  border-top: 1px solid var(--border-color);
}

.tts-summary-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--font-size-xs);
}

.tts-summary-label {
  color: var(--text-tertiary);
}

.tts-summary-value {
  color: var(--text-secondary);
}

.tts-summary-extra {
  cursor: help;
  border-bottom: 1px dashed var(--border-color);
}

/* === TTS Provider 环境自检提示（不支持时展示原因 + 引导） === */
.tts-support-alert {
  margin-top: var(--spacing-xs);
}

.tts-support-reason {
  font-weight: 500;
}

.tts-support-guidance {
  margin-top: 2px;
  font-size: var(--font-size-xs);
  opacity: 0.9;
}

/* === TTS 模型列表（嵌套在 provider 卡片内） === */
.tts-model-section {
  margin-top: var(--spacing-sm);
  padding-top: var(--spacing-sm);
  border-top: 1px solid var(--border-color);
}

.tts-model-section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--spacing-xs);
}

.tts-model-section-title {
  font-size: var(--font-size-sm);
  font-weight: 500;
  color: var(--text-secondary);
}

.tts-model-list {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-xs);
}

.tts-model-item {
  display: grid;
  grid-template-columns: minmax(200px, 1fr) auto;
  grid-template-rows: auto auto;
  grid-template-areas:
    "main actions"
    "params params";
  gap: 4px var(--spacing-md);
  padding: var(--spacing-xs) var(--spacing-sm);
  background: var(--bg-color-secondary, rgba(0, 0, 0, 0.02));
  border-radius: 4px;
}

.tts-model-item-main {
  grid-area: main;
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  min-width: 0;
}

.tts-model-key {
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  font-size: var(--font-size-xs);
  color: var(--text-primary);
  font-weight: 500;
}

.tts-model-display-name {
  font-size: var(--font-size-xs);
  color: var(--text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tts-model-item-actions {
  grid-area: actions;
  display: flex;
  gap: 4px;
}

.tts-model-params {
  grid-area: params;
  display: flex;
  flex-wrap: wrap;
  gap: 4px var(--spacing-md);
  font-size: var(--font-size-xs);
}

.tts-model-param {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.tts-model-param-key {
  color: var(--text-tertiary);
}

.tts-model-param-value {
  color: var(--text-secondary);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  max-width: 200px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* === TTS 测试播放区块 === */
.tts-test-section {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-sm);
  padding: var(--spacing-md);
  border: 1px solid var(--border-color);
  border-radius: var(--radius-sm);
  background-color: var(--bg-elevated);
}

.tts-test-desc {
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  margin: 0 0 var(--spacing-sm) 0;
  line-height: var(--line-height-normal);
}

/* NSelect 默认项标签：标签后追加绿色「默认」标签 */
.select-option-with-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.tts-test-playing {
  font-size: var(--font-size-sm);
  color: var(--color-success);
  font-weight: 500;
}

.tts-test-error {
  font-size: var(--font-size-sm);
  color: var(--color-error);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  white-space: pre-wrap;
  word-break: break-word;
}

/* === ASR 测试转录结果区块 === */
.asr-test-result {
  font-size: var(--font-size-sm);
  color: var(--text-primary);
  background-color: var(--bg-component);
  border: 1px solid var(--border-color);
  border-radius: var(--radius-sm);
  padding: var(--spacing-sm) var(--spacing-md);
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 200px;
  overflow-y: auto;
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  line-height: var(--line-height-normal);
  width: 100%;
}

/* 录音中按钮：红色脉冲动画（复用 InputBar 麦克风 mic-pulse 风格，scoped 需自带一份） */
.asr-record-btn-recording {
  animation: asr-record-pulse 1.5s ease-in-out infinite;
}

/* ponytail: keyframe rgba 通道无法从 CSS 变量提取，保持硬编码 error 色值（与 InputBar mic-pulse 一致） */
@keyframes asr-record-pulse {
  0%, 100% {
    box-shadow: 0 0 0 0 rgba(239, 68, 68, 0.5);
  }
  50% {
    box-shadow: 0 0 0 6px rgba(239, 68, 68, 0);
  }
}

/* 录音计时器文字 */
.asr-record-timer {
  font-size: 12px;
  color: var(--color-text-3);
  margin-left: 4px;
}

/* === Embedding 测试向量化结果区块 === */
.embedding-test-result {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--spacing-sm) var(--spacing-md);
  font-size: var(--font-size-sm);
  color: var(--text-primary);
  background-color: var(--bg-component);
  border: 1px solid var(--border-color);
  border-radius: var(--radius-sm);
  padding: var(--spacing-sm) var(--spacing-md);
  width: 100%;
}

.embedding-test-result-item {
  font-weight: 600;
  color: var(--color-primary);
}

.embedding-test-sample {
  flex-basis: 100%;
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  line-height: var(--line-height-normal);
  word-break: break-all;
}

/* === 内容切换淡入淡出动画 === */

/* === scope 分组（按来源层级：内置 / 全局级 / 项目级） === */
.scope-groups {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-lg);
}

.scope-group {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-sm);
}

.scope-group-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  padding: 0 var(--spacing-xs);
}

.scope-tag {
  font-size: var(--font-size-xs);
  font-weight: 600;
  padding: 2px 10px;
  border-radius: 10px;
  border: 1px solid var(--border-color);
  background-color: var(--bg-elevated);
  color: var(--text-secondary);
}

/* 不同 scope 的视觉区分（仅靠边框/字色，不依赖背景色填充） */
.scope-tag-embedded {
  color: var(--color-primary);
  border-color: var(--color-primary);
}

.scope-tag-global {
  color: var(--color-success);
  border-color: var(--color-success);
}

.scope-tag-project {
  color: var(--color-warning);
  border-color: var(--color-warning);
}

.scope-group-count {
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  font-weight: 400;
}

/* === 列表项（沿用原有结构） === */
.list-item-content {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--spacing-md);
  width: 100%;
}

.list-item-main {
  display: flex;
  flex-direction: column;
  min-width: 0;
  flex: 1;
}

.list-item-title-row {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
}

.list-item-title {
  font-weight: 500;
  font-size: var(--font-size-base);
  /* ponytail: flex 行（list-item-title-row）内的 flex 子项默认 min-width 为 min-content，
     配合 nowrap 会导致 text-ellipsis 无法触发截断；置 0 后才能在空间不足时收缩并显示省略号。 */
  min-width: 0;
}

.list-item-desc {
  font-size: var(--font-size-sm);
  color: var(--text-tertiary);
}

/* === Rules / Yuemo.md：单条规则卡片样式 === */
.rule-list {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
}

.rule-item {
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
  background-color: var(--bg-card);
  overflow: hidden;
}

.rule-item-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  padding: var(--spacing-sm) var(--spacing-md);
  border-bottom: 1px solid var(--border-color);
  background-color: var(--bg-hover);
}

.rule-name {
  font-weight: 600;
  font-size: var(--font-size-sm);
  color: var(--text-primary);
  flex: 1;
  min-width: 0;
}

.rule-content {
  margin: 0;
  padding: var(--spacing-md);
  font-family: var(--font-mono, 'Menlo', 'Consolas', monospace);
  font-size: var(--font-size-xs);
  color: var(--text-secondary);
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 480px;
  overflow-y: auto;
  line-height: var(--line-height-normal);
}

/* === 内容切换淡入淡出动画 === */
.fade-enter-active,
.fade-leave-active {
  transition: opacity var(--transition-normal);
}

.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}
</style>
