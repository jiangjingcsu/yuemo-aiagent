<!--
  Markdown 渲染组件：使用 markdown-it 解析 + Shiki 高亮代码块
  - 代码块替换为 CodeBlock 组件（支持复制）
  - 链接在新窗口打开
  - 本地文件路径（绝对路径 / file:/// / 相对路径+行号）在解析前由 prewrapLocalPaths 转为
    yfm: 链接，渲染后点击在右边栏文件预览 tab 中打开（同 ContextPanel 文件列表点击行为）
-->
<script lang="ts">
/**
 * 模块级 markdown 渲染缓存（跨 MarkdownView 实例共享）。
 *
 * 用途：MessageItem 完成切换 / 历史重载等场景会重挂载 MarkdownView，此时 per-instance 的
 * stableCache 与 segments 全部失效 → 会全量重跑 md.parse/render + DOMPurify。这里用两层缓存：
 * 「prewrap 后的 content → 渲染后 HTML」和「渲染后 HTML → segments 解析结果」，同内容重挂载
 * 直接命中，跳过二次全量解析。
 *
 * 键的正确性：renderedHtmlCache 的键是 prewrapLocalPaths 之后、md.render 之前的 content，
 * 已隐式编码 content + existingRef + cwd 全部依赖（路径转链接结果变化 → 键变 → 自动失效，
 * 无需手动清缓存）。
 *
 * ponytail: 容量上限 + 先入先出淘汰，防止长会话缓存无限增长。markdown 内容多为一次性，
 * 命中主要发生在「同内容的最后一次重挂载」，收益即省去那一次全量解析。
 */
interface MarkdownSegment {
  type: 'html' | 'code' | 'mermaid'
  value: string
  language?: string
}

/** 渲染后 HTML 缓存（prewrap 后 content → 完整 HTML） */
const renderedHtmlCache = new Map<string, string>()
/** HTML → segments 解析结果缓存 */
const segmentsCache = new Map<string, MarkdownSegment[]>()
const RENDERED_CACHE_MAX = 20
const SEGMENTS_CACHE_MAX = 20

/** 写入 Map 并做容量上限淘汰（先入先出，移除最早插入的键） */
function cacheSet<T>(map: Map<string, T>, key: string, value: T, max: number): void {
  map.set(key, value)
  if (map.size > max) {
    const oldest = map.keys().next().value
    if (oldest !== undefined) map.delete(oldest)
  }
}
</script>

<script setup lang="ts">
import { computed, inject, ref, shallowRef, watch, onMounted, onUnmounted } from 'vue'
import MarkdownIt from 'markdown-it'
// KaTeX 数学公式渲染：@vscode/markdown-it-katex 解析 $$...$$ / $...$ 语法，katex CSS 提供字体与排版
import markdownItKatex from '@vscode/markdown-it-katex'
import 'katex/dist/katex.min.css'
import CodeBlock from './CodeBlock.vue'
import MermaidBlock from './MermaidBlock.vue'
// DOMPurify：v-html 前过滤 XSS，防止恶意 javascript: 链接等注入
import DOMPurify from 'dompurify'
// GFM 任务列表：- [x] / - [ ] 渲染为带复选框的列表项
import taskLists from 'markdown-it-task-lists'
import { useWorkspaceStore } from '@renderer/stores/workspace'
import { useFilePreviewStore } from '@renderer/stores/file-preview'
import { useSessionStore } from '@renderer/stores/session'
import { prewrapLocalPaths, collectLocalPaths } from '@renderer/utils/prewrap-local-path'
import { resolveLocalPath } from '@renderer/utils/resolveLocalPath'

/**
 * DOMPurify 允许的 URI scheme：在默认安全协议（http/file/mailto/tel 等）基础上额外放开
 * 内部的 yfm:（本地路径链接产物）。注意不可放行 javascript: 等危险协议。
 */
const ALLOWED_URI_REGEXP =
  /^(?:(?:(?:f|ht)tps?|file|yfm|mailto|tel|callto|cbt|sms|cid|xmpp):|[^a-z]|[a-z+.\-]+(?:[^a-z+.\-:]|$))/i

const props = defineProps<{
  content: string
}>()

/**
 * 流式渲染节流：SSE 高频 chunk 突发到达时，把 markdown 解析 + DOMPurify 清洗 + v-html
 * 这整条链路合并为按固定间隔批量执行，避免每个 chunk 都全量重跑（突发几十个 chunk 就是
 * 几十次全量 parse/render/sanitize，主线程被打满 → 界面卡住直到流结束才能恢复）。
 *
 * 尾随节流（trailing）：内容持续变化时每 THROTTLE_MS 渲染一次最新值；停止变化后最多
 * 再等一个间隔即刷出尾帧。静态内容（已完成消息）只触发一次，代价是打开时有 ~80ms 延迟，
 * 可接受。
 */
