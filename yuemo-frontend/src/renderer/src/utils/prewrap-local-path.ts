/**
 * 本地路径预处理：把正文中的本地文件路径（绝对路径 / file:/// / 相对路径+行号）转换为显式 markdown 链接。
 *
 * 为什么用「预处理」而非 markdown-it inline 规则：路径中的反斜杠是 markdown 的 escape/终止符，
 * text 规则会先消费路径导致 inline 规则拿不到干净起点（此前 before('link') / before('text')
 * 两种锚点方案均失败）。预处理在 markdown-it 解析之前对原始字符串动手，天然规避该问题。
 *
 * 产物链接统一用内部协议 `yfm:` 承载本地路径（含行号），理由：
 *   - markdown-it 只负责生成 <a href="yfm:...">，不把它当普通 URL 打开
 *   - 渲染后用 JS 拦截点击，从 href 解码出本地路径交给文件预览打开
 *   - 避免使用 file:/// 裸协议导致的 DOMPurify / 浏览器安全限制
 *
 * 保护策略（防止误伤其他 markdown 语法 / 链接性内容）：
 *   1. 围栏代码块（```/~~~）替换为占位符，不参与转换
 *   2. 已存在的 markdown 链接 [label](dest) 不转换（避免嵌套链接导致渲染失败）
 *   3. 行内代码 `...`：若内部即为纯本地路径则转成链接（LLM 常把路径写成 `` `...` ``），
 *      否则原样保留为占位符，不误转真实代码
 *   4. 路径前后边界在回调里校验，避免把 https://、版本号、已有链接内部当本地路径
 *   5. 路径后紧贴中文标点等正文内容时，裁剪误吞的尾部（不丢原文语义）
 *
 * 边界校验规则（对每个粗匹配到的候选路径）：
 *   前置字符不能是 单词/点/连字符/中括号/圆括号/反引号（已有链接、版本号、代码）；
 *   前置 `/` 拒绝（URL 双斜线等）；前置 `:` 仅当候选是 Windows 盘符（D:...）才放行，
 *   否则 https:// 之类会被 `/:`-前置切开误判。
 *
 * ponytail: 用占位符+替换实现「保护」，天花板是未闭合反引号、跨行内代码、中文文件名
 * 紧贴正文无分隔等罕见场景可能误判，agent 输出中极少出现，可接受。
 */

