// Part 分组工具 -- 把连续的 context 类工具（Read/Glob/Grep）合并为可折叠的 ContextToolGroup。
//
// 对齐 opencode 的 groupParts 设计：UI 渲染时不再平铺每个工具调用，而是把连续的
// 上下文收集类工具折叠为单个 UI 单元，避免视觉混乱。
//
// 设计文档：docs/plans/2026-07-17-event-display-align-opencode-design.md 第 5.3 节

import type { Part, PartGroup } from '@renderer/types/part'

/**
 * context 类工具集合（与后端 ToolType 枚举对齐的 PascalCase 命名）。
 *
 * 这类工具的语义是"为 LLM 收集上下文"，输出通常是大段文本，平铺显示视觉噪声大。
 * 连续出现时折叠为 ContextToolGroup，仅显示计数摘要，可展开查看明细。
 */
export const CONTEXT_GROUP_TOOLS = new Set<string>(['Read', 'Glob', 'Grep', 'LS'])

/** 判断 Part 是否为 context 类工具 */
export function isContextGroupTool(part: Part): boolean {
  return part.type === 'tool' && CONTEXT_GROUP_TOOLS.has(part.tool)
}

/**
 * 把 Part 列表分组为 PartGroup 数组。
 *
 * 算法：遍历 parts，连续的 context 类工具合并为一个 ContextToolGroup，
 * 其他 Part 各自成为单个 PartGroup（type='part'）。
 *
 * ponytail: 单遍扫描 + slice，时间复杂度 O(n)。天花板为每次渲染都重新分组，
 * 桌面端聊天场景消息量小可接受；如需优化可缓存 groupParts 结果按 messageId 失效。
 *
 * @param parts 已过滤的 Part 列表（每个 Part 携带其归属的 messageId）
 * @returns PartGroup 数组，保持原始顺序
 */
export function groupParts(parts: { messageId: string; part: Part }[]): PartGroup[] {
  const result: PartGroup[] = []
  let start = -1

  // 把 [start, end] 区间的 context 类工具合并为一个 ContextToolGroup
  const flushContextGroup = (end: number): void => {
    if (start < 0) return
    const first = parts[start]
    result.push({
      key: `context:${first.part.id}`,
      type: 'context',
      refs: parts.slice(start, end + 1).map((item) => ({
        messageId: item.messageId,
        partID: item.part.id
      }))
    })
    start = -1
  }

  parts.forEach((item, index) => {
    if (isContextGroupTool(item.part)) {
      if (start < 0) start = index
      return
    }
    // subagent 块：独立分组（不与 context 工具或其他 part 合并）
    flushContextGroup(index - 1)
    if (item.part.type === 'subagent') {
      result.push({
        key: `subagent:${item.messageId}:${item.part.id}`,
        type: 'subagent',
        ref: { messageId: item.messageId, partID: item.part.id }
      })
      return
    }
    result.push({
      key: `part:${item.messageId}:${item.part.id}`,
      type: 'part',
      ref: { messageId: item.messageId, partID: item.part.id }
    })
  })
  // 处理末尾的 context 组
  flushContextGroup(parts.length - 1)
  return result
}