const THROTTLE_MS = 80
/** 实际参与渲染的内容（节流后的），避免直接追 props.content 的每个变更 */
const displayContent = ref(props.content)
let pendingContent: string | null = null
let throttleTimer: ReturnType<typeof setTimeout> | null = null

function flushDisplay(): void {
  throttleTimer = null
  if (pendingContent !== null) {
    displayContent.value = pendingContent
    pendingContent = null
  }
}

watch(
  () => props.content,
  (v) => {
    pendingContent = v
    if (throttleTimer) return
    // 批内其它 chunk 只会更新 pendingContent，定时器已挂起，到期统一 flush 最新值
    throttleTimer = setTimeout(flushDisplay, THROTTLE_MS)
  }
)

onUnmounted(() => {
  if (throttleTimer) {
    clearTimeout(throttleTimer)
    flushDisplay()
  }
})

/** markdown-it 实例（启用代码高亮占位） */
const md = new MarkdownIt({
  html: false,
  linkify: true,
  breaks: false,
  typographer: false,
  highlight(str: string, lang: string): string {
    // 用占位标记包裹代码块内容，渲染后由 Vue 模板替换为对应组件
    const codeEncoded = encodeURIComponent(str || '')
    // mermaid 代码块用独立占位符，由 MermaidBlock 组件动态渲染为 SVG
    if (lang === 'mermaid') {
      return `<mermaid-block-placeholder data-code="${codeEncoded}"></mermaid-block-placeholder>`
    }
    const langEncoded = encodeURIComponent(lang || '')
    return `<code-block-placeholder data-lang="${langEncoded}" data-code="${codeEncoded}"></code-block-placeholder>`
  }
})

// 关闭「无协议的裸域名自动链接」（fuzzyLink）。否则 linkify-it 会把 SKILL.md 这类文件名
// 误判成域名，生成 <a href="http://SKILL.md">（.md/.com 等是真实 TLD）。关闭后仅链接
// 协议化 URL（https://...）与邮件，裸文件名、裸域名保持纯文本。
;(md.linkify as { set(o: Record<string, unknown>): void }).set({ fuzzyLink: false })

// 启用 KaTeX 数学公式渲染，支持 $$...$$（块级）和 $...$（行内）语法
md.use(markdownItKatex)

// 启用 GFM 任务列表，- [x] / - [ ] 渲染为带复选框的列表项
md.use(taskLists)

/**
 * 给所有 markdown 链接添加 target="_blank" rel="noopener noreferrer"，
 * 让外部链接走 setWindowOpenHandler（已有逻辑用系统浏览器打开），避免在当前窗口导航。
 * 本地路径链接（href 为 yfm:，由 prewrapLocalPaths 生成）不加 target，标记 .file-link 类，
 * 由 JS 拦截点击转到文件预览，避免「新窗口打开本地路径」这类无意义行为。
 */
md.renderer.rules.link_open = (tokens, idx, options, _env, self) => {
  const token = tokens[idx]
  const href = token.attrGet('href')
  if (href?.startsWith('yfm:')) {
    token.attrSet('class', 'file-link')
    return self.renderToken(tokens, idx, options)
  }
  const targetIdx = token.attrIndex('target')
  if (targetIdx < 0) {
    token.attrPush(['target', '_blank'])
  } else {
    token.attrs![targetIdx][1] = '_blank'
  }
  const relIdx = token.attrIndex('rel')
  if (relIdx < 0) {
    token.attrPush(['rel', 'noopener noreferrer'])
  } else {
    token.attrs![relIdx][1] = 'noopener noreferrer'
  }
  return self.renderToken(tokens, idx, options)
}

const workspaceStore = useWorkspaceStore()
const filePreviewStore = useFilePreviewStore()
const sessionStore = useSessionStore()
const showRightSidebar = inject<() => void>('showRightSidebar', () => {})

/**
 * 路径存在性校验（「存在才显示为超链接」）：
 * - 流式期间路径保持纯文本（existing 集合为空 → prewrap 不转链接，零 IPC、零闪烁）；
 * - 消息稳定后一次性收集正文里的路径，批量 IPC stat，存在项并入 existing → 触发重渲染出超链接。
 * 结果按「绝对路径 → 是否存在」缓存，避免同路径重复 stat。
 * ponytail: 稳定判定用 600ms 空闲节流；existing 变化时清 stableCache 强制全量重渲染（此刻内容
 * 已稳定无高频 delta，代价可接受）。history 消息相对路径仍按当前 workspace cwd 解析（同点击逻辑）。
 */