/** 需要原样保护、不参与路径转换的片段（代码块、行内代码、已有链接/图片） */
const PROTECT_RE =
  /`{3,}[\s\S]*?`{3,}|~{3,}[\s\S]*?~{3,}|`[^`\n]*`|!?\[[^\n\[\]]*\]\([^)\n]*\)/g

/** 占位符边界（控制字符，正常文本几乎不会出现） */
const PLACE = '\u0000'
const PLACE_IDX = '\u0001'

/**
 * 本地路径粗匹配（边界在回调里判定）：
 *   file:/// 前缀 / Windows 盘符 / POSIX 绝对 / 相对路径(含分隔符,尾段带扩展名,可带行号)
 * 相对路径不带行号也被收集：存在性校验（collectLocalPaths + existing 过滤）兜底防误判，
 * 不存在则保持纯文本不改链接。
 *
 * 路径「段」允许字符：word + 中文 + . - + 中英文逗号。中文逗号（，）是 LLM 生成描述性中
 * 文文件名（如「20260817-150503-美人鱼，画质精美...png」）的合法部分，不能当分隔符裁剪，
 * 否则含中文/逗号的路径会匹配不到（与 isPathLike 口径一致）。
 */
const CAND_RE =
  /(file:\/\/\/[^\s，。；：、（）《》【】“”‘’…·—～~]*|[a-zA-Z]:[\\/][^\s，。；：、（）《》【】“”‘’…·—～~]*|\/[^\s，。；：、（）《》【】“”‘’…·—～~]+|(?:[\w\u4e00-\u9fa5.,，-]+[\\/])+[\w\u4e00-\u9fa5.,，-]+\.\w+(?::\d+)?|[\w.\\/]+?\.[a-zA-Z][\w]*:\d+)/gm

/** 候选路径可接受的精确类型前缀（排除 catch-all 的 POSIX 分支） */
function isDrivePath(p: string): boolean {
  return /^[a-zA-Z]:[\\/]/.test(p)
}

/**
 * 判断一段字符串是否为「纯本地路径」（用于行内代码 `...` 内的路径转链接）。
 * 只放行明确是路径的形态，避免把 `/1:1` 这类比率或命令当路径：
 *   - Windows 盘符 / file:/// 前缀：非空即成
 *   - POSIX 绝对：要求带扩展名（/tmp/x.png），排除裸斜杠与比率
 *   - 相对路径 + 行号
 */
function isPathLike(t: string): boolean {
  if (/^(?:[a-zA-Z]:[\\/]|file:\/\/\/)/.test(t)) return true
  if (/^\/[\w./-]+\.\w+$/.test(t)) return true
  // 含分隔符的相对路径（尾段带扩展名，可带 :行号）：.yuemoagent/.../x.png、./美人鱼，画质精美.png、dir\f.ts:5、../../x.ts
  if (/^(?:[\w\u4e00-\u9fa5.,，-]+[\\/])+[\w\u4e00-\u9fa5.,，-]+\.\w+(?::\d+)?$/.test(t)) return true
  return /^[\w.\\/]+?\.[a-zA-Z]\w*:\d+$/.test(t)
}

/**
 * 从一段本地路径解析出「本地位置 + 可选行号」。
 * - 剥离 file:/// 前缀并统一反斜杠为 /（file:/// 之后必然是绝对路径，无需再补 /）
 * - 拆分 path:line（相对路径/盘符路径常用形态），Windows 盘符的冒号不走 line 分支
 */
function locate(p: string): { loc: string; line: string } {
  const trimmed = p.replace(/[\s，。；：、（）《》【】“”‘’…·—～~]+$/, '')
  let base = trimmed
  let line = ''
  const lm = /^(.*?):(\d+)$/.exec(trimmed)
  if (lm && !trimmed.startsWith('file:')) {
    base = lm[1]
    line = lm[2]
  }
  let loc = base
  if (loc.startsWith('file://')) {
    loc = loc.replace(/^file:\/\/\//, '').replace(/\\/g, '/')
  }
  return { loc, line }
}

/** 生成 yfm: 协议的 href 载荷（本地路径 + 可选行号） */
function yfmHref(loc: string, line: string): string {
  const payload = line ? `${line}|${loc}` : loc
  return 'yfm:' + encodeURIComponent(payload)
}

/**
 * 判断 markdown 链接/图片的目标是否为本地路径（file:/// 前缀 / Windows 盘符 / POSIX 绝对）。
 * 用于把「LLM 包进 []() 语法且目标是本地文件」的链接改写为可点击的 yfm 链接，
 * 因为 markdown-it 默认拒绝 file: scheme，原样保留会导致整段链接退化为纯文本。
 */
function isLocalDest(dest: string): boolean {
  return /^(file:\/\/\/|[a-zA-Z]:[\\/]|\/)/.test(dest.trim())
}

/**
 * 解析候选路径为「绝对路径」（供存在性判断与收集绝对值）。
 * - 盘符 / POSIX 绝对 / file:/// 剥离后天然绝对，直接返回
 * - 相对路径（CAND_RE 只匹配「相对路径+行号」形态）结合 cwd 拼接；无 cwd 返回 null
 */
function absOf(raw: string, cwd: string | undefined): string | null {
  const { loc } = locate(raw)
  if (/^[a-zA-Z]:[\\/]/.test(loc) || loc.startsWith('/')) return loc
  if (!cwd) return null
  return cwd.replace(/[\\/]+$/, '') + '/' + loc
}

/** 候选路径是否通过边界校验（可被当作本地路径）——供 prewrap 与 collect 共用，保证口径一致 */
function isCandidate(p: string, prev: string, next: string): boolean {
  // 前置：单词/点/连字符/中括号/圆括号/反引号 → 版本号、已有链接、代码内部
  if (prev && /[\w.\-\[\]()`]/.test(prev)) return false
  // 前置 `/`：URL 双斜线等
  if (prev === '/') return false
  // 前置 `:`：仅 Windows 盘符放行，避免 https:// 被切开
  if (prev === ':' && !isDrivePath(p)) return false
  // POSIX（/ 开头）：必须是「含扩展名的文件路径」，避免 /金属、/场景/背景 这类斜杠分隔词被误转
  if (p.startsWith('/') && !/\.[a-zA-Z0-9]+(?::\d+)?$/.test(p.trim())) return false
  // 尾随：单词/点/连字符 → 拒绝（防误吞正文单词）
  if (next && /[\w.\-]/.test(next)) return false
  return true
}

