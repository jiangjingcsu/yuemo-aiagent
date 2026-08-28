/**
 * 引用类型内联 SVG 图标（Ionicons Outline 风格）。
 *
 * 数据源：@vicons/ionicons5（DocumentTextOutline / FolderOutline / FlashOutline / ConstructOutline），
 * 与 DocumentTree 图标体系保持统一。取各组件渲染的 SVG path 数据，公共属性
 * fill/stroke/stroke-width 提升到 <svg> 标签上，path 仅保留各自的 linecap/linejoin。
 *
 * 形态说明：输入框 chip 由 chipDom.ts 以纯 HTML 字符串生成，contenteditable 内无法挂载
 * Vue 组件（见 chipDom.ts 设计说明），故此处将图标以纯字符串形式内联。
 * stroke="currentColor" 使图标随 chip 主题色（.command-chip[data-chip-type=...]）自动着色。
 */
import type { ReferenceType } from './registry'

/** 内联 SVG 公共前缀（含公共描边属性） */
const SVG_PREFIX =
  '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512" ' +
  'fill="none" stroke="currentColor" stroke-width="32">'

/** 内联 SVG 公共后缀 */
const SVG_SUFFIX = '</svg>'

/** 引用类型 → 内联 SVG 图标字符串 */
export const REFERENCE_ICONS: Record<ReferenceType, string> = {
  // skill：扳手（ConstructOutline）
  skill:
    SVG_PREFIX +
    '<path d="M436.67 184.11a27.17 27.17 0 0 1-38.3 0l-22.48-22.49a27.15 27.15 0 0 1 0-38.29l50.89-50.89a.85.85 0 0 0-.26-1.38C393.68 57 351.09 64.15 324.05 91c-25.88 25.69-27.35 64.27-17.87 98a27 27 0 0 1-7.67 27.14l-173 160.76a40.76 40.76 0 1 0 57.57 57.54l162.15-173.3a27 27 0 0 1 26.77-7.7c33.46 8.94 71.49 7.26 97.07-17.94c27.49-27.08 33.42-74.94 20.1-102.33a.85.85 0 0 0-1.36-.22z" stroke-linecap="round" stroke-linejoin="round" stroke-miterlimit="10"/>' +
    '<path d="M224 284c-17.48-17-25.49-24.91-31-30.29a18.24 18.24 0 0 1-3.33-21.35a20.76 20.76 0 0 1 3.5-4.62l15.68-15.29a18.66 18.66 0 0 1 5.63-3.87a18.11 18.11 0 0 1 20 3.62c5.45 5.29 15.43 15 33.41 32.52" stroke-linecap="round" stroke-linejoin="round"/>' +
    '<path d="M317.07 291.3c40.95 38.1 90.62 83.27 110 99.41a13.46 13.46 0 0 1 .94 19.92L394.63 444a14 14 0 0 1-20.29-.76c-16.53-19.18-61.09-67.11-99.27-107" stroke-linecap="round" stroke-linejoin="round"/>' +
    '<path d="M17.34 193.5l29.41-28.74a4.71 4.71 0 0 1 3.41-1.35a4.85 4.85 0 0 1 3.41 1.35h0a9.86 9.86 0 0 0 8.19 2.77c3.83-.42 7.92-1.6 10.57-4.12c6-5.8-.94-17.23 4.34-24.54a207 207 0 0 1 19.78-22.6c6-5.88 29.84-28.32 69.9-44.45A107.31 107.31 0 0 1 206.67 64c22.59 0 40 10 46.26 15.67a89.54 89.54 0 0 1 10.28 11.64a78.92 78.92 0 0 0-9.21-2.77a68.82 68.82 0 0 0-20-1.26c-13.33 1.09-29.41 7.26-38 14c-13.9 11-19.87 25.72-20.81 44.71c-.68 14.12 2.72 22.1 36.1 55.49a6.6 6.6 0 0 1-.34 9.16l-18.22 18a6.88 6.88 0 0 1-9.54.09c-21.94-21.94-36.65-33.09-45-38.16s-15.07-6.5-18.3-6.85a30.85 30.85 0 0 0-18.27 3.87a11.39 11.39 0 0 0-2.64 2a14.14 14.14 0 0 0 .42 20.08l1.71 1.6a4.63 4.63 0 0 1 0 6.64L71.73 246.6a4.71 4.71 0 0 1-3.41 1.4a4.86 4.86 0 0 1-3.41-1.35l-47.57-46.43a4.88 4.88 0 0 1 0-6.72z" stroke-linecap="round" stroke-linejoin="round"/>' +
    SVG_SUFFIX,
  // command：闪电（FlashOutline）
  command:
    SVG_PREFIX +
    '<path d="M315.27 33L96 304h128l-31.51 173.23a2.36 2.36 0 0 0 2.33 2.77h0a2.36 2.36 0 0 0 1.89-.95L416 208H288l31.66-173.25a2.45 2.45 0 0 0-2.44-2.75h0a2.42 2.42 0 0 0-1.95 1z" stroke-linecap="round" stroke-linejoin="round"/>' +
    SVG_SUFFIX,
  // file：文档（DocumentTextOutline，与 DocumentTree 默认文件图标一致）
  file:
    SVG_PREFIX +
    '<path d="M416 221.25V416a48 48 0 0 1-48 48H144a48 48 0 0 1-48-48V96a48 48 0 0 1 48-48h98.75a32 32 0 0 1 22.62 9.37l141.26 141.26a32 32 0 0 1 9.37 22.62z" stroke-linejoin="round"/>' +
    '<path d="M256 56v120a32 32 0 0 0 32 32h120" stroke-linecap="round" stroke-linejoin="round"/>' +
    '<path d="M176 288h160" stroke-linecap="round" stroke-linejoin="round"/>' +
    '<path d="M176 368h160" stroke-linecap="round" stroke-linejoin="round"/>' +
    SVG_SUFFIX,
  // directory：文件夹（FolderOutline，与 DocumentTree 文件夹图标一致）
  directory:
    SVG_PREFIX +
    '<path d="M440 432H72a40 40 0 0 1-40-40V120a40 40 0 0 1 40-40h75.89a40 40 0 0 1 22.19 6.72l27.84 18.56a40 40 0 0 0 22.19 6.72H440a40 40 0 0 1 40 40v240a40 40 0 0 1-40 40z" stroke-linecap="round" stroke-linejoin="round"/>' +
    '<path d="M32 192h448" stroke-linecap="round" stroke-linejoin="round"/>' +
    SVG_SUFFIX
}
