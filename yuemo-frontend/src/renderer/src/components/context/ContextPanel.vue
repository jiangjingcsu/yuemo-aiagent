<!--
  上下文面板：TRAE Work CN 风格
  - 头部：上下文下拉 + 信息图标 + 压缩按钮
  - 进度条：上下文使用量
  - Tab 切换：文件 / 网站 / 其他
    - 文件 tab：仅当有 Read/Write/Edit 工具使用过的文件时显示
    - 网站 tab：仅当有 WebSearch/WebFetch 工具访问过的 URL 时显示
    - 其他 tab：始终显示（内容后期再做）
  - 文件列表：整个会话中 Read/Write/Edit 工具使用过的文件（去重），点击文件名打开右边栏文件预览 tab
  - 网站列表：从 WebSearch/WebFetch 工具的 structured 输出中提取的 URL（去重），点击用系统浏览器打开
-->
<script setup lang="ts">
import { ref, computed, reactive, watch } from 'vue'
import { NIcon, NPopover, useMessage } from 'naive-ui'
import {
  ChevronDownOutline,
  ChevronForwardOutline,
  InformationCircleOutline,
  DocumentTextOutline,
  GlobeOutline,
  CheckmarkCircleOutline,
  CloseCircleOutline,
  SyncCircleOutline,
  HelpCircleOutline,
  TimeOutline,
  CopyOutline,
  CheckmarkOutline
} from '@vicons/ionicons5'
import { useSessionStore } from '@renderer/stores/session'
import { useFilePreviewStore } from '@renderer/stores/file-preview'
import { useWorkspaceStore } from '@renderer/stores/workspace'
import { isAbsolutePath, resolveLocalPath } from '@renderer/utils/resolveLocalPath'
import { compactSession as apiCompactSession } from '@renderer/api/session'
import { useCopy } from '@renderer/composables/useCopy'
import type { Part, ToolPart } from '@renderer/types/part'
import type {
  StepUsageSnapshot,
  UsageSnapshot,
  UsageTotals,
  TurnUsageSnapshot
} from '@renderer/types/session'

const message = useMessage()
const sessionStore = useSessionStore()
const filePreviewStore = useFilePreviewStore()
const workspaceStore = useWorkspaceStore()

const collapsed = ref(false)

/** 当前激活的 tab，默认 'files'；若文件 tab 隐藏则回落到 'web' / 'tools' / 'other' */
const activeTab = ref<'files' | 'web' | 'tools' | 'other'>('files')

/**
 * 当前上下文快照（从 store 获取，含 token 数/阈值/消息条数/压缩状态）。
 * null 表示尚未收到过 ContextUpdated（会话刚创建或从未发起过 turn）。
 */
const contextSnapshot = computed(() => sessionStore.contextSnapshot)

/**
 * 进度条分段模型：把整个横条当作「最大上下文长度」，
 * 从左到右依次为「已用 token」填充区、「有效窗口」空白区，最右侧为「预留最大输出 token」段。
 *
 * 各段宽度（占整条百分比）：
 * - usedPct：已用 token 占最大上下文的比例（颜色填充）
 * - reservedPct：预留最大输出 token 占最大上下文的比例（最右侧灰段）
 * - thresholdPct：自动压缩阈值在整条上的位置（竖线标记）
 *
 * 快照缺省 maxContextTokens（REST 兜底路径）时，用 tokenThreshold + 预留输出回推最大窗口。
 * 无快照或窗口 <= 0 时返回 null，模板不渲染进度条。
 */
const barModel = computed<{
  maxCtx: number
  reserved: number
  effective: number
  usedPct: number
  reservedPct: number
  thresholdPct: number
  estimated: number
  threshold: number
} | null>(() => {
  const snap = contextSnapshot.value
  if (!snap) return null
  // REST 兜底快照可能没有 maxContextTokens，回退为 threshold + reserved 推导最大窗口
  const reserved = snap.reservedOutputTokens ?? 0
  const maxCtx = snap.maxContextTokens ?? snap.tokenThreshold + reserved
  if (maxCtx <= 0) return null
  const effective = Math.max(0, maxCtx - reserved)
  const usedPct = Math.min(100, (snap.estimatedTokens / maxCtx) * 100)
  const reservedPct = Math.min(100, (reserved / maxCtx) * 100)
  const thresholdPct = Math.min(100, (snap.tokenThreshold / maxCtx) * 100)
  return {
    maxCtx,
    reserved,
    effective,
    usedPct,
    reservedPct,
    thresholdPct,
    estimated: snap.estimatedTokens,
    threshold: snap.tokenThreshold
  }
})

/** 进度百分比文本：已用 token 占最大上下文的百分比（与进度条填充一致） */
const percentText = computed(() => {
  const m = barModel.value
  if (!m) return '0%'
  return `${Math.min(100, Math.round((m.estimated / m.maxCtx) * 100))}%`
})

/** 千分位格式化用于 tooltip 数字展示 */
function formatNum(n: number): string {
  return n.toLocaleString('en-US')
}

/**
 * 上下文详情（从 store 获取，含 systemSections + messages 摘要 + 工具白名单）。
 *
 * 数据来源：sessionStore.refreshContextInfo 拉取（会话切换 / 收到 ContextChangedSignal）。
 * null 表示尚未拉取过或会话为草稿态。
 *
 * 按模块拉取：单个字段可能为 null（表示该模块尚未拉取），由下方 *View computed 兜底为空数组供模板使用。
 */
const contextInfo = computed(() => sessionStore.contextInfo)

/**
 * 上下文详情拉取失败标记（从 store 获取）。
 * true 表示当前 contextInfo 是旧数据，标题旁显示"旧"小标签提示用户。
 */
const contextInfoError = computed(() => sessionStore.contextInfoError)

/**
 * 三模块视图（兜底 null 为空数组，简化模板写法）。
 *
 * 按模块拉取时未请求的字段为 null（如 only拉 messages 时 systemSections 为 null），
 * UI 层兜底为空数组以避免 NPE，count 显示 0、列表不渲染。下次拉取对应模块时替换为真实数据。
 */
const systemSectionsView = computed(() => contextInfo.value?.systemSections ?? [])
const ruleSectionsView = computed(() => contextInfo.value?.ruleSections ?? [])
const messagesView = computed(() => contextInfo.value?.messages ?? [])
const allowedToolsView = computed(() => contextInfo.value?.allowedTools ?? [])
const loadedToolsView = computed(() => contextInfo.value?.loadedTools ?? [])

/**
 * 五分区折叠状态（默认折叠，点击标题切换）。
 *
 * ponytail: 多个独立 ref 而非 reactive 对象——切换 session 时不重置，保留用户折叠偏好。
 * 消息摘要列表可能很长，默认折叠避免占用过多空间。
 */
const sectionsCollapsed = ref(true)
const rulesCollapsed = ref(true)
const messagesCollapsed = ref(true)
const toolsCollapsed = ref(true)
const loadedToolsCollapsed = ref(true)
const usageCollapsed = ref(true)

/** 真实 token 用量快照（REST 基线条 + SSE STEP_ENDED 累加），null 表示尚未拉取 */
const usageSnapshot = computed<UsageSnapshot | null>(() => sessionStore.sessionUsage)

/** 每个 turn 的折叠状态（step 明细下钻），按 turnId 索引 */
const turnUsageCollapsed = reactive<Record<string, boolean>>({})

/** 读取 turn 折叠状态：未记录时默认折叠 */
function isTurnUsageCollapsed(turnId: string): boolean {
  return turnUsageCollapsed[turnId] ?? true
}

/** 切换 turn 折叠状态 */
function toggleTurnUsage(turnId: string): void {
  turnUsageCollapsed[turnId] = !isTurnUsageCollapsed(turnId)
}

/** 用量汇总行（按 turnId 字典序升序 = 从旧到新，符合人类阅读顺序） */
const usageTurns = computed<TurnUsageSnapshot[]>(() => {
  const snap = usageSnapshot.value
  if (!snap) return []
  // turnId 为 "turn_" + OrderedId.ascending()（升序时间戳），字典序升序 = 创建时间顺序 = 从旧到新。
  // 原实现按 finishedAt 降序（最新在前），但该字段在实时路径恒为 null（仅 REST 基线填充），且同值回退到
  // 后端 Map.copyOf 的哈希键序，导致顺序不可靠；改用自带的升序 turnId 排序，稳定且与事件产生顺序一致。
  return Object.values(snap.turns).sort((a, b) => {
    const ta = a.turnId
    const tb = b.turnId
    return ta < tb ? -1 : ta > tb ? 1 : 0
  })
})