/** 把一段路径转换为 yfm: 链接文本（保留原始路径作为展示文本） */
function toLink(raw: string): string {
  const { loc, line } = locate(raw)
  // 展示文本直接取 locate 返回的 loc（已剥离 file:/// 前缀与行号），再拼接行号，避免重复。
  // 否则取原始 raw（已含行号）再拼 :line，会把 generate.mjs:45 渲染成 generate.mjs:45:45。
  // 反斜杠是 markdown 转义符，label 里需双写 \\ 才能在渲染后还原成单个 \（否则 \. 会被吞成 .，
  // 导致路径链接文本残缺）。href 载荷仍用原始单反斜杠路径，点击解码不受影响。
  const labelBase = loc + (line ? ':' + line : '')
  const label = labelBase.replace(/\\/g, '\\\\')
  return `[${label}](${yfmHref(loc, line)})`
}

/**
 * 权威源 basename 兜底专用链接：label 保持正文原样（通常是纯文件名，如 `a.png`），
 * href 指向权威源解析出的完整路径（桌面端点击直接打开真实文件）。
 * @param label 展示文本（正文里的原文件名）
 * @param target 权威源解析后的绝对路径
 */
function toLinkTargeted(label: string, target: string): string {
  const safeLabel = label.replace(/\\/g, '\\\\')
  const { loc, line } = locate(target)
  return `[${safeLabel}](${yfmHref(loc, line)})`
}

/** 从路径取文件名（basename，去尾部路径分隔符后取最后一段） */
function basename(p: string): string {
  const clean = p.replace(/[\\/]+$/, '')
  const idx = Math.max(clean.lastIndexOf('/'), clean.lastIndexOf('\\'))
  return idx >= 0 ? clean.slice(idx + 1) : clean
}

/** prewrap 可选入参：对路径做「存在性过滤」 */
export interface PrewrapOptions {
  /** 当前工作区目录（相对路径的解析基准，同点击时 resolveFilePath 口径） */
  cwd: string
  /** 已确认存在的绝对路径集合；仅命中集合内路径才转超链接，否则保持纯文本 */
  existing: Set<string>
  /**
   * 权威源路径集合（工具真实产出/返回的路径，相对或绝对，去重）。
   *
   * 相对路径（如 Glob 返回的 `.yuemoagent/.../a.png`）由调用方先结合 cwd 解析为绝对路径并入 existing；
   * 本集合还提供 <b>basename 兜底</b>：正文里只有文件名（如 `a.png`）而无路径时，若权威源中存在同名文件，
   * 也转成指向权威源完整路径的链接——LLM 常直接引用工具输出里的文件名。
   */
  knownPaths?: Set<string>
}

/**
 * 将 markdown 正文中的本地路径转成可点击链接。
 * 输出的 markdown 里，链接的 href 全部为 `yfm:` 协议，由前端渲染层拦截并打开文件预览。
 *
 * 存在性过滤：传 opts 时仅当候选路径解析后的绝对路径落在 existing 集合内才转链接，
 * 未命中（不存在）的保持纯文本可读。不传 opts 保持旧行为（一律转链接）。
 */
