/**
 * Chip DOM 操作工具集（contenteditable 内 chip 节点的生成、识别、解析）。
 *
 * 设计说明：
 * - contenteditable 内不适合挂载 Vue 组件（挂载/卸载复杂，与原生编辑冲突）
 * - 直接使用原生 HTML 字符串，通过 Range.insertNode 插入 DOM 节点
 * - chip 节点通过 data-* 属性承载类型信息，序列化时由父组件解析为 MessagePart
 *
 * chip DOM 结构：
 * - skill/command：icon + name + scope 标签
 * ```html
 * <span contenteditable="false" data-chip-type="skill" data-chip-name="code-review" data-chip-source="project">
 *   <span class="chip-icon"><svg ...>...</svg></span>
 *   <span class="chip-name">code-review</span>
 *   <span class="chip-scope">项目</span>
 * </span>
 * ```
 * - file/directory：icon + rel 相对路径，kind/path/rel 承载路径信息
 * ```html
 * <span contenteditable="false" data-chip-type="file" data-kind="file" data-path="d:/w/src/Main.java" data-rel="src/Main.java">
 *   <span class="chip-icon"><svg ...>...</svg></span>
 *   <span class="chip-name">src/Main.java</span>
 * </span>
 * ```
 *
 * 图标说明：chip 内图标为内联 SVG 字符串（Ionicons，见 icons.ts），
 * stroke=currentColor 随 chip 主题色自动着色；contenteditable 内无法挂载 Vue 组件，
 * 故图标以内联字符串而非 NIcon 组件形式嵌入。
 */
import { REFERENCE_REGISTRY, type ReferenceType } from './registry'
import { SCOPE_LABEL } from './types'
import type { ResourceScope } from '@renderer/types/api'
import type {
  CommandMessagePart,
  FileMessagePart,
  MessagePart,
  SkillMessagePart,
  TextMessagePart
} from '@renderer/types/api'

/** chip 节点的根 CSS 类名（用于样式选择器） */
export const CHIP_ROOT_CLASS = 'command-chip'

/** chip 数据属性键名常量 */
const DATA_CHIP_TYPE = 'data-chip-type'
const DATA_CHIP_NAME = 'data-chip-name'
const DATA_CHIP_SOURCE = 'data-chip-source'
const DATA_CHIP_KIND = 'data-kind'
const DATA_CHIP_PATH = 'data-path'
const DATA_CHIP_REL = 'data-rel'

/** scope 标签的 NTag type 映射（用于内嵌 HTML 的 class） */
const SCOPE_TAG_CLASS: Record<ResourceScope, string> = {
  embedded: 'n-tag--info-type',
  global: 'n-tag--success-type',
  project: 'n-tag--warning-type'
}

/**
 * renderChipHTML 的载荷。
 * skill/command 使用 name/source；file/directory 使用 kind/path/rel。
 */
export interface ChipPayload {
  /** skill/command 名称 */
  name?: string
  /** skill/command 来源 */
  source?: ResourceScope
  /** file/directory 类型（file 或 directory） */
  kind?: 'file' | 'directory'
  /** 绝对路径（ground truth） */
  path?: string
  /** 相对 cwd 路径（显示用） */
  rel?: string
}

/**
 * 生成 chip 的 HTML 字符串。
 *
 * 用于在 contenteditable 中通过 Range.createContextualFragment 插入。
 * HTML 结构与 CommandChip.vue 模板保持一致，但作为纯字符串嵌入。
 *
 * ponytail: 不引 NTag 真实渲染，直接用 span 模拟样式类，避免在 contenteditable
 * 内挂载 Vue 组件的复杂度。样式由 InputBar 的全局 CSS 接管 .command-chip 选择器。
 */
export function renderChipHTML(
  type: ReferenceType,
  payload: ChipPayload
): string {
  const meta = REFERENCE_REGISTRY[type]
  // file/directory 分支：icon + rel 相对路径（无 scope 标签）
  if (type === 'file' || type === 'directory') {
    return (
      `<span class="${CHIP_ROOT_CLASS} ${type}-chip" contenteditable="false" ` +
      `${DATA_CHIP_TYPE}="${type}" ${DATA_CHIP_KIND}="${payload.kind}" ` +
      `${DATA_CHIP_PATH}="${escapeAttr(payload.path ?? '')}" ${DATA_CHIP_REL}="${escapeAttr(payload.rel ?? '')}">` +
      `<span class="chip-icon">${meta.icon}</span>` +
      `<span class="chip-name">${escapeHTML(payload.rel ?? '')}</span>` +
      `</span>`
    )
  }
  // skill/command 分支：保持现状（icon + name + scope 标签）
  const name = payload.name!
  const source = payload.source!
  const scopeLabel = SCOPE_LABEL[source]
  const scopeClass = SCOPE_TAG_CLASS[source]
  // 始终渲染 scope 标签（含内置：显示「内置」），便于用户识别技能来源
  const scopeSpan = `<span class="chip-scope ${scopeClass}">${scopeLabel}</span>`
  return (
    `<span class="${CHIP_ROOT_CLASS} ${type}-chip" contenteditable="false" ` +
    `${DATA_CHIP_TYPE}="${type}" ${DATA_CHIP_NAME}="${escapeAttr(name)}" ${DATA_CHIP_SOURCE}="${source}">` +
    `<span class="chip-icon">${meta.icon}</span>` +
    `<span class="chip-name">${escapeHTML(name)}</span>` +
    scopeSpan +
    `</span>`
  )
}

