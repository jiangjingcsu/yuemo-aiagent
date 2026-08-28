// 应用背景 store：管理"窗口背景图"配置（纯前端 UI 偏好，仅存 localStorage）
//
// SSOT：背景图是桌面端专属视觉偏好（飞书等外部通道无此概念），不写后端 settings.json，
// 直接持久化到 localStorage，避免为纯装饰改动后端 Schema/metadata。
//
// 三种形态：
//   - none   纯色背景（默认，恢复现有主题风格）
//   - preset 内置预设图（资源随前端打包，本地加载零网络依赖）
//   - custom 用户本地选图：原图经 IPC 写盘到 ~/.yuemoagent/backgrounds/，localStorage 仅存绝对路径，
//            渲染时经 readFileContent（图片无大小上限）异步读回 base64 data URL 展示。
//            避免超大 base64（15MB 级）撑爆 localStorage 配额。
//
// 展示策略：store 暴露计算属性 bgUrl（preset=http 资源 URL；custom=已读回的 data URL；none=空），
// AppLayout 把它渲染为一张铺底 <img>（负 z-index 垫底）。选择 <img> 而非 CSS background-image 的原因：
// 把大尺寸 base64 塞进 background-image 的 url() 会被 Chromium 静默丢弃（自定义背景因此曾始终无法显示），
// 而同样的 data URL 放进 <img src> 是项目已验证可靠的路（Markdown 本地图片便是此径）。
// store 另在 html 根挂 data-bg（enabled/none）与 --card-alpha，驱动面板半透明让背景透出。
import { defineStore } from 'pinia'
import { ref, computed, watch } from 'vue'
import presetNightsky from '@renderer/assets/backgrounds/preset-nightsky.jpg'
import presetAurora from '@renderer/assets/backgrounds/preset-aurora.jpg'
import presetMountains from '@renderer/assets/backgrounds/preset-mountains.jpg'

/** localStorage 键 */
const BACKGROUND_STORAGE_KEY = 'yuemo.background'
/** 经 IPC 从磁盘读回自定义背景为 base64 data URL（复用右侧栏文件预览的 readFileContent，图片无大小上限）。
    背景图以 data URL 写入 CSS 背景可稳定渲染，规避了自定义协议在真实渲染环境下跨 scheme 子资源加载不稳定、
    且必须随主进程重启才生效的脆弱性。 */
/** 自定义图原始文件体积上限（15MB，支持高清大图；超过经主进程写盘仍会占磁盘，此处仅阻止过度占用） */
export const CUSTOM_BG_MAX_BYTES = 15 * 1024 * 1024
/** 面板不透明度可调范围与默认值（写入 --card-alpha，设置页滑杆同参，全局各面板共用） */
export const OPACITY_MIN = 0.4
export const OPACITY_MAX = 1
export const OPACITY_DEFAULT = 0.9

/** 背景形态 */
export type BackgroundKind = 'none' | 'preset' | 'custom'

/** 持久化配置结构（仅存轻量引用，不存图片本体） */
export interface BackgroundConfig {
  kind: BackgroundKind
  /** preset 形态下选中的预设 id */
  presetId?: string
  /** 当前激活的自定义图写盘绝对路径（kind==='custom' 时展示这张） */
  customPath?: string
  /** 已上传的全部自定义图写盘绝对路径（按上传顺序），作为设置页预览陈列凭据；不随 kind 切换而清除 */
  customPaths?: string[]
  /** 面板不透明度（0.4~1.0，默认 0.9），实时写入 --card-alpha，全局各面板联动 */
  opacity?: number
}

/** 内置预设背景图项 */
export interface BackgroundPreset {
  id: string
  name: string
  url: string
}

/** 内置预设列表（打包时经 vite import 转为资源 URL） */
export const PRESET_BACKGROUNDS: BackgroundPreset[] = [
  { id: 'nightsky', name: '夜空', url: presetNightsky },
  { id: 'aurora', name: '极光', url: presetAurora },
  { id: 'mountains', name: '山峦', url: presetMountains }
]