export function prewrapLocalPaths(text: string, opts?: PrewrapOptions): string {
  const cwd = opts?.cwd
  const existing = opts?.existing
  const knownPaths = opts?.knownPaths
  // 权威源 basename 索引（basename → 权威源原始路径），供正文单文件名兜底匹配
  const knownBase = new Map<string, string>()
  if (knownPaths) {
    for (const k of knownPaths) {
      const b = basename(k)
      if (b && !knownBase.has(b)) knownBase.set(b, k)
    }
  }
  // 传了 existing 才做存在性过滤；未命中→直接跳过转链接（保持纯文本）。权威源 basename 命中→不 skip。
  const shouldSkip = (raw: string): boolean => {
    if (existing && existing.has(absOf(raw, cwd) ?? '')) return false
    if (knownBase.size > 0 && knownBase.has(basename(raw))) return false
    return !!existing
  }
  // ① 保护不该转换的片段（围栏代码块 / 已有链接/图片），行内代码若为纯本地路径则直接转链接，
  //    其余行内代码/多行代码替换为占位符避免误转
  const store: string[] = []
  let i = 0
  const protectedText = text.replace(PROTECT_RE, (m) => {
    // 围栏代码块（```/~~~）：若整体是「一行纯路径」或「多行每行都是纯路径」（LLM 常把输出文件路径列表
    // 放进 ``` ``` 块里，用户期望每行都能直接点开），则逐行转链接；含命令/脚本的代码块仍整体保护避免误转。
    if (/^(`{3,}|~{3,})/.test(m)) {
      const fenced = /^(`{3,}|~{3,})[^\n]*\n?([\s\S]*?)\n?\1$/.exec(m)
      const body = fenced ? fenced[2].trim() : ''
      if (body) {
        const lines = body.split('\n').map((l) => l.trim())
        // 每行都是纯路径（isPathLike）或「仅文件名且命中权威源 basename」，且未被存在性过滤跳过
        // → 整块逐行转链接。行间用空行（\n\n）分隔，确保每个链接独立成段（硬换行依赖 <br> 样式，空行分隔更稳）。
        const pathLines = lines.map((l) => (l && isPathLike(l) && !shouldSkip(l)) || (!isPathLike(l) && knownBase.has(basename(l))) ? l : null)
        if (lines.length > 0 && pathLines.every((l) => l !== null && l !== '')) {
          // 纯路径行用 toLink；命中权威源 basename 的纯文件名行用 toLinkTargeted（label 保持文件名，href 用完整路径）。
          // 行间用空行（\n\n）分隔而非硬换行（  \n）：多行代码块被剥成普通文本后，段落内硬换行依赖 <br> 样式，
          // 空行分隔确保每个链接独立成段，换行稳定可靠（用户反馈链接换行被压缩的根因）。
          return lines
            .map((l) =>
              knownBase.has(basename(l))
                ? toLinkTargeted(l, resolveTarget(l, knownBase, cwd))
                : toLink(l)
            )
            .join('\n\n')
        }
      }
      store.push(m)
      return PLACE + i++ + PLACE_IDX
    }
    const inline = /^`([^`\n]*)`$/.exec(m)
    if (inline && (isPathLike(inline[1]) || (knownBase.size > 0 && knownBase.has(inline[1])))) {
      // 反引号包住的即是路径本身 → 转成可点击链接（LLM 常把文件路径写成 `...`）；
      // 中文/含逗号文件名 isPathLike 不识别，但命中权威源 basename 时同样转（label 保持文件名，href 用权威源完整路径）。
      if (!shouldSkip(inline[1])) {
        const raw = inline[1]
        return knownBase.has(basename(raw))
          ? toLinkTargeted(raw, resolveTarget(raw, knownBase, cwd))
          : toLink(raw)
      }
      store.push(m)
      return PLACE + i++ + PLACE_IDX
    }
    // 已有 markdown 链接（非图片）[label](dest)，若目标是本地路径则改写为 yfm 链接：
    // markdown-it 默认拒绝 file: scheme（validateLink 仅放行 http/https/ftp/mailto 等），
    // 原样保留 [..](file:///..) 会导致整段链接退化为纯文本；盘符目标里的 \. 也会被 markdown
    // 反向转义吃掉前导反斜杠。改写后既能点击、路径也正确。
    if (!m.startsWith('![')) {
      const link = /^\[([^\n\[\]]*)\]\(([^)\n]*)\)$/.exec(m)
      if (link && isLocalDest(link[2]) && !shouldSkip(link[2])) {
        const { loc, line } = locate(link[2])
        return `[${link[1]}](${yfmHref(loc, line)})`
      }
    }
    store.push(m)
    return PLACE + i++ + PLACE_IDX
  })

  // ② 在非保护文本中转换本地路径，边界在回调里校验
  const transformed = protectedText.replace(CAND_RE, (m, path, off, full) => {
    const prev = off > 0 ? full[off - 1] : ''
    const next = full[off + m.length]
    if (!isCandidate(m, prev, next)) return m
    if (shouldSkip(m)) return m
    return toLink(resolveTarget(m, knownBase, cwd))
  })

  // ③ 还原受保护片段
  const restored = transformed.replace(
    new RegExp(PLACE + '(\\d+)' + PLACE_IDX, 'g'),
    (_m, n) => store[Number(n)]
  )

  // ④ 权威源 basename 兜底：正文里孤立的文件名（如 a.png / 美人鱼，画质精美.png）若命中权威源 basename → 转链接。
  //    只在 provided knownPaths 时启用，避免把正文里的普通单词误转。
  //    文件名可能含中文/中文逗号（LLM 生成图片的描述性文件名），basename 用「非空白、非路径分隔符」匹配，
  //    <b>不能排除中文逗号</b>（否则含逗号的中文文件名会被截断，与后端 LarkFileRefResolver 同坑）。
  //    LLM 常用反引号 `` `xxx.png` `` 包裹文件名（行内代码），此时必须连同反引号一起替换为链接——
  //    反引号内是行内代码，markdown 不渲染内部链接；只替换文件名会残留反引号导致链接无法显示。
  if (knownBase.size === 0) return restored
  return restored.replace(
    // 孤立文件名：前置为非路径字符（单词/点/斜杠/连字符之外，空格/标点/反引号都可作边界），
    // 文件名本身允许中文与中文逗号（LLM 图片描述名），可被可选反引号包裹（行内代码）→ 一并剥离。
    /(^|[^\w./-])(?:`)?([^\\/\s`]+\.\w+)(?:`)?(?=$|[^\w./-])/g,
    (m, lead, name) => {
      const hit = knownBase.get(name)
      if (!hit) return m
      const target = /^[a-zA-Z]:[\\/]/.test(hit) || hit.startsWith('/') ? hit : absOf(hit, cwd)
      if (!target) return m
      return `${lead}[${name}](${yfmHref(target, '')})`
    }
  )
}

