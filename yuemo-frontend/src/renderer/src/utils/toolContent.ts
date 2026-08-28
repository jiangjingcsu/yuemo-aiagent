// 工具内容文本提取 —— 对齐后端 MessageStore.extractToolSuccessResult 的双轨重建逻辑。
//
// 旧版本前端依赖事件中的 result 字段（"给 LLM 的截断文本"）直接展示，导致 jsonl 中
// structured 与 result 同时持久化、内容冗余。重构后 result 字段已移除，前端从 content
// 内容块列表与 structured 兜底现场重建展示文本，与后端 LLM 拼接逻辑保持一致。

import type { ToolContent } from '@renderer/types/session-message'

/**
 * 从工具内容块列表与结构化数据重建可读文本。
 *
 * 重建规则（与后端 MessageStore.extractToolSuccessResult 对齐）：
 *   1. content 非空：拼接所有 ToolTextContent 的 text（换行分隔）
 *   2. content 为空且 structured 非空：序列化为 pretty JSON
 *   3. 两者都空：返回空串
 *
 * @param content 工具内容块列表（可能为 null/undefined/空数组）
 * @param structured 结构化数据（可能为 null/undefined）
 * @returns 重建后的可读文本
 */
export function toolContentText(
  content: ToolContent[] | null | undefined,
  structured: unknown
): string {
  if (content && content.length > 0) {
    const text = content
      .filter((c) => c.type === 'text')
      .map((c) => (c as { text: string }).text)
      .join('\n')
    if (text.length > 0) return text
  }
  if (structured != null) {
    try {
      return JSON.stringify(structured, null, 2)
    } catch {
      return String(structured)
    }
  }
  return ''
}
