/**
 * Shiki 高亮 Web Worker：把语法高亮从主线程挪到 Worker，避免大代码块同步阻塞 UI
 * （点击/滚动/输入无响应）。主线程只做消息转发与结果缓存。
 *
 * 关键点：Shiki 4 默认的 createHighlighter 走 Oniguruma + WASM 引擎，WASM 在 Worker 内
 * 加载繁琐；这里显式指定纯 JS 正则引擎（createJavaScriptRegexEngine），无需 WASM、无需 DOM，
 * Worker 内可直接运行。
 *
 * 协议：主线程 post { id, code, lang }，本 Worker 返回 { id, html | null }。
 */
import {
  createHighlighter,
  createJavaScriptRegexEngine,
  defaultJavaScriptRegexConstructor
} from 'shiki'

/** 常用语言列表，覆盖 AI 编程助手常见输出（与旧主线程实现保持一致） */
const LANGUAGES = [
  'javascript', 'typescript', 'jsx', 'tsx',
  'python', 'java', 'go', 'rust', 'c', 'cpp', 'csharp',
  'php', 'ruby', 'swift', 'kotlin',
  'sql', 'bash', 'shell', 'powershell',
  'json', 'yaml', 'xml', 'html', 'css', 'scss',
  'vue', 'svelte',
  'markdown', 'dockerfile', 'toml', 'ini', 'diff',
  'plaintext'
]

/** createHighlighter 返回的已就绪高亮器类型 */
type Highlighter = Awaited<ReturnType<typeof createHighlighter>>

/** 高亮器单例（懒初始化，首个请求到达时才创建，避免启动即常驻初始化成本） */
let highlighterPromise: Promise<Highlighter> | null = null

function getHighlighter(): Promise<Highlighter> {
  if (!highlighterPromise) {
    highlighterPromise = createHighlighter({
      themes: ['github-dark'],
      langs: LANGUAGES,
      engine: createJavaScriptRegexEngine({ regexConstructor: defaultJavaScriptRegexConstructor })
    })
  }
  return highlighterPromise
}

/** 主线程 → Worker 的请求载荷 */
interface HighlightRequest {
  id: number
  code: string
  lang: string
}

/**
 * Worker 执行上下文。tsconfig.web.json 只含 DOM lib（无 WebWorker lib），
 * 此处把 Window 强制收窄为最小 Worker 接口，避免类型歧义。
 */
const ctx = self as unknown as {
  onmessage: ((e: MessageEvent<HighlightRequest>) => void) | null
  postMessage: (msg: unknown) => void
}

ctx.onmessage = (e: MessageEvent<HighlightRequest>): void => {
  const { id, code, lang } = e.data
  getHighlighter()
    .then((hl) => {
      try {
        const html = hl.codeToHtml(code, { lang, theme: 'github-dark' })
        ctx.postMessage({ id, html })
      } catch {
        // 语言未加载，降级为 plaintext
        try {
          const html = hl.codeToHtml(code, { lang: 'plaintext', theme: 'github-dark' })
          ctx.postMessage({ id, html })
        } catch {
          ctx.postMessage({ id, html: null })
        }
      }
    })
    .catch(() => {
      ctx.postMessage({ id, html: null })
    })
}

export {}