/**
 * turn 内 step 按 stepId 字典序升序（事件产生顺序）。
 *
 * stepId 为 "step_" + OrderedId.ascending()（升序时间戳），字典序升序 = 创建时间顺序。
 * 原实现直接遍历 Object.values(turn.steps)，其键序来自后端 snapshot() 的 Map.copyOf
 * （Java 不可变 Map 迭代顺序未定义，实测 step_1..step_8 会变成倒序），导致显示乱序；
 * 这里在渲染前按 stepId 显式排序，保证与事件产生顺序一致。
 */
function turnSteps(turn: TurnUsageSnapshot): StepUsageSnapshot[] {
  return Object.values(turn.steps).sort((a, b) => {
    const sa = a.stepId
    const sb = b.stepId
    return sa < sb ? -1 : sa > sb ? 1 : 0
  })
}

/** 格式化 token 数为千分位 */
function fmt(n: number): string {
  return formatNum(n || 0)
}

/** 格式化成本：null 显示 '—'，否则保留 4 位小数 */
function fmtCost(c: UsageTotals['cost']): string {
  if (!c) return '—'
  const pieces: string[] = []
  if (c.total != null) pieces.push(`¥${c.total.toFixed(4)}`)
  if (c.input != null) pieces.push(`入¥${c.input.toFixed(4)}`)
  if (c.output != null) pieces.push(`出¥${c.output.toFixed(4)}`)
  return pieces.join(' ')
}

/** 当前会话 ID + workspaceId（用于 handleCompaction 的 REST 调用） */
const currentSessionId = computed(() => sessionStore.currentSessionId)
const currentWorkspaceId = computed(() => sessionStore.currentWorkspaceId)

/**
 * 整个会话中 Read/Write/Edit 工具使用过的文件列表（去重）。
 *
 * 数据来源：工具调用入参 `input.file_path`（snake_case，与后端 FileReadInput/FileWriteInput/
 * FileEditInput record 字段名对齐）。input 在 ToolCalled 事件到达时即写入，不依赖 ToolSuccess
 * 的 structured 字段，避免 Jackson 序列化丢失 kind 字段导致路径不可见。
 *
 * 仅显示成功完成的工具调用（state.status === 'completed'），失败/运行中不显示——对齐用户要求
 * 「必须是成功的才显示」。
 *
 * 遍历所有 assistant 消息的 Part 树（含 subagent children）。
 * ponytail: 依赖 streamingTick 触发响应式更新；单次遍历 O(n*parts)，会话级别消息数有限可接受。
 */
const contextFiles = computed<string[]>(() => {
  void sessionStore.streamingTick
  const readFiles = new Set<string>()
  function visit(parts: Part[]): void {
    for (const p of parts) {
      if (p.type === 'tool' && (p.tool === 'Read' || p.tool === 'Write' || p.tool === 'Edit') && p.state.status === 'completed') {
        const fp = p.input?.file_path
        if (typeof fp === 'string' && fp) readFiles.add(fp)
      } else if (p.type === 'subagent') {
        visit(p.children)
      }
    }
  }
  for (const msg of sessionStore.messages) {
    if (msg.type === 'assistant') {
      visit(sessionStore.getParts(msg.id))
    }
  }
  return [...readFiles]
})

/**
 * 整个会话中通过 WebSearch/WebFetch 工具访问过的 URL 列表（去重）。
 *
 * 数据来源：
 * - WebFetch：工具调用入参 `input.url`（与后端 WebFetchInput record 字段名对齐），不依赖
 *   structured.url，避免序列化问题导致链接丢失
 * - WebSearch：仍需 `structured.results[].url`，因为搜索结果 URL 不在入参中（入参只有 query）；
 *   structured.kind === 'websearch' 由后端 ToolStructuredOutput 接口的 @JsonTypeInfo 注入
 *
 * 仅显示成功完成的工具调用（state.status === 'completed'）。
 *
 * 遍历所有 assistant 消息的 Part 树（含 subagent children）。
 */
const contextUrls = computed<string[]>(() => {
  void sessionStore.streamingTick
  const urls = new Set<string>()
  function visit(parts: Part[]): void {
    for (const p of parts) {
      if (p.type === 'tool' && p.state.status === 'completed') {
        // WebFetch: 从入参 input.url 提取（不依赖 structured）
        if (p.tool === 'WebFetch') {
          const url = p.input?.url
          if (typeof url === 'string' && url) urls.add(url)
        }
        // WebSearch: 从 structured.results[].url 提取（结果 URL 不在入参中）
        else if (p.tool === 'WebSearch') {
          const structured = (p.state as { structured: unknown }).structured as Record<string, unknown> | null | undefined
          if (structured?.kind === 'websearch') {
            const results = structured.results
            if (Array.isArray(results)) {
              for (const r of results) {
                const url = (r as Record<string, unknown>)?.url
                if (typeof url === 'string' && url) urls.add(url)
              }
            }
          }
        }
      } else if (p.type === 'subagent') {
        visit(p.children)
      }
    }
  }
  for (const msg of sessionStore.messages) {
    if (msg.type === 'assistant') {
      visit(sessionStore.getParts(msg.id))
    }
  }
  return [...urls]
})

/**
 * 整个会话中所有工具调用列表（按出现顺序，含 subagent 内部）。
 *
 * 与 contextFiles/contextUrls 的差异：
 * - 不去重：每次工具调用都独立展示，按调用顺序排列
 * - 不限工具类型：所有工具都展示（Read/Write/Edit/Grep/Glob/Bash/WebSearch 等）
 * - 数据源：ToolPart，包含完整的入参、输出、状态、时间戳
 *
 * 遍历所有 assistant 消息的 Part 树（含 subagent children）。
 * ponytail: 依赖 streamingTick 触发响应式更新；单次遍历 O(n*parts)，会话级别消息数有限可接受。
 */
const contextTools = computed<ToolPart[]>(() => {
  void sessionStore.streamingTick
  const list: ToolPart[] = []
  function visit(parts: Part[]): void {
    for (const p of parts) {
      if (p.type === 'tool') {
        list.push(p)
      } else if (p.type === 'subagent') {
        visit(p.children)
      }
    }
  }
  for (const msg of sessionStore.messages) {
    if (msg.type === 'assistant') {
      visit(sessionStore.getParts(msg.id))
    }
  }
  return list
})

/** 是否显示文件 tab */
const showFilesTab = computed(() => contextFiles.value.length > 0)
/** 是否显示网站 tab */
const showWebTab = computed(() => contextUrls.value.length > 0)
/** 是否显示工具使用 tab：只要有任意一次工具调用就显示 */
const showToolsTab = computed(() => contextTools.value.length > 0)

/**
 * 实际激活的 tab：activeTab 若对应的 tab 被隐藏则回落。
 * 回落优先级：files → web → tools → other
 */
const effectiveTab = computed<'files' | 'web' | 'tools' | 'other'>(() => {
  if (activeTab.value === 'files' && !showFilesTab.value) {
    return showWebTab.value ? 'web' : showToolsTab.value ? 'tools' : 'other'
  }
  if (activeTab.value === 'web' && !showWebTab.value) {
    return showFilesTab.value ? 'files' : showToolsTab.value ? 'tools' : 'other'
  }
  if (activeTab.value === 'tools' && !showToolsTab.value) {
    return showFilesTab.value ? 'files' : showWebTab.value ? 'web' : 'other'
  }
  return activeTab.value
})

/** 取文件 basename */
function baseName(path: string): string {
  const idx = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'))
  return idx >= 0 ? path.slice(idx + 1) : path
}