const VERIFY_IDLE_MS = 600
/** 已确认存在的绝对路径集合（喂给 prewrapLocalPaths 决定是否转链接） */
const existingRef = shallowRef<Set<string>>(new Set())
/** 绝对路径 → 是否存在 的缓存（negative 也缓存；文本补全成完整路径会以新 key 重新校验） */
const cacheRef = shallowRef<Map<string, boolean>>(new Map())
let verifyTimer: ReturnType<typeof setTimeout> | null = null

function setsEqual(a: Set<string>, b: Set<string>): boolean {
  if (a.size !== b.size) return false
  for (const v of a) if (!b.has(v)) return false
  return true
}

/** 内容稳定后批量校验存在性 */
async function runVerify(): Promise<void> {
  const text = displayContent.value
  const cwd = workspaceStore.currentWorkspace?.cwd ?? ''
  const collected = collectLocalPaths(text, cwd)
  if (collected.length === 0) return
  // 权威源优先：工具真实产出/返回的路径（本会话内）解析为绝对路径后视为存在，免二次 stat。
  // 权威源可能是相对路径（Glob 的 structured.files），结合 cwd 解析后再与正文候选（绝对）匹配。
  const toolAbs = new Set<string>()
  for (const raw of sessionStore.currentToolOutputPaths) {
    const abs = resolveLocalPath(raw, cwd)
    if (abs) toolAbs.add(abs)
  }
  // 只查未缓存过且不在权威源内的路径
  const fresh = collected.filter((p) => !cacheRef.value.has(p) && !toolAbs.has(p))
  if (fresh.length > 0) {
    const exist = (await window.electronAPI?.pathsExist?.(fresh)) ?? []
    const nextCache = new Map(cacheRef.value)
    for (const p of fresh) nextCache.set(p, exist.includes(p))
    cacheRef.value = nextCache
  }
  const nextExisting = new Set<string>()
  for (const p of collected) {
    // 权威源命中或 stat 存在 → 转链接
    if (toolAbs.has(p) || cacheRef.value.get(p)) nextExisting.add(p)
  }
  if (setsEqual(existingRef.value, nextExisting)) return
  // 内容已稳定：清 stable HTML 缓存，强制整条消息全量重渲染（把已确认存在的路径转为链接）
  stableCache.tokenCount = 0
  stableCache.html = ''
  existingRef.value = nextExisting
}

function scheduleVerify(): void {
  if (verifyTimer) clearTimeout(verifyTimer)
  verifyTimer = setTimeout(runVerify, VERIFY_IDLE_MS)
}

// 内容每次更新（含流式 flush 引发的 displayContent 变化）都重置稳定定时器；稳定满 600ms 才校验
watch(displayContent, scheduleVerify)
// 工具权威源变化（本会话工具执行完成，产出/返回了新的文件路径）→ 重新校验正文候选路径
watch(() => sessionStore.currentToolOutputPaths, scheduleVerify)
onMounted(scheduleVerify)
onUnmounted(() => {
  if (verifyTimer) clearTimeout(verifyTimer)
})

/** 将文件路径解析为绝对路径（相对路径结合当前工作区 cwd 拼接） */
function resolveFilePath(filePath: string, cwd: string): string {
  // Windows 绝对路径（盘符开头）或 POSIX 绝对路径（/ 开头）直接返回
  if (/^[a-zA-Z]:[\\/]/.test(filePath) || filePath.startsWith('/')) {
    return filePath
  }
  return cwd.replace(/[\\/]+$/, '') + '/' + filePath
}

/**
 * markdown 点击处理：点击 .file-link（由 prewrapLocalPaths 生成的 yfm: 链接）时，
 * 从 href 解码出本地路径，在右边栏文件预览 tab 中打开。
 * 绝对路径（盘符 / POSIX / file:/// 剥离后）无需 cwd；相对路径需结合当前工作区 cwd 拼接。
 * ponytail: yfm 载荷用第一个「|」切分行号与路径，Windows 路径不含 | 故可行；行号解析失败
 * 时整体按无行号路径处理（file-preview.openFile 尚不支持跳行，行号仅保留为未来能力）。
 */