/** 校验 localStorage 读出的值是否符合 BackgroundConfig 结构（容错：非法即回退默认） */
function isBackgroundConfig(v: unknown): v is BackgroundConfig {
  if (!v || typeof v !== 'object') return false
  const c = v as BackgroundConfig
  if (c.kind !== 'none' && c.kind !== 'preset' && c.kind !== 'custom') return false
  if (c.kind === 'preset' && !PRESET_BACKGROUNDS.some((p) => p.id === c.presetId)) return false
  // custom 形态必须携带图片路径；customPath 在其他形态下可为空（仅表示「上传过」）
  if (c.kind === 'custom' && typeof c.customPath !== 'string') return false
  // customPaths 若存在必须是字符串数组
  if (c.customPaths != null && (!Array.isArray(c.customPaths) || c.customPaths.some((p) => typeof p !== 'string'))) return false
  // opacity 若存在必须是合法数值（异常值回退默认，不阻断整体加载）
  if (c.opacity != null && (typeof c.opacity !== 'number' || c.opacity < OPACITY_MIN || c.opacity > OPACITY_MAX)) return false
  return true
}

/** 默认配置：纯色背景、默认面板不透明度 0.9 */
function defaultConfig(): BackgroundConfig {
  return { kind: 'none', opacity: OPACITY_DEFAULT }
}