/** 取 URL 显示名：去掉协议前缀，截断过长 URL */
function urlDisplayName(url: string): string {
  return url.replace(/^https?:\/\//, '').replace(/\/$/, '')
}

/**
 * 网站列表元信息缓存：每个 URL 对应一份 {title, loading, triedFallback, faviconFailed}。
 * - title: 主进程 fetch 解析 <title> 得到，null 表示未获取到
 * - loading: 是否正在拉取标题
 * - triedFallback: 主 favicon 服务失败后是否已切换到回退服务
 * - faviconFailed: 主+回退服务均失败（失败时回退到 GlobeOutline 图标）
 *
 * ponytail: 用 reactive Map 在 url 维度独立管理状态，避免重渲染整个列表；
 * 标题加载是异步的，加载完成后只更新对应 entry，最小化响应式触发范围。
 */
interface UrlMeta {
  title: string | null
  loading: boolean
  triedFallback: boolean
  faviconFailed: boolean
}

const urlMetaMap = reactive<Record<string, UrlMeta>>({})

/** 从 URL 提取 host，作为 favicon 查询参数 */
function urlHost(url: string): string {
  try {
    return new URL(url).host
  } catch {
    return url
  }
}

/**
 * favicon 主服务 URL：favicon.cccyun.cc（国内最快）。
 *
 * ponytail: cccyun 实测平均 41ms，但部分域名会 403（如 wttr.in/zhihu/tmall），
 * 因此必须搭配 fallbackUrl 函数做 icon.horse 回退。
 */
function faviconUrl(url: string): string {
  return `https://favicon.cccyun.cc/${urlHost(url)}`
}

/**
 * favicon 回退服务 URL：icon.horse（国际服务，国内可访问，实测 100% 成功率，平均 1.3s）。
 * 主服务 403 或网络异常时切换到本服务。
 */
function faviconFallbackUrl(url: string): string {
  return `https://icon.horse/icon/${urlHost(url)}`
}

/** 根据当前 meta 状态选择 <img> 的 src：先主后回退 */
function faviconSrc(url: string): string {
  return urlMetaMap[url]?.triedFallback ? faviconFallbackUrl(url) : faviconUrl(url)
}

/**
 * URL 显示标题：优先用 fetch 到的 title，回退到 urlDisplayName（域名+路径）。
 * 加载中也回退到 urlDisplayName，避免显示空白。
 */
function urlDisplayTitle(url: string): string {
  const meta = urlMetaMap[url]
  if (meta?.title) return meta.title
  return urlDisplayName(url)
}

/**
 * favicon <img> 加载失败时的回退策略（两段式）：
 * 1) 第一次失败：切换到 icon.horse 回退服务（cccyun 国内快但部分域名 403）
 * 2) 第二次失败：彻底放弃 <img>，回退到 GlobeOutline 图标
 */
function onFaviconError(url: string): void {
  const meta = urlMetaMap[url]
  if (!meta) return
  if (meta.triedFallback) {
    meta.faviconFailed = true
  } else {
    meta.triedFallback = true
  }
}

/**
 * 异步拉取 URL 标题：通过 IPC 调主进程 fetch 绕过 CORS。
 * 失败时不报错，仅把 loading 置 false，让 UI 回退到 urlDisplayName。
 */
async function loadUrlTitle(url: string): Promise<void> {
  if (!window.electronAPI?.fetchUrlTitle) {
    if (urlMetaMap[url]) urlMetaMap[url].loading = false
    return
  }
  try {
    const result = await window.electronAPI.fetchUrlTitle(url)
    if (urlMetaMap[url]) {
      urlMetaMap[url].title = result?.title ?? null
      urlMetaMap[url].loading = false
    }
  } catch {
    if (urlMetaMap[url]) urlMetaMap[url].loading = false
  }
}

/**
 * 监听 contextUrls 变化，对新出现的 URL 触发标题加载。
 * ponytail: 已缓存的 URL 不重复请求；watch computed 数组引用变化触发。
 */
watch(
  contextUrls,
  (urls) => {
    for (const url of urls) {
      if (!urlMetaMap[url]) {
        urlMetaMap[url] = { title: null, loading: true, triedFallback: false, faviconFailed: false }
        void loadUrlTitle(url)
      }
    }
  },
  { flush: 'post' }
)

/** 点击文件名：打开右边栏文件预览 tab（原始路径可能相对 cwd，打开前归一化为绝对路径） */
function handleFileClick(filePath: string): void {
  // 文件列表来自工具入参 input.file_path（LLM 原始相对路径），打开前需结合工作区 cwd 归一化；
  // 相对路径且无 cwd 时无法定位，直接返回
  const abs = resolveLocalPath(filePath, workspaceStore.currentWorkspace?.cwd)
  if (!isAbsolutePath(abs)) return
  filePreviewStore.openFile(abs)
}

/** 点击 URL：用系统默认浏览器打开 */
async function handleUrlClick(url: string): Promise<void> {
  if (!window.electronAPI?.openExternalUrl) {
    message.error('无法打开浏览器：openExternalUrl 接口不可用')
    return
  }
  try {
    await window.electronAPI.openExternalUrl(url)
  } catch (e) {
    message.error(`打开 URL 失败：${e instanceof Error ? e.message : String(e)}`)
  }
}

/**
 * 工具使用 tab：每个工具的折叠状态（按 tool.id 索引）。
 *
 * ponytail: 模块级 reactive Map 而非 ref——避免切换 session 时重置，保留用户折叠偏好；
 * running 态默认展开，其他态默认折叠（与 ToolShell 行为一致）。
 */
const toolCollapseState = reactive<Record<string, boolean>>({})

/** 读取工具折叠状态：未记录时按状态初始化（running/asking 展开，其他折叠） */
function isToolCollapsed(toolId: string): boolean {
  if (!(toolId in toolCollapseState)) {
    return true
  }
  return toolCollapseState[toolId]
}

/** 切换工具折叠状态 */
function toggleToolCollapse(toolId: string): void {
  toolCollapseState[toolId] = !isToolCollapsed(toolId)
}

/**
 * 工具状态元信息：图标 + 颜色 + 文字（与 ToolShell.stateMeta 对齐，保持视觉一致）。
 */
function toolStateMeta(t: ToolPart): { icon: typeof CheckmarkCircleOutline; color: string; text: string } {
  switch (t.state.status) {
    case 'pending':
      return { icon: TimeOutline, color: 'var(--text-quaternary)', text: '待执行' }
    case 'running':
      return { icon: SyncCircleOutline, color: 'var(--color-primary)', text: '执行中' }
    case 'asking':
      return { icon: HelpCircleOutline, color: 'var(--color-warning, #fbbf24)', text: '待确认' }
    case 'completed':
      return { icon: CheckmarkCircleOutline, color: 'var(--color-success, #4ade80)', text: '完成' }
    case 'error':
      return { icon: CloseCircleOutline, color: 'var(--color-error, #f87171)', text: '失败' }
    default:
      return { icon: CloseCircleOutline, color: 'var(--color-error, #f87171)', text: '未知' }
  }
}

/** 工具入参/输出格式化结果缓存：按 part 对象引用缓存。
 *  projector 更新 ToolPart 时用 { ...old } 替换为新对象 → 引用变化自动失效，无需手动清缓存。 */
const toolInputCache = new WeakMap<ToolPart, string>()
const toolOutputCache = new WeakMap<ToolPart, string>()

/**
 * 格式化工具入参为 JSON（2 空格缩进）。
 *
 * ponytail: JSON.stringify 失败时回退到 String()，避免抛错导致 UI 崩溃。
 */
function formatToolInput(t: ToolPart): string {
  const cached = toolInputCache.get(t)
  if (cached !== undefined) return cached
  let result: string
  if (!t.input || Object.keys(t.input).length === 0) {
    result = '(无)'
  } else {
    try {
      result = JSON.stringify(t.input, null, 2)
    } catch {
      result = String(t.input)
    }
  }
  toolInputCache.set(t, result)
  return result
}

/**
 * 工具开始调用时间（HH:mm:ss 格式）。
 *
 * 数据来源：ToolPart.time.created（ToolCalled 事件携带的 timestamp epoch millis）。
 */
function formatToolTime(t: ToolPart): string {
  const created = t.time?.created
  if (typeof created !== 'number' || !Number.isFinite(created)) return ''
  const d = new Date(created)
  const pad = (n: number): string => String(n).padStart(2, '0')
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

/**
 * 工具调用耗时（毫秒），null 表示尚未完成。
 *
 * 数据来源：ToolPart.time.completed - ToolPart.time.created。
 * 未完成（completed 不存在）时返回 null，header 不显示耗时 badge。
 */
function toolDurationMs(t: ToolPart): number | null {
  const created = t.time?.created
  const completed = t.time?.completed
  if (typeof created !== 'number' || typeof completed !== 'number') return null
  const ms = completed - created
  return ms >= 0 ? ms : null
}

/**
 * 格式化耗时：ms < 1000 显示 "Nms"，否则显示 "N.Ns"（保留 1 位小数）。
 */
function formatDuration(ms: number): string {
  if (ms < 1000) return `${Math.round(ms)}ms`
  return `${(ms / 1000).toFixed(1)}s`
}

/** 工具是否有输出内容（content、structured 或错误信息） */
function hasToolOutput(t: ToolPart): boolean {
  // error 态：即使 content/structured 为空，只要有错误信息也算"有内容"，允许展开查看
  if (t.state.status === 'error') {
    return !!t.state.error
  }
  if (t.state.status === 'completed' || t.state.status === 'running') {
    const content = t.state.content
    if (Array.isArray(content) && content.length > 0) return true
    if (t.state.structured !== null && t.state.structured !== undefined) return true
  }
  return false
}

/**
 * 格式化工具输出：优先展示 content 文本块（每块一行），后附 structured JSON。
 * error 态优先展示错误信息（message + code），若同时有 content/structured 也拼接保留。
 *
 * ponytail: 简单展示，避免引入工具特定的渲染逻辑（如 ToolReadBlock 的代码高亮）；
 * 用户在此 tab 关注输入输出的"原始"形态，详细渲染走主对话流。
 */
function formatToolOutput(t: ToolPart): string {
  const cached = toolOutputCache.get(t)
  if (cached !== undefined) return cached
  if (t.state.status !== 'completed' && t.state.status !== 'error' && t.state.status !== 'running') {
    return ''
  }
  const lines: string[] = []
  // error 态：优先呈现错误信息，避免"只有输入没有输出/错误"
  if (t.state.status === 'error') {
    const err = t.state.error
    if (err?.message) lines.push(`错误: ${err.message}`)
    if (err?.code) lines.push(`错误码: ${err.code}`)
  }
  const content = t.state.content
  if (Array.isArray(content)) {
    for (const c of content) {
      if (c && typeof c === 'object' && 'type' in c) {
        if (c.type === 'text' && typeof c.text === 'string') {
          lines.push(c.text)
        } else if (c.type === 'file' && typeof c.name === 'string') {
          lines.push(`[file] ${c.name}`)
        }
      }
    }
  }
  const structured = t.state.structured
  if (structured !== null && structured !== undefined) {
    try {
      lines.push('--- structured ---')
      lines.push(JSON.stringify(structured, null, 2))
    } catch {
      lines.push(String(structured))
    }
  }
  const result = lines.length > 0 ? lines.join('\n') : '(无)'
  toolOutputCache.set(t, result)
  return result
}

/**
 * 复制按钮状态：记录当前刚复制成功的 section key（`${toolId}-input` / `${toolId}-output`），
 * 2 秒内显示 CheckmarkOutline 成功图标，超时后恢复 CopyOutline（由 useCopy 统一管理）。
 */
const { copiedKey, copy } = useCopy()

/**
 * 复制工具内容到剪贴板（由 useCopy 统一管理），失败时提示用户。
 */
async function copyToolContent(key: string, text: string): Promise<void> {
  const ok = await copy(key, text)
  if (!ok) message.error('复制失败：剪贴板不可用')
}

function toggleCollapse(): void {
  collapsed.value = !collapsed.value
}

/** 压缩中标记：按钮防重入 + 显示加载态 */
const compacting = ref(false)

/**
 * 触发手动压缩（POST /api/session/:id/compact）。
 *
 * 同步等待后端压缩完成，期间按钮 disabled 显示"压缩中"。
 * 压缩进度通过 SSE 事件流（CompactionStarted/CompactionEnded）实时推送，
 * 由 session store handleEvent 更新 contextSnapshot。
 * session busy 时后端返回 409，前端提示用户稍后重试。
 */
async function handleCompaction(): Promise<void> {
  const sid = currentSessionId.value
  const wid = currentWorkspaceId.value
  if (!sid || !wid || compacting.value) return
  compacting.value = true
  try {
    await apiCompactSession(sid, wid)
    message.success('上下文压缩完成')
  } catch (e) {
    message.error(`压缩失败：${e instanceof Error ? e.message : String(e)}`)
  } finally {
    compacting.value = false
  }
}
</script>

<template>
  <div class="context-panel">
    <!-- 头部 -->
    <div class="ctx-header" @click="toggleCollapse">
      <div class="ctx-header-left">
        <NIcon :size="12" class="ctx-chevron">
          <ChevronDownOutline v-if="!collapsed" />
          <ChevronForwardOutline v-else />
        </NIcon>
        <span class="ctx-title">上下文</span>
        <span v-if="contextInfoError" class="ctx-stale-tag" title="上下文信息拉取失败，显示的是旧数据">旧</span>
        <NIcon :size="14" class="ctx-info-icon" @click.stop>
          <InformationCircleOutline />
        </NIcon>
      </div>
      <button
        class="compaction-btn"
        title="压缩上下文"
        :disabled="compacting"
        @click.stop="handleCompaction"
      >
        {{ compacting ? '压缩中...' : '压缩' }}
      </button>
    </div>

    <div v-show="!collapsed" class="ctx-body">
      <!-- 进度条：整条代表最大上下文长度，分段显示已用 / 有效窗口 / 预留输出，悬停 tooltip 说明各段含义 -->
      <div class="ctx-progress-wrap">
        <NPopover trigger="hover" placement="top" :width="320" :delay="150">
          <template #trigger>
            <div class="ctx-progress-bar">
              <div class="ctx-progress-fill" :style="{ width: barModel?.usedPct + '%' }" />
              <div class="ctx-progress-threshold" :style="{ left: barModel?.thresholdPct + '%' }" />
              <div class="ctx-progress-reserved" :style="{ width: barModel?.reservedPct + '%' }" />
            </div>
          </template>
          <template #default>
            <div v-if="barModel" class="ctx-progress-tip">
              <div class="tip-row">
                <span class="tip-chip tip-chip-used" />
                <span class="tip-label">当前已用 token</span>
                <b class="tip-value">{{ formatNum(barModel.estimated) }}</b>
              </div>
              <div class="tip-row">
                <span class="tip-chip tip-chip-reserved" />
                <span class="tip-label">预留最大输出 token</span>
                <b class="tip-value">{{ formatNum(barModel.reserved) }}</b>
              </div>
              <div class="tip-row">
                <span class="tip-chip tip-chip-threshold" />
                <span class="tip-label">自动压缩触发阈值</span>
                <b class="tip-value">{{ formatNum(barModel.threshold) }}</b>
              </div>
              <div class="tip-row">
                <span class="tip-chip tip-chip-window" />
                <span class="tip-label">有效上下文窗口（最大上下文 − 预留输出）</span>
                <b class="tip-value">{{ formatNum(barModel.effective) }}</b>
              </div>
              <div class="tip-row">
                <span class="tip-chip tip-chip-max" />
                <span class="tip-label">模型最大上下文长度</span>
                <b class="tip-value">{{ formatNum(barModel.maxCtx) }}</b>
              </div>
            </div>
          </template>
        </NPopover>
        <span class="ctx-progress-text">{{ percentText }}</span>
      </div>

      <!-- Tab 切换：文件 / 网站 / 工具使用 仅在有内容时显示，其他 始终显示 -->
      <div class="ctx-tabs">
        <button
          v-if="showFilesTab"
          class="ctx-tab"
          :class="{ active: effectiveTab === 'files' }"
          @click="activeTab = 'files'"
        >
          <span class="tab-dot files-dot" />
          文件
          <span class="tab-count">{{ contextFiles.length }}</span>
        </button>
        <button
          v-if="showWebTab"
          class="ctx-tab"
          :class="{ active: effectiveTab === 'web' }"
          @click="activeTab = 'web'"
        >
          <span class="tab-dot web-dot" />
          网站
          <span class="tab-count">{{ contextUrls.length }}</span>
        </button>
        <button
          v-if="showToolsTab"
          class="ctx-tab"
          :class="{ active: effectiveTab === 'tools' }"
          @click="activeTab = 'tools'"
        >
          <span class="tab-dot tools-dot" />
          工具使用
          <span class="tab-count">{{ contextTools.length }}</span>
        </button>
        <button
          class="ctx-tab"
          :class="{ active: effectiveTab === 'other' }"
          @click="activeTab = 'other'"
        >
          上下文消息
        </button>
      </div>

      <!-- 文件列表 -->
      <div v-if="effectiveTab === 'files'" class="ctx-list">
        <a
          v-for="(file, i) in contextFiles"
          :key="i"
          class="ctx-item ctx-item-link"
          :title="file"
          @click="handleFileClick(file)"
        >
          <NIcon :size="14" class="ctx-item-icon files-color"><DocumentTextOutline /></NIcon>
          <span class="ctx-item-name">{{ baseName(file) }}</span>
        </a>
      </div>

      <!-- 网站列表 -->
      <div v-else-if="effectiveTab === 'web'" class="ctx-list">
        <a
          v-for="(url, i) in contextUrls"
          :key="i"
          class="ctx-item ctx-item-link"
          :title="url"
          @click="handleUrlClick(url)"
        >
          <!-- favicon：主服务 favicon.cccyun.cc（国内快），失败回退 icon.horse，再失败回退到 GlobeOutline 图标 -->
          <img
            v-if="!urlMetaMap[url]?.faviconFailed"
            :src="faviconSrc(url)"
            alt=""
            class="ctx-item-favicon"
            @error="onFaviconError(url)"
          />
          <NIcon v-else :size="14" class="ctx-item-icon web-color"><GlobeOutline /></NIcon>
          <span class="ctx-item-name">{{ urlDisplayTitle(url) }}</span>
        </a>
      </div>

      <!-- 工具使用 tab：按调用顺序展示每个工具的折叠块 -->
      <div v-else-if="effectiveTab === 'tools'" class="ctx-list ctx-tools-list">
        <div
          v-for="t in contextTools"
          :key="t.id"
          class="ctx-tool"
          :class="`tool-status-${t.state.status}`"
        >
          <div class="ctx-tool-header" @click="toggleToolCollapse(t.id)">
            <NIcon :size="10" class="ctx-tool-chevron" :class="{ 'is-collapsed': isToolCollapsed(t.id) }">
              <ChevronDownOutline />
            </NIcon>
            <NIcon :size="12" :color="toolStateMeta(t).color" class="ctx-tool-status-icon">
              <component :is="toolStateMeta(t).icon" />
            </NIcon>
            <span class="ctx-tool-name">{{ t.tool }}</span>
            <button
              class="ctx-tool-callid"
              :title="copiedKey === `${t.id}-callid` ? '已复制' : `点击复制: ${t.callId}`"
              @click.stop="copyToolContent(`${t.id}-callid`, t.callId)"
            >
              <NIcon :size="10" class="ctx-tool-callid-icon">
                <CheckmarkOutline v-if="copiedKey === `${t.id}-callid`" />
                <CopyOutline v-else />
              </NIcon>
              <span class="ctx-tool-callid-text">{{ t.callId }}</span>
            </button>
            <span class="ctx-tool-time">{{ formatToolTime(t) }}</span>
            <span v-if="toolDurationMs(t) !== null" class="ctx-tool-duration">{{ formatDuration(toolDurationMs(t)!) }}</span>
            <span class="ctx-tool-status-text" :style="{ color: toolStateMeta(t).color }">{{ toolStateMeta(t).text }}</span>
          </div>
          <!-- 工具内容：v-if 懒渲染——折叠时内容不进 DOM、不执行 formatToolInput/formatToolOutput 序列化，
               切换 tab 只挂载轻量 header；展开时才渲染该工具内容（格式化结果已按 part 引用缓存）。 -->
          <div v-if="!isToolCollapsed(t.id)" class="ctx-tool-body">
            <!-- 输入 -->
            <div class="ctx-tool-section">
              <div class="ctx-tool-section-header">
                <span class="ctx-tool-section-label">输入</span>
                <button
                  class="ctx-tool-copy-btn"
                  title="复制输入"
                  @click="copyToolContent(`${t.id}-input`, formatToolInput(t))"
                >
                  <NIcon :size="11">
                    <CheckmarkOutline v-if="copiedKey === `${t.id}-input`" />
                    <CopyOutline v-else />
                  </NIcon>
                </button>
              </div>
              <pre class="ctx-tool-section-content selectable">{{ formatToolInput(t) }}</pre>
            </div>
            <!-- 输出 -->
            <div v-if="hasToolOutput(t)" class="ctx-tool-section">
              <div class="ctx-tool-section-header">
                <span class="ctx-tool-section-label">输出</span>
                <button
                  class="ctx-tool-copy-btn"
                  title="复制输出"
                  @click="copyToolContent(`${t.id}-output`, formatToolOutput(t))"
                >
                  <NIcon :size="11">
                    <CheckmarkOutline v-if="copiedKey === `${t.id}-output`" />
                    <CopyOutline v-else />
                  </NIcon>
                </button>
              </div>
              <pre class="ctx-tool-section-content selectable">{{ formatToolOutput(t) }}</pre>
            </div>
            <div v-else-if="t.state.status === 'running'" class="ctx-tool-section ctx-tool-section-empty">
              执行中…
            </div>
            <div v-else-if="t.state.status === 'pending'" class="ctx-tool-section ctx-tool-section-empty">
              待执行
            </div>
          </div>
        </div>
      </div>

      <!-- 其他 tab：上下文组成（四分区折叠：系统提示词 / 规则消息 / 消息历史 / 工具白名单） -->
      <div v-else class="ctx-list">
        <!-- 无数据时的提示：拉取失败/草稿/加载中 -->
        <div v-if="!contextInfo" class="ctx-empty">{{ contextInfoError ? '加载失败' : (sessionStore.isCurrentDraft ? '暂无上下文信息' : '加载中...') }}</div>
        <!-- 四分区折叠列表 -->
        <template v-else>
          <!-- Token 用量（真实 LLM 返回 token，非字符估算） -->
          <div class="ctx-section">
            <div class="ctx-section-header" @click="usageCollapsed = !usageCollapsed">
              <NIcon :size="12" class="ctx-chevron">
                <ChevronDownOutline v-if="!usageCollapsed" />
                <ChevronForwardOutline v-else />
              </NIcon>
              <span class="ctx-section-title">Token 用量</span>
              <span class="ctx-section-count">{{ usageSnapshot ? fmt(usageSnapshot.sessionTotals.input) : '—' }}</span>
            </div>
            <div v-show="!usageCollapsed" class="ctx-section-body">
              <!-- 无数据显示占位 -->
              <div v-if="!usageSnapshot" class="ctx-item-empty">暂无用量数据</div>
              <template v-else>
                <!-- session 级汇总 -->
                <div class="ctx-usage-summary">
                  <div class="ctx-usage-chip"><span class="ctx-usage-key">输入</span><b>{{ fmt(usageSnapshot.sessionTotals.input) }}</b></div>
                  <div class="ctx-usage-chip"><span class="ctx-usage-key">输出</span><b>{{ fmt(usageSnapshot.sessionTotals.output) }}</b></div>
                  <div class="ctx-usage-chip"><span class="ctx-usage-key">推理</span><b>{{ fmt(usageSnapshot.sessionTotals.reasoning) }}</b></div>
                  <div class="ctx-usage-chip"><span class="ctx-usage-key">缓存读</span><b>{{ fmt(usageSnapshot.sessionTotals.cacheRead) }}</b></div>
                  <div class="ctx-usage-chip"><span class="ctx-usage-key">缓存写</span><b>{{ fmt(usageSnapshot.sessionTotals.cacheWrite) }}</b></div>
                  <div class="ctx-usage-chip ctx-usage-cost"><span class="ctx-usage-key">费用</span><b>{{ fmtCost(usageSnapshot.sessionTotals.cost) }}</b></div>
                </div>
                <!-- turn 级明细（可下钻 step） -->
                <div v-for="turn in usageTurns" :key="turn.turnId" class="ctx-usage-turn">
                  <div class="ctx-usage-turn-header" @click="toggleTurnUsage(turn.turnId)">
                    <NIcon :size="10" class="ctx-chevron">
                      <ChevronDownOutline v-if="!isTurnUsageCollapsed(turn.turnId)" />
                      <ChevronForwardOutline v-else />
                    </NIcon>
                    <span class="ctx-usage-turn-title">{{ turn.turnId }}</span>
                    <span class="ctx-usage-turn-meta">入{{ fmt(turn.turnTotals.input) }} · 出{{ fmt(turn.turnTotals.output) }}</span>
                  </div>
                  <div v-show="!isTurnUsageCollapsed(turn.turnId)" class="ctx-usage-turn-body">
                    <div class="ctx-usage-step">
                      <span class="ctx-usage-step-label">step</span>
                      <span class="ctx-usage-step-cell">入{{ fmt(turn.turnTotals.input) }}</span>
                      <span class="ctx-usage-step-cell">出{{ fmt(turn.turnTotals.output) }}</span>
                      <span class="ctx-usage-step-cell">缓存{{ fmt(turn.turnTotals.cacheRead) }}</span>
                    </div>
                    <div
                      v-for="step in turnSteps(turn)"
                      :key="step.stepId"
                      class="ctx-usage-step"
                    >
                      <span class="ctx-usage-step-label">{{ step.stepId }}</span>
                      <span class="ctx-usage-step-cell">入{{ fmt(step.ownUsage.input) }}</span>
                      <span class="ctx-usage-step-cell">出{{ fmt(step.ownUsage.output) }}</span>
                      <span class="ctx-usage-step-cell">缓存{{ fmt(step.ownUsage.cacheRead) }}</span>
                    </div>
                  </div>
                </div>
              </template>
            </div>
          </div>

          <!-- 系统提示词分段 -->
          <div class="ctx-section">
            <div class="ctx-section-header" @click="sectionsCollapsed = !sectionsCollapsed">
              <NIcon :size="12" class="ctx-chevron">
                <ChevronDownOutline v-if="!sectionsCollapsed" />
                <ChevronForwardOutline v-else />
              </NIcon>
              <span class="ctx-section-title">系统提示词</span>
              <span class="ctx-section-count">{{ systemSectionsView.length }}</span>
            </div>
            <div v-show="!sectionsCollapsed" class="ctx-section-body">
              <NPopover
                v-for="s in systemSectionsView"
                :key="s.key"
                trigger="hover"
                placement="right"
                :width="480"
                :delay="200"
              >
                <template #trigger>
                  <div class="ctx-item ctx-item-hoverable">
                    <span class="ctx-item-name">{{ s.key }}</span>
                    <span class="ctx-item-meta">{{ s.textLength }}字</span>
                  </div>
                </template>
                <div class="ctx-section-popover">
                  <div class="ctx-section-popover-header">
                    <span class="ctx-section-popover-key">{{ s.key }}</span>
                    <span class="ctx-section-popover-meta">{{ s.textLength }}字</span>
                  </div>
                  <pre class="ctx-section-popover-content selectable">{{ s.content }}</pre>
                </div>
              </NPopover>
            </div>
          </div>

          <!-- 项目规则（rules + Yuemo.md）user 消息分段 -->
          <div class="ctx-section">
            <div class="ctx-section-header" @click="rulesCollapsed = !rulesCollapsed">
              <NIcon :size="12" class="ctx-chevron">
                <ChevronDownOutline v-if="!rulesCollapsed" />
                <ChevronForwardOutline v-else />
              </NIcon>
              <span class="ctx-section-title">规则消息</span>
              <span class="ctx-section-count">{{ ruleSectionsView.length }}</span>
            </div>
            <div v-show="!rulesCollapsed" class="ctx-section-body">
              <NPopover
                v-for="r in ruleSectionsView"
                :key="r.key"
                trigger="hover"
                placement="right"
                :width="480"
                :delay="200"
              >
                <template #trigger>
                  <div class="ctx-item ctx-item-hoverable">
                    <span class="ctx-item-name">{{ r.key }}</span>
                    <span class="ctx-item-meta">{{ r.textLength }}字</span>
                  </div>
                </template>
                <div class="ctx-section-popover">
                  <div class="ctx-section-popover-header">
                    <span class="ctx-section-popover-key">{{ r.key }}</span>
                    <span class="ctx-section-popover-meta">{{ r.textLength }}字</span>
                  </div>
                  <pre class="ctx-section-popover-content selectable">{{ r.content }}</pre>
                </div>
              </NPopover>
            </div>
          </div>

          <!-- 消息历史摘要 -->
          <div class="ctx-section">
            <div class="ctx-section-header" @click="messagesCollapsed = !messagesCollapsed">
              <NIcon :size="12" class="ctx-chevron">
                <ChevronDownOutline v-if="!messagesCollapsed" />
                <ChevronForwardOutline v-else />
              </NIcon>
              <span class="ctx-section-title">消息历史</span>
              <span class="ctx-section-count">{{ messagesView.length }}</span>
            </div>
            <div v-show="!messagesCollapsed" class="ctx-section-body">
              <NPopover
                v-for="m in messagesView"
                :key="m.messageId"
                trigger="hover"
                placement="right"
                :width="480"
                :delay="200"
              >
                <template #trigger>
                  <div class="ctx-item ctx-message-item ctx-item-hoverable">
                    <span class="ctx-role-tag" :class="`role-${m.role.toLowerCase()}`">{{ m.role }}</span>
                    <span class="ctx-item-name">{{ m.textPreview || '(空)' }}</span>
                  </div>
                </template>
                <div class="ctx-section-popover">
                  <div class="ctx-section-popover-header">
                    <span class="ctx-section-popover-key">{{ m.role }}</span>
                    <span class="ctx-section-popover-meta">{{ (m.fullText || m.textPreview).length }}字预览</span>
                  </div>
                  <pre class="ctx-section-popover-content selectable">{{ m.fullText || m.textPreview }}</pre>
                </div>
              </NPopover>
            </div>
          </div>

          <!-- 工具白名单 -->
          <div class="ctx-section">
            <div class="ctx-section-header" @click="toolsCollapsed = !toolsCollapsed">
              <NIcon :size="12" class="ctx-chevron">
                <ChevronDownOutline v-if="!toolsCollapsed" />
                <ChevronForwardOutline v-else />
              </NIcon>
              <span class="ctx-section-title">工具白名单</span>
              <span class="ctx-section-count">{{ allowedToolsView.length }}</span>
            </div>
            <div v-show="!toolsCollapsed" class="ctx-section-body">
              <NPopover
                v-for="t in allowedToolsView"
                :key="t.name"
                trigger="hover"
                placement="right"
                :width="480"
                :delay="200"
              >
                <template #trigger>
                  <div class="ctx-item ctx-item-hoverable">
                    <span class="ctx-item-name">{{ t.name }}</span>
                  </div>
                </template>
                <div class="ctx-section-popover">
                  <div class="ctx-section-popover-header">
                    <span class="ctx-section-popover-key">{{ t.name }}</span>
                  </div>
                  <pre class="ctx-section-popover-content selectable">{{ t.description || '(无描述)' }}</pre>
                </div>
              </NPopover>
            </div>
          </div>

          <!-- 已加载工具（固定注入 ∪ 搜索模式动态装载，三模式下区别于白名单） -->
          <div class="ctx-section">
            <div class="ctx-section-header" @click="loadedToolsCollapsed = !loadedToolsCollapsed">
              <NIcon :size="12" class="ctx-chevron">
                <ChevronDownOutline v-if="!loadedToolsCollapsed" />
                <ChevronForwardOutline v-else />
              </NIcon>
              <span class="ctx-section-title">已加载工具</span>
              <span class="ctx-section-count">{{ loadedToolsView.length }}</span>
            </div>
            <div v-show="!loadedToolsCollapsed" class="ctx-section-body">
              <NPopover
                v-for="t in loadedToolsView"
                :key="t.name"
                trigger="hover"
                placement="right"
                :width="480"
                :delay="200"
              >
                <template #trigger>
                  <div class="ctx-item ctx-item-hoverable">
                    <span class="ctx-item-name">{{ t.name }}</span>
                  </div>
                </template>
                <div class="ctx-section-popover">
                  <div class="ctx-section-popover-header">
                    <span class="ctx-section-popover-key">{{ t.name }}</span>
                  </div>
                  <pre class="ctx-section-popover-content selectable">{{ t.description || '(无描述)' }}</pre>
                </div>
              </NPopover>
              <div v-if="!loadedToolsView.length" class="ctx-item-empty">暂无已加载工具</div>
            </div>
          </div>
        </template>
      </div>
    </div>
  </div>
</template>

<style scoped>
.context-panel {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

.ctx-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px 4px;
  flex-shrink: 0;
  cursor: pointer;
  user-select: none;
}

.ctx-header-left {
  display: flex;
  align-items: center;
  gap: 6px;
}

.ctx-chevron {
  color: var(--text-quaternary);
}

.ctx-title {
  font-size: var(--font-size-xs);
  font-weight: 500;
  color: var(--text-tertiary);
}

/* "旧"小标签：contextInfo 拉取失败时显示在标题旁，提示当前数据过期 */
.ctx-stale-tag {
  font-size: 9px;
  font-weight: 600;
  padding: 1px 4px;
  border-radius: 2px;
  background-color: var(--color-warning, #f59e0b);
  color: #fff;
  line-height: 1.4;
  letter-spacing: 0.3px;
  flex-shrink: 0;
}

.ctx-info-icon {
  color: var(--text-quaternary);
  cursor: pointer;
  transition: color var(--transition-fast);
}

.ctx-info-icon:hover {
  color: var(--text-tertiary);
}

.compaction-btn {
  padding: 4px 10px;
  border-radius: var(--radius-md);
  background-color: var(--bg-elevated);
  border: 1px solid var(--border-color);
  color: var(--text-secondary);
  font-size: var(--font-size-xs);
  transition: all var(--transition-fast);
}

.compaction-btn:hover {
  background-color: var(--bg-hover);
  color: var(--text-primary);
  border-color: var(--border-color-hover);
}

.ctx-body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 4px 12px 12px;
}

/* 进度条 */
.ctx-progress-wrap {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 4px 0 8px;
}

/* 进度条容器：相对定位承载阈值线/预留段，高度为原来的 3 倍（12px） */
.ctx-progress-bar {
  position: relative;
  flex: 1;
  height: 12px;
  background-color: var(--bg-elevated);
  border-radius: 3px;
  overflow: hidden;
  cursor: default;
}

/* 已用 token 填充段：主色，从左向右 */
.ctx-progress-fill {
  height: 100%;
  background-color: var(--color-primary);
  border-radius: 3px;
  transition: width var(--transition-normal);
}

/* 自动压缩阈值竖线标记：定位在整条阈值百分比处 */
.ctx-progress-threshold {
  position: absolute;
  top: 0;
  bottom: 0;
  width: 2px;
  background-color: var(--color-warning, #f59e0b);
  opacity: 0.9;
  z-index: 1;
}

/* 预留最大输出 token 段：最右侧灰段，斜纹区分 */
.ctx-progress-reserved {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  background-color: var(--text-quaternary, #8f959e);
  opacity: 0.55;
  border-left: 1px solid rgba(255, 255, 255, 0.5);
  z-index: 2;
}

.ctx-progress-text {
  font-size: var(--font-size-xs);
  color: var(--text-quaternary);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  flex-shrink: 0;
}

/* 进度条 tooltip：列出各段含义 */
.ctx-progress-tip {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.tip-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.tip-chip {
  width: 12px;
  height: 12px;
  border-radius: 2px;
  flex-shrink: 0;
}

.tip-chip-used {
  background-color: var(--color-primary);
}

.tip-chip-reserved {
  background-color: var(--text-quaternary, #8f959e);
  opacity: 0.55;
}

.tip-chip-threshold {
  width: 12px;
  height: 2px;
  background-color: var(--color-warning, #f59e0b);
  align-self: center;
}

.tip-chip-window {
  border: 1px dashed var(--text-tertiary, #8f959e);
  background-color: transparent;
}

.tip-chip-max {
  border: 1px solid var(--text-tertiary, #8f959e);
  background-color: transparent;
}

.tip-label {
  flex: 1;
  font-size: 12px;
  color: var(--text-secondary);
}

.tip-value {
  font-size: 12px;
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
  font-family: var(--font-mono, monospace);
}

/* Tabs */
.ctx-tabs {
  display: flex;
  gap: 2px;
  padding-bottom: 6px;
  flex-shrink: 0;
}

.ctx-tab {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 4px 8px;
  border-radius: var(--radius-sm);
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  transition: all var(--transition-fast);
}

.ctx-tab:hover {
  color: var(--text-secondary);
  background-color: var(--bg-hover);
}

.ctx-tab.active {
  color: var(--text-primary);
}

.tab-dot {
  width: 8px;
  height: 8px;
  border-radius: 2px;
  flex-shrink: 0;
}

.files-dot {
  background-color: var(--color-primary);
}

.web-dot {
  background-color: var(--color-success, #10b981);
}

.tools-dot {
  background-color: var(--color-warning, #fbbf24);
}

/* 文件/网站列表 */
.ctx-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.ctx-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 5px 6px;
  border-radius: var(--radius-sm);
  transition: background-color var(--transition-fast);
  cursor: default;
}

.ctx-item:hover {
  background-color: var(--bg-hover);
}

.ctx-item-link {
  cursor: pointer;
  text-decoration: none;
  color: inherit;
}

.ctx-item-link .ctx-item-name {
  color: var(--color-primary);
}

.ctx-item-link:hover .ctx-item-name {
  text-decoration: underline;
}

.tab-count {
  font-size: 10px;
  font-weight: 600;
  color: var(--text-quaternary);
  font-variant-numeric: tabular-nums;
  margin-left: 2px;
}

.ctx-item-icon {
  flex-shrink: 0;
}

/* favicon 图片：与 ctx-item-icon 尺寸对齐 */
.ctx-item-favicon {
  width: 14px;
  height: 14px;
  flex-shrink: 0;
  object-fit: contain;
  border-radius: 2px;
}

.files-color {
  color: var(--color-primary);
}

.web-color {
  color: var(--color-success, #10b981);
}

.ctx-item-name {
  font-size: var(--font-size-xs);
  color: var(--text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
  min-width: 0;
}

.ctx-empty {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--font-size-xs);
  color: var(--text-quaternary);
}

/* 三分区折叠列表（其他 tab） */
.ctx-section {
  display: flex;
  flex-direction: column;
  margin-bottom: 2px;
}

.ctx-section-header {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 6px;
  border-radius: var(--radius-sm);
  cursor: pointer;
  user-select: none;
  transition: background-color var(--transition-fast);
}

.ctx-section-header:hover {
  background-color: var(--bg-hover);
}

.ctx-section-title {
  font-size: var(--font-size-xs);
  font-weight: 500;
  color: var(--text-secondary);
  flex: 1;
}

.ctx-section-count {
  font-size: 10px;
  font-weight: 600;
  color: var(--text-quaternary);
  font-variant-numeric: tabular-nums;
}

.ctx-section-body {
  display: flex;
  flex-direction: column;
  gap: 1px;
  padding-left: 18px;
}

/* 条目右侧元信息（如字数、调用数） */
.ctx-item-meta {
  font-size: 10px;
  color: var(--text-quaternary);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}

/* 系统提示词分段：悬停弹层展示全文 */
.ctx-item-hoverable {
  cursor: help;
}

.ctx-section-popover {
  max-height: 60vh;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ctx-section-popover-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--border-color, rgba(0, 0, 0, 0.08));
}

.ctx-section-popover-key {
  font-size: 12px;
  font-weight: 600;
  color: var(--text-primary, #1f2329);
  letter-spacing: 0.4px;
}

.ctx-section-popover-meta {
  font-size: 11px;
  color: var(--text-tertiary, #8f959e);
  font-variant-numeric: tabular-nums;
}

.ctx-section-popover-content {
  margin: 0;
  padding: 0;
  max-height: 50vh;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: 'JetBrains Mono', 'Cascadia Code', Consolas, monospace;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-primary, #1f2329);
}

/* 消息条目：角色标签 + 文本预览 */
.ctx-message-item {
  gap: 6px;
}

.ctx-role-tag {
  font-size: 9px;
  font-weight: 600;
  padding: 1px 4px;
  border-radius: 2px;
  flex-shrink: 0;
  line-height: 1.4;
  letter-spacing: 0.3px;
}

/* 角色标签配色（与后端 ChatMessageRole 枚举对齐） */
.role-user {
  background-color: var(--color-primary, #3b82f6);
  color: #fff;
}

.role-assistant {
  background-color: var(--color-success, #10b981);
  color: #fff;
}

.role-tool {
  background-color: var(--color-warning, #f59e0b);
  color: #fff;
}

.role-system {
  background-color: var(--text-quaternary);
  color: #fff;
}

.role-compaction {
  background-color: #8b5cf6;
  color: #fff;
}

/* ========== 工具使用 tab ========== */

/* 工具列表容器：略大的 gap 让每个折叠块视觉分离 */
.ctx-tools-list {
  gap: 4px;
  padding-top: 2px;
}

/* 单个工具折叠块：左侧状态色条 + 卡片背景 */
.ctx-tool {
  border-radius: var(--radius-sm);
  background-color: var(--bg-elevated);
  border: 1px solid var(--border-color);
  overflow: hidden;
  transition: border-color var(--transition-fast);
  /* flex column 容器中子元素默认 flex-shrink:1 会被压缩，导致展开时高度被挤压而非触发父容器滚动条 */
  flex-shrink: 0;
}

.ctx-tool:hover {
  border-color: var(--border-color-hover, var(--border-color));
}

/* 状态色条：左侧 2px 实色边，按状态着色（与 ToolShell.status-* 对齐） */
.ctx-tool.tool-status-completed {
  border-left: 2px solid var(--color-success, #4ade80);
}
.ctx-tool.tool-status-error {
  border-left: 2px solid var(--color-error, #f87171);
}
.ctx-tool.tool-status-running {
  border-left: 2px solid var(--color-primary);
}
.ctx-tool.tool-status-asking {
  border-left: 2px solid var(--color-warning, #fbbf24);
}
.ctx-tool.tool-status-pending {
  border-left: 2px solid var(--text-quaternary);
}

/* 折叠 header：紧凑行布局 */
.ctx-tool-header {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  cursor: pointer;
  user-select: none;
  transition: background-color var(--transition-fast);
}

.ctx-tool-header:hover {
  background-color: var(--bg-hover);
}

.ctx-tool-chevron {
  color: var(--text-quaternary);
  transition: transform var(--transition-fast);
  flex-shrink: 0;
}

.ctx-tool-chevron.is-collapsed {
  transform: rotate(-90deg);
}

.ctx-tool-status-icon {
  flex-shrink: 0;
}

/* running 态状态图标旋转动画（与 ToolShell 一致） */
.tool-status-running .ctx-tool-status-icon {
  animation: ctx-tool-spin 1.2s linear infinite;
}

@keyframes ctx-tool-spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.ctx-tool-name {
  font-size: var(--font-size-xs);
  font-weight: 600;
  color: var(--text-primary);
  font-family: var(--font-mono);
  flex-shrink: 0;
}

/*
 * callId 按钮：复制图标 + 截断显示的 callId 文本，点击复制。
 *
 * 固定高度 + 单行截断：callId 超长时用 ellipsis 截断，完整值通过 title tooltip 查看。
 * 不占 header 剩余空间（去掉 flex:1），避免撑大高度挤压时间/耗时/状态等固定宽度元素。
 * 完整 callId 已通过 :title 绑定在按钮上，复制行为不依赖文本完整可见。
 */
.ctx-tool-callid {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
  max-width: 120px;
  height: 20px;
  padding: 0 6px;
  border: 1px solid var(--border-color);
  border-radius: var(--radius-xs);
  background-color: var(--bg-base);
  color: var(--text-tertiary);
  font-family: var(--font-mono);
  font-size: 10px;
  letter-spacing: 0.2px;
  cursor: pointer;
  transition: all var(--transition-fast);
  user-select: none;
}

.ctx-tool-callid:hover {
  background-color: var(--bg-hover);
  border-color: var(--border-color-hover, var(--border-color));
  color: var(--text-primary);
}

.ctx-tool-callid:active {
  transform: scale(0.98);
}

.ctx-tool-callid-icon {
  flex-shrink: 0;
  color: var(--text-quaternary);
}

.ctx-tool-callid:hover .ctx-tool-callid-icon {
  color: var(--color-primary);
}

.ctx-tool-callid-text {
  /* 单行截断：超长 callId 显示省略号，完整值通过按钮 title 查看 */
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 时间 + 耗时：tabular-nums 防止数字宽度跳动 */
.ctx-tool-time {
  font-size: 10px;
  color: var(--text-quaternary);
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
  letter-spacing: 0.2px;
}

.ctx-tool-duration {
  font-size: 10px;
  padding: 1px 5px;
  border-radius: var(--radius-full);
  background-color: var(--bg-hover);
  color: var(--text-tertiary);
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}

.ctx-tool-status-text {
  font-size: 10px;
  font-weight: 500;
  flex-shrink: 0;
  margin-left: 2px;
}

/* 折叠 body：缩进 + 左侧细线，与紧凑模式 ToolShell 视觉一致 */
.ctx-tool-body {
  padding: 4px 8px 6px 16px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  border-top: 1px solid var(--border-color);
}

.ctx-tool-section {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.ctx-tool-section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
}

.ctx-tool-section-label {
  font-size: 10px;
  font-weight: 600;
  color: var(--text-quaternary);
  text-transform: uppercase;
  letter-spacing: 0.5px;
}

/* 复制按钮：默认低对比度，hover 时高亮，点击不选中文本 */
.ctx-tool-copy-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border: none;
  border-radius: var(--radius-xs);
  background: transparent;
  color: var(--text-quaternary);
  cursor: pointer;
  transition: all var(--transition-fast);
  flex-shrink: 0;
}

.ctx-tool-copy-btn:hover {
  background-color: var(--bg-hover);
  color: var(--text-secondary);
}

.ctx-tool-copy-btn:active {
  transform: scale(0.92);
}

.ctx-tool-section-content {
  margin: 0;
  padding: 8px 10px;
  background-color: var(--bg-base);
  border-radius: var(--radius-xs);
  max-height: 400px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: var(--font-mono);
  font-size: 11px;
  line-height: 1.6;
  color: var(--text-secondary);
}

.ctx-tool-section-empty {
  font-size: 11px;
  color: var(--text-quaternary);
  font-style: italic;
  padding: 4px 0;
}

/* ========== Token 用量区块（其他 tab） ========== */

/* session 级汇总：横向 flex 换行的指标 chip */
.ctx-usage-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  padding: 2px 0 6px;
}

.ctx-usage-chip {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: var(--radius-xs);
  background-color: var(--bg-elevated);
  border: 1px solid var(--border-color);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
  color: var(--text-secondary);
}

.ctx-usage-chip b {
  font-weight: 600;
  color: var(--text-primary);
  font-family: var(--font-mono);
}

.ctx-usage-key {
  color: var(--text-quaternary);
}

/* 费用 chip：成本可能较长，独占显示 */
.ctx-usage-cost {
  flex-basis: 100%;
}

/* turn 级明细容器 */
.ctx-usage-turn {
  display: flex;
  flex-direction: column;
  margin-top: 2px;
}

.ctx-usage-turn-header {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 4px 6px;
  border-radius: var(--radius-sm);
  cursor: pointer;
  user-select: none;
  transition: background-color var(--transition-fast);
}

.ctx-usage-turn-header:hover {
  background-color: var(--bg-hover);
}

.ctx-usage-turn-title {
  font-size: 10px;
  font-weight: 600;
  color: var(--text-secondary);
  font-family: var(--font-mono);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
  min-width: 0;
}

.ctx-usage-turn-meta {
  font-size: 10px;
  color: var(--text-quaternary);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}

.ctx-usage-turn-body {
  display: flex;
  flex-direction: column;
  gap: 1px;
  padding-left: 18px;
}

/* step 明细行：label + 各指标 cell */
.ctx-usage-step {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 3px 6px;
  border-radius: var(--radius-xs);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
}

.ctx-usage-step:hover {
  background-color: var(--bg-hover);
}

.ctx-usage-step-label {
  color: var(--text-tertiary);
  font-family: var(--font-mono);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
  min-width: 0;
}

.ctx-usage-step-cell {
  color: var(--text-secondary);
  flex-shrink: 0;
}

/* 空数据的占位项 */
.ctx-item-empty {
  padding: 4px 6px;
  font-size: 11px;
  color: var(--text-quaternary);
  font-style: italic;
}
</style>