function handleMarkdownClick(event: MouseEvent): void {
  const target = event.target as HTMLElement
  const fileLink = target.closest('.file-link') as HTMLElement | null
  if (!fileLink) return
  event.preventDefault()
  const href = fileLink.getAttribute('href')
  if (!href?.startsWith('yfm:')) return
  // 解码出载荷：<行号>|<本地路径>（无行号时仅路径）
  const decoded = decodeURIComponent(href.replace(/^yfm:/, ''))
  const sep = decoded.indexOf('|')
  const filePath = sep >= 0 ? decoded.slice(sep + 1) : decoded
  const cwd = workspaceStore.currentWorkspace?.cwd
  const isAbsolute = /^[a-zA-Z]:[\\/]/.test(filePath) || filePath.startsWith('/')
  if (!isAbsolute && !cwd) return
  filePreviewStore.openFile(resolveFilePath(filePath, cwd || ''))
  showRightSidebar()
}

/**
 * 流式渲染缓存：stable 部分的 HTML 缓存，避免每个 delta 全量重解析。
 * 参考 Claude Code 的 StreamingMarkdown stable/unstable 双段切分思路。
 * ponytail: 用 tokenCount 做缓存 key，天花板是切换 session 时 tokenCount 碰巧相同会复用旧 HTML，
 * 但流式场景 content 只增不减，且切换 session 通常会 remount 组件清空缓存，风险可控。
 */
const stableCache = { tokenCount: 0, html: '' }

/**
 * 渲染后的 HTML，流式优化：
 * 将 tokens 按"最后一个完整块"为边界分为 stable/unstable 两段，
 * stable 段的 HTML 缓存复用，unstable 段每个 delta 重新渲染。
 */
const renderedHtml = computed<string>(() => {
  // 预处理：把正文中的本地路径转成 yfm: 显式链接，再交给 markdown-it 解析
  // 仅「已确认存在」的路径才转链接（existing），其余保持纯文本（详见 prewrap-local-path.ts）。
  // knownPaths 传入工具权威源：正文里只有文件名（无路径）时按权威源 basename 兜底转链接。
  const content = prewrapLocalPaths(displayContent.value, {
    cwd: workspaceStore.currentWorkspace?.cwd ?? '',
    existing: existingRef.value,
    knownPaths: sessionStore.currentToolOutputPaths
  })
  if (!content) {
    stableCache.tokenCount = 0
    stableCache.html = ''
    return ''
  }

  // 模块级缓存命中：重挂载实例（stableCache 为空）直接复用上次渲染结果，跳过 md.parse/render 全量解析
  const cachedHtml = renderedHtmlCache.get(content)
  if (cachedHtml !== undefined) return cachedHtml

  const env: Record<string, unknown> = {}
  const tokens = md.parse(content, env)

  // 按块级元素分组，找到最后一个完整块的结束位置作为 stable 边界
  let stableEnd = 0
  let i = 0
  while (i < tokens.length) {
    const token = tokens[i]
    if (token.type.endsWith('_open')) {
      // 块级 open/close 对：找到匹配的 close
      const closeType = token.type.replace('_open', '_close')
      let depth = 1
      let j = i + 1
      while (j < tokens.length && depth > 0) {
        if (tokens[j].type === token.type) depth++
        if (tokens[j].type === closeType) depth--
        j++
      }
      // depth===0 且后面还有 token → 这个块是 stable
      if (depth === 0 && j < tokens.length) {
        stableEnd = j
      }
      i = j
    } else {
      // 单 token 块级元素（fence, code_block, hr, math_block 等）
      if (i + 1 < tokens.length) {
        stableEnd = i + 1
      }
      i++
    }
  }

  // stable 边界未变 → 复用缓存，只渲染 unstable 段
  if (stableEnd > 0 && stableEnd === stableCache.tokenCount) {
    const unstableHtml = md.renderer.render(tokens.slice(stableEnd), md.options, env)
    const html = stableCache.html + unstableHtml
    // 增量路径的完整 HTML 同样入模块级缓存（键已编码 content+existingRef+cwd）
    cacheSet(renderedHtmlCache, content, html, RENDERED_CACHE_MAX)
    return html
  }

  // stable 边界变化或首次渲染 → 全量渲染并更新缓存
  const fullHtml = md.render(content)
  cacheSet(renderedHtmlCache, content, fullHtml, RENDERED_CACHE_MAX)
  if (stableEnd > 0) {
    stableCache.html = md.renderer.render(tokens.slice(0, stableEnd), md.options, env)
    stableCache.tokenCount = stableEnd
  } else {
    stableCache.html = ''
    stableCache.tokenCount = 0
  }
  return fullHtml
})

/**
 * 解析 HTML 中的代码块/mermaid 占位符，分割为段落数组
 * 每段为 { type: 'html', value } 或 { type: 'code', value, language } 或 { type: 'mermaid', value }
 */