export const useBackgroundStore = defineStore('background', () => {
  /** 当前背景配置 */
  const config = ref<BackgroundConfig>(defaultConfig())
  /** 全部自定义图的磁盘路径（含旧配置仅有 customPath 的兼容兜底），用于设置页预览陈列。
      注意：始终返回新数组，确保 watch 能可靠感知「新增/删除/激活变化」后重新加载缩略图。 */
  const customPaths = computed<string[]>(() => {
    const list = [...(config.value.customPaths ?? [])]
    const active = config.value.customPath
    if (active && !list.includes(active)) list.unshift(active)
    return list
  })
  /** 各自定义图的小尺寸缩略图 data URL（key=原图绝对路径；几 KB 级，全部驻留内存用于设置页陈列） */
  const customThumbs = ref<Record<string, string>>({})
  /** 当前激活自定义图的完整 data URL（仅加载这一张，切换时重新加载；其余大图不进内存） */
  const activeFullDataUrl = ref('')
  /** 缩略图全量加载请求序号：集合快速变化时丢弃过期的全量结果，防止旧请求覆盖新状态 */
  let thumbsLoadSeq = 0
  /** 激活图加载请求序号：快速连续切换背景时丢弃过期结果，防止旧图覆盖新图 */
  let activeLoadSeq = 0

  /** 解析 preset / none 形态的直连 url（不触发 IPC） */
  function resolveStaticUrl(cfg: BackgroundConfig): string {
    if (cfg.kind === 'preset') {
      return PRESET_BACKGROUNDS.find((p) => p.id === cfg.presetId)?.url ?? ''
    }
    return ''
  }

  /** 当前应渲染为背景图的 URL：custom 用激活图的完整 data URL；preset 用 http 资源 URL；none 为空字符串。
      该值由 AppLayout 渲染为铺底 <img>，规避把大 base64 塞进 CSS background-image 时被 Chromium 静默丢弃。 */
  const bgUrl = computed(() => {
    if (config.value.kind === 'custom') return config.value.customPath ? activeFullDataUrl.value : ''
    return resolveStaticUrl(config.value)
  })

  /** 把当前背景状态同步到 DOM：html 根 data-bg = enabled | none 驱动面板半透明；--card-alpha 联动滑杆不透明度。
      注意：此函数只负责「同步开关与透明度」，背景本体交给 AppLayout 的 <img :src="bgUrl"> 渲染，不再经 CSS --bg-image。 */
  function applyBackground(): void {
    document.documentElement.setAttribute('data-bg', bgUrl.value ? 'enabled' : 'none')
    const alpha = Math.min(OPACITY_MAX, Math.max(OPACITY_MIN, config.value.opacity ?? OPACITY_DEFAULT))
    document.documentElement.style.setProperty('--card-alpha', alpha.toString())
  }

  /** 批量读回所有自定义背景的小缩略图为 data URL（主进程按原图懒生成，几 KB 级）。
      写入 customThumbs，设置页预览框据此展示。缩略图生成失败（如 SVG 解码不了）时回退读原图——此类图通常很小。 */
  async function loadCustomThumbs(paths: string[]): Promise<void> {
    const seq = ++thumbsLoadSeq
    const next: Record<string, string> = {}
    for (const p of paths) {
      if (!p) continue
      try {
        const data = await window.electronAPI.readBackgroundThumb(p)
        if (data) {
          next[p] = data
        } else {
          // 回退：读原图作缩略（原生图解码失败的 SVG 等，体积通常很小）
          const res = await window.electronAPI.readFileContent(p)
          if (res?.isImage && res.content) next[p] = res.content
        }
      } catch {
        // 读不到（文件被删等）：跳过，预览框回落纯色
      }
    }
    // 期间集合又变化过：丢弃过期全量结果，由最新一次请求接管
    if (seq !== thumbsLoadSeq) return
    customThumbs.value = next
  }

  /** 按需加载当前激活自定义图的完整 data URL：先清空旧图（避免切换瞬间短暂显示上一张），再异步读回。
      切换背景时重入本函数，其余自定义图不加载完整数据，控制内存占用。 */
  async function loadActiveFull(path: string): Promise<void> {
    const seq = ++activeLoadSeq
    activeFullDataUrl.value = ''
    if (!path) return
    try {
      const res = await window.electronAPI.readFileContent(path)
      // 期间又切换了背景：丢弃过期结果，避免旧图覆盖新激活图
      if (seq !== activeLoadSeq) return
      if (res?.isImage && res.content) activeFullDataUrl.value = res.content
    } catch {
      // 读不到（文件被删等）：保持纯色
    }
  }

  // 初始化：从 localStorage 读取并应用
  try {
    const stored = localStorage.getItem(BACKGROUND_STORAGE_KEY)
    if (stored) {
      const parsed = JSON.parse(stored)
      if (isBackgroundConfig(parsed)) config.value = parsed
    }
  } catch {
    // 解析失败回退默认
  }
  // 兼容早期配置：无 opacity 字段时补默认值，保证设置页滑杆初始有值
  if (config.value.opacity == null) config.value.opacity = OPACITY_DEFAULT
  // 旧配置只有 customPath 没有 customPaths：迁移为单元素列表，保证多图陈列可见
  if (config.value.customPath && !config.value.customPaths) {
    config.value.customPaths = [config.value.customPath]
  }

  // 自定义图路径集合变化（含启动恢复、新增、删除）-> 批量读回小缩略图（immediate 覆盖启动恢复）。
  // 用内容比较跳过 useNone/usePreset 等「路径未变但 config 整体替换」触发的无谓重载。
  watch(
    customPaths,
    (paths, prev) => {
      if (prev && paths.join('\n') === prev.join('\n')) return
      void loadCustomThumbs(paths)
    },
    { immediate: true }
  )

  // 激活原图路径变化 -> 只按需加载当前激活图的完整 data URL（immediate 覆盖启动恢复）
  watch(
    () => config.value.customPath,
    (path) => {
      void loadActiveFull(path ?? '')
    },
    { immediate: true }
  )

  // 背景 url 变化（激活图加载完成 / kind 切换 / 清空）-> 同步 data-bg 开关（<img> 由 AppLayout 通过 bgUrl 渲染）
  watch(bgUrl, () => applyBackground())

  // 面板不透明度变化 -> 同步 --card-alpha（与背景 url 解耦：setOpacity 单独走此 watch）
  watch(() => config.value.opacity, () => applyBackground())

  // 配置变化：仅持久化（DOM 同步由上面两个 watch 按职责负责，避免同一 tick 重复调用 applyBackground）
  watch(
    config,
    () => {
      try {
        localStorage.setItem(BACKGROUND_STORAGE_KEY, JSON.stringify(config.value))
      } catch {
        // localStorage 满等写入失败时降级：本次不持久化，但 DOM 仍生效（重启后回退）
      }
    },
    { deep: true }
  )

  void applyBackground()

  // 启动对账：localStorage 里存的是自定义背景的绝对路径，文件可能被外部删除（含整个 ~/.yuemoagent 目录被清掉）。
  // 这里经 IPC 批量核验磁盘，剔除已不存在的路径，避免设置页出现空白的自定义背景残影（且文件缺失时 UI 删除也会失败，
  // 残留框无法清理）。若当前激活图已失效：回退到最后一张有效图，全部失效则回纯色——与 removeCustom 的「删激活图自动回退」语义一致。
  async function reconcileWithDisk(): Promise<void> {
    const paths = [...new Set([...(config.value.customPaths ?? []), config.value.customPath].filter((p): p is string => !!p))]
    if (paths.length === 0) return
    let existing: string[]
    try {
      existing = await window.electronAPI.pathsExist(paths)
    } catch {
      // IPC 异常时放弃对账，保持现状，避免误删用户配置
      return
    }
    const existingSet = new Set(existing)
    const remaining = paths.filter((p) => existingSet.has(p))
    if (remaining.length === paths.length) return
    let kind: BackgroundKind = config.value.kind
    let customPath = config.value.customPath
    if (kind === 'custom' && customPath && !existingSet.has(customPath)) {
      customPath = remaining.length ? remaining[remaining.length - 1] : undefined
      if (!customPath) kind = 'none'
    }
    // 赋值触发 config 深监听，自动持久化剔重后的配置到 localStorage
    config.value = {
      kind,
      presetId: config.value.presetId,
      customPath,
      customPaths: remaining.length ? remaining : undefined,
      opacity: config.value.opacity ?? OPACITY_DEFAULT
    }
  }
  void reconcileWithDisk()

  // 切换为纯色背景（保留历史自定义图路径集合与不透明度，便于用户再次选择）
  function useNone(): void {
    config.value = {
      kind: 'none',
      customPath: config.value.customPath,
      customPaths: config.value.customPaths,
      opacity: config.value.opacity ?? OPACITY_DEFAULT
    }
  }

  /** 切换为内置预设（presetId 非法时忽略；保留自定义图路径集合与不透明度） */
  function usePreset(id: string): void {
    if (!PRESET_BACKGROUNDS.some((p) => p.id === id)) return
    config.value = {
      kind: 'preset',
      presetId: id,
      customPath: config.value.customPath,
      customPaths: config.value.customPaths,
      opacity: config.value.opacity ?? OPACITY_DEFAULT
    }
  }

  /** 切换为本地自定义图并登记到集合（去重；SaveBackground 已把原图写盘并返回绝对路径 originalPath）。
      构造全新数组而非原地 push，保证 customPaths computed 每次返回新引用、watch 可靠触发缩略图加载。 */
  function useCustom(originalPath: string): void {
    const list = [...(config.value.customPaths ?? [])]
    if (!list.includes(originalPath)) list.push(originalPath)
    config.value = {
      kind: 'custom',
      customPath: originalPath,
      customPaths: list,
      opacity: config.value.opacity ?? OPACITY_DEFAULT
    }
  }

  /** 从集合移除指定自定义图（主进程删除文件及缩略图由调用方完成）。若删除的是当前激活图：
      回退到最后一张；集合空则回纯色。 */
  function removeCustom(customPath: string): void {
    const list = (config.value.customPaths ?? []).filter((p) => p !== customPath)
    let kind: BackgroundKind = config.value.kind
    let active = config.value.customPath
    if (config.value.customPath === customPath) {
      const nextActive = list.length ? list[list.length - 1] : undefined
      if (nextActive) {
        kind = 'custom'
        active = nextActive
      } else {
        kind = 'none'
        active = undefined
      }
    }
    config.value = {
      kind,
      customPath: active,
      customPaths: list.length ? list : undefined,
      opacity: config.value.opacity ?? OPACITY_DEFAULT
    }
  }

  /** 设置面板不透明度（0.4~1.0，越界夹紧），随 config 深监听实时写入 --card-alpha */
  function setOpacity(value: number): void {
    const clamped = Math.min(OPACITY_MAX, Math.max(OPACITY_MIN, value))
    config.value.opacity = clamped
  }

  /** 当前是否已启用任何背景图（驱动设置页是否有"取消背景"可用） */
  const isActive = () => config.value.kind !== 'none'

  return {
    config,
    customPaths,
    customThumbs,
    activeFullDataUrl,
    bgUrl,
    useNone,
    usePreset,
    useCustom,
    removeCustom,
    setOpacity,
    isActive,
    /** 运行期对账入口：设置页外观 tab 显示时调用，清理被外部删除的自定义背景残留路径 */
    reconcileWithDisk
  }
})