/** 判断 DOM 节点是否为 chip 根节点 */
export function isChipNode(node: Node | null | undefined): node is HTMLElement {
  if (!node || node.nodeType !== Node.ELEMENT_NODE) return false
  const el = node as HTMLElement
  return el.classList?.contains(CHIP_ROOT_CLASS) ?? false
}

/** chip 节点解析结果 */
export interface ParsedChip {
  type: ReferenceType
  /** skill/command 名称 */
  name?: string
  /** skill/command 来源 */
  source?: ResourceScope
  /** file/directory 类型 */
  kind?: 'file' | 'directory'
  /** file/directory 绝对路径 */
  path?: string
  /** file/directory 相对路径 */
  rel?: string
}

/**
 * 从 chip DOM 节点解析出 chip 信息。
 *
 * ponytail: fast-fail 原则——只对 isChipNode 返回 true 的节点调用，
 * 不做防御性 null 兜底；data-* 属性在生成时已保证存在。
 * 生成时 skill/command 写入 name/source、file/directory 写入 kind/path/rel，
 * 反序列化按 type 各取所需（见 serializeContentEditable）。
 */
export function parseChipNode(el: HTMLElement): ParsedChip {
  return {
    type: el.getAttribute(DATA_CHIP_TYPE) as ReferenceType,
    name: el.getAttribute(DATA_CHIP_NAME) ?? undefined,
    source: (el.getAttribute(DATA_CHIP_SOURCE) as ResourceScope) ?? undefined,
    kind: (el.getAttribute(DATA_CHIP_KIND) as 'file' | 'directory') ?? undefined,
    path: el.getAttribute(DATA_CHIP_PATH) ?? undefined,
    rel: el.getAttribute(DATA_CHIP_REL) ?? undefined
  }
}

/**
 * 将 contenteditable 容器的子节点序列化为 MessagePart 数组。
 *
 * 遍历规则：
 * - 文本节点 → { type: 'text', content: nodeValue }
 * - chip 元素 → skill → { type: 'skill', name, source }；command → { type: 'command', name }；
 *   file/directory → { type: 'file', kind, path, rel }
 * - `<br>` → { type: 'text', content: '\n' }
 * - 其他元素 → 递归遍历其子节点
 * - 相邻同类 text part 合并
 *
 * ponytail: 简单递归实现——contenteditable 结构由我们严格控制（paste 拦截 + chip 插入），
 * 不会出现深嵌套；O(n) 扫描可接受，n 通常 < 100。
 */
export function serializeContentEditable(container: HTMLElement): MessagePart[] {
  const parts: MessagePart[] = []
  walkNodes(container, parts)
  return mergeAdjacentTextParts(parts)
}

/** 递归遍历 DOM 节点，按规则填充 parts 数组 */
function walkNodes(node: Node, parts: MessagePart[]): void {
  node.childNodes.forEach((child) => {
    if (child.nodeType === Node.TEXT_NODE) {
      const text = child.nodeValue ?? ''
      if (text) {
        parts.push({ type: 'text', content: text } satisfies TextMessagePart)
      }
      return
    }
    if (child.nodeType === Node.ELEMENT_NODE) {
      const el = child as HTMLElement
      // ponytail: isChipNode 是 type guard（node is HTMLElement），在 el 已是 HTMLElement 时
      // false 分支会把 el 收窄为 never，导致后续 el.tagName 报错。用 as boolean 阻止 type guard 收窄。
      if (isChipNode(el) as boolean) {
        const parsed = parseChipNode(el)
        if (parsed.type === 'skill') {
          parts.push({
            type: 'skill',
            name: parsed.name!,
            source: parsed.source!
          } satisfies SkillMessagePart)
        } else if (parsed.type === 'command') {
          parts.push({ type: 'command', name: parsed.name! } satisfies CommandMessagePart)
        } else if (parsed.type === 'file' || parsed.type === 'directory') {
          parts.push({
            type: 'file',
            kind: parsed.kind!,
            path: parsed.path!,
            rel: parsed.rel!
          } satisfies FileMessagePart)
        }
        return
      }
      // <br> → 换行文本
      if (el.tagName === 'BR') {
        parts.push({ type: 'text', content: '\n' } satisfies TextMessagePart)
        return
      }
      // 其他元素（如 div、span）递归遍历
      walkNodes(el, parts)
      // 块级元素末尾补换行（保证视觉换行被保留）
      if (isBlockElement(el.tagName)) {
        const last = parts[parts.length - 1]
        if (!last || last.type !== 'text' || !last.content.endsWith('\n')) {
          parts.push({ type: 'text', content: '\n' } satisfies TextMessagePart)
        }
      }
    }
  })
}

/** 判断是否为块级元素（简化版，仅考虑 contenteditable 常见的） */
function isBlockElement(tag: string): boolean {
  return tag === 'DIV' || tag === 'P'
}

/** 合并相邻的 text part，避免序列化产生碎片 */
function mergeAdjacentTextParts(parts: MessagePart[]): MessagePart[] {
  const result: MessagePart[] = []
  for (const part of parts) {
    const last = result[result.length - 1]
    if (last && last.type === 'text' && part.type === 'text') {
      last.content += part.content
    } else {
      result.push(part)
    }
  }
  // 过滤空文本 part
  return result.filter((p) => p.type !== 'text' || p.content.length > 0)
}

/** HTML 属性值转义（防止 name 含引号破坏结构） */
function escapeAttr(value: string): string {
  return value.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;')
}

/** HTML 文本转义 */
function escapeHTML(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}