const segments = computed<MarkdownSegment[]>(() => {
  const html = renderedHtml.value
  if (!html) return []
  // 模块级缓存命中：同 HTML 直接复用分段结果，跳过 DOMPurify + 占位符扫描
  const cached = segmentsCache.get(html)
  if (cached) return cached
  const result: MarkdownSegment[] = []
  const placeholder = /<(code-block-placeholder|mermaid-block-placeholder)[^>]*><\/\1>/
  let remaining = html
  let match: RegExpMatchArray | null
  while ((match = remaining.match(placeholder))) {
    if (match.index !== undefined && match.index > 0) {
      result.push({ type: 'html', value: DOMPurify.sanitize(remaining.slice(0, match.index), { ADD_ATTR: ['style'], ALLOWED_URI_REGEXP }) })
    }
    const tag = match[0]
    const codeMatch = tag.match(/data-code="([^"]*)"/)
    const code = codeMatch ? decodeURIComponent(codeMatch[1]) : ''
    if (tag.startsWith('<mermaid-block-placeholder')) {
      result.push({ type: 'mermaid', value: code })
    } else {
      const langMatch = tag.match(/data-lang="([^"]*)"/)
      const language = langMatch ? decodeURIComponent(langMatch[1]) : ''
      result.push({ type: 'code', value: code, language })
    }
    remaining = remaining.slice((match.index ?? 0) + tag.length)
  }
  if (remaining) {
    result.push({ type: 'html', value: DOMPurify.sanitize(remaining, { ADD_ATTR: ['style'], ALLOWED_URI_REGEXP }) })
  }
  cacheSet(segmentsCache, html, result, SEGMENTS_CACHE_MAX)
  return result
})
</script>

<template>
  <div class="markdown-body">
    <template v-for="(seg, i) in segments" :key="i">
      <CodeBlock
        v-if="seg.type === 'code'"
        :code="seg.value"
        :language="seg.language"
      />
      <MermaidBlock
        v-else-if="seg.type === 'mermaid'"
        :code="seg.value"
      />
      <div v-else v-html="seg.value" @click="handleMarkdownClick" />
    </template>
  </div>
</template>

<style scoped>
.markdown-body {
  font-size: var(--font-size-md);
  line-height: 1.7;
}

.markdown-body :deep(p) {
  margin: 0 0 var(--spacing-md);
}

.markdown-body :deep(p:last-child) {
  margin-bottom: 0;
}

.markdown-body :deep(h1),
.markdown-body :deep(h2),
.markdown-body :deep(h3),
.markdown-body :deep(h4),
.markdown-body :deep(h5),
.markdown-body :deep(h6) {
  margin: var(--spacing-lg) 0 var(--spacing-md);
  font-weight: 600;
  line-height: 1.3;
}

.markdown-body :deep(ul),
.markdown-body :deep(ol) {
  margin: 0 0 var(--spacing-md);
  padding-left: 1.6em;
}

.markdown-body :deep(li) {
  margin: var(--spacing-xs) 0;
}

.markdown-body :deep(code) {
  font-family: 'JetBrains Mono', 'Consolas', monospace;
  font-size: 0.9em;
  padding: 2px 5px;
  background-color: rgba(255, 255, 255, 0.08);
  border-radius: var(--radius-sm);
}

.markdown-body :deep(blockquote) {
  margin: 0 0 var(--spacing-md);
  padding: var(--spacing-xs) var(--spacing-md);
  border-left: 3px solid var(--color-primary);
  color: var(--text-secondary);
}

.markdown-body :deep(table) {
  border-collapse: collapse;
  margin: 0 0 var(--spacing-md);
}

.markdown-body :deep(th),
.markdown-body :deep(td) {
  border: 1px solid var(--border-color);
  padding: var(--spacing-sm) var(--spacing-md);
}

.markdown-body :deep(th) {
  background-color: var(--bg-elevated);
}

.markdown-body :deep(a) {
  color: var(--color-primary);
}

.markdown-body :deep(.file-link) {
  cursor: pointer;
  text-decoration: underline;
  text-underline-offset: 2px;
}

.markdown-body :deep(hr) {
  border: none;
  border-top: 1px solid var(--border-color);
  margin: var(--spacing-lg) 0;
}

/* GFM 任务列表：去除默认列表符号，复选框对齐文本 */
.markdown-body :deep(.contains-task-list) {
  list-style: none;
  padding-left: 0;
}

.markdown-body :deep(.task-list-item) {
  display: flex;
  align-items: flex-start;
}

.markdown-body :deep(.task-list-item input[type="checkbox"]) {
  margin-right: 0.5em;
  margin-top: 0.35em;
  accent-color: var(--color-primary);
}
</style>
