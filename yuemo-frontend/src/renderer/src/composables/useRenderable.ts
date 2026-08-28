// Part 渲染过滤器 —— 判断 Part 是否应在 UI 中渲染。
//
// 对齐 opencode 的 renderable 设计：过滤掉不该显示的 Part（如内部使用的 TodoWrite），
// 以及空文本/空推理（流式中可能短暂出现空 Part）。
//
// 设计文档：docs/plans/2026-07-17-event-display-align-opencode-design.md 第 5.4 节

import type { Part } from '@renderer/types/part'

/**
 * 隐藏的工具集合（与后端 ToolType 枚举对齐的 PascalCase 命名）。
 *
 * 这类工具的输出已有专属 UI 容器（如 TodoWrite 的待办列表），
 * 不应在消息流中重复渲染为 ToolBlock。
 */
export const HIDDEN_TOOLS = new Set<string>(['TodoWrite'])

/**
 * 判断 Part 是否应渲染。
 *
 * 规则：
 * - tool 类型：HIDDEN_TOOLS 中的隐藏，其他显示
 * - text 类型：只有非空文本才显示（过滤流式中短暂出现的空 Part）
 * - reasoning 类型：只有非空推理文本才显示
 * - compaction 类型：显示（auto 压缩条嵌入 assistant 消息内渲染；手动压缩走独立 CompactionMessage）
 * - step-start / step-finish：不显示（这些是纯元信息 Part，仅在投影器内部使用）
 *
 * ponytail: step-start/step-finish 在 MessageItem.vue 的 groupParts 调用前
 * 已通过 type 过滤排除，这里返回 false 是双保险——即使调用方忘记过滤也安全。
 */
export function renderable(part: Part): boolean {
  if (part.type === 'tool') {
    return !HIDDEN_TOOLS.has(part.tool)
  }
  if (part.type === 'text') {
    return !!part.text?.trim()
  }
  if (part.type === 'reasoning') {
    return !!part.text?.trim()
  }
  if (part.type === 'subagent') {
    return true
  }
  if (part.type === 'compaction') {
    return true
  }
  // step-start / step-finish 不渲染
  return false
}