/**
 * 解析「正文候选」为链接目标路径：
 * - 命中权威源 basename → 用权威源完整路径（相对则结合 cwd 转绝对，桌面端点击直接可用）
 * - 未命中 → 原样返回（由调用方后续 toLink）
 */
function resolveTarget(raw: string, knownBase: Map<string, string>, cwd: string | undefined): string {
  const hit = knownBase.get(basename(raw))
  if (!hit) return raw
  if (/^[a-zA-Z]:[\\/]/.test(hit) || hit.startsWith('/')) return hit
  return absOf(hit, cwd) ?? hit
}

/**
 * 收集正文中「会被 prewrap 转成链接的本地路径」的绝对路径集合（去重）。
 * 供 MarkdownView 在消息稳定后批量校验存在性：把返回值交给 IPC pathsExist，
 * 再把结果作为 existing 喂回 prewrapLocalPaths，实现「存在才显示超链接」。
 *
 * 口径与 prewrapLocalPaths 保持一致（同一套正则/边界/保护逻辑），
 * 避免「校验到的路径」与「实际会转链接的路径」不一致。
 */
export function collectLocalPaths(text: string, cwd: string): string[] {
  const seen = new Set<string>()
  const add = (raw: string): void => {
    const abs = absOf(raw, cwd)
    if (abs) seen.add(abs)
  }
  // 与 prewrap 相同的保护遍历：fenced 单行/多行纯路径 / 行内代码路径 / 本地链接目标
  const protectedText = text.replace(PROTECT_RE, (m) => {
    if (/^(`{3,}|~{3,})/.test(m)) {
      const fenced = /^(`{3,}|~{3,})[^\n]*\n?([\s\S]*?)\n?\1$/.exec(m)
      const body = fenced ? fenced[2].trim() : ''
      if (body) {
        const lines = body.split('\n').map((l) => l.trim())
        // 每行都是纯路径 → 逐行收集（与 prewrap 的 fenced 逐行转链接口径一致，避免校验不到）
        if (lines.every((l) => l && isPathLike(l))) lines.forEach(add)
      }
    } else {
      const inline = /^`([^`\n]*)`$/.exec(m)
      if (inline && isPathLike(inline[1])) add(inline[1])
      if (!m.startsWith('![')) {
        const link = /^\[([^\n\[\]]*)\]\(([^)\n]*)\)$/.exec(m)
        if (link && isLocalDest(link[2])) add(link[2])
      }
    }
    return ''
  })
  protectedText.replace(CAND_RE, (m, _path, off, full) => {
    const prev = off > 0 ? full[off - 1] : ''
    const next = full[off + m.length]
    if (!isCandidate(m, prev, next)) return m
    add(m)
    return m
  })
  return [...seen]
}