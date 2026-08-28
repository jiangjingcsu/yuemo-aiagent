// asking 态检测工具：递归扫描 parts 数组，判断是否有工具处于 asking 态。
//
// 抽取自 SubagentBlock.vue / SessionView.vue 的同名函数（原本两处实现完全一致）。
// 用于 subagent 名后、session 标题后"待确认"标签的派生。
import type { Part } from '@renderer/types/part'

/**
 * 递归检查 parts 内是否有 asking 态的 ToolPart（含嵌套 subagent）。
 *
 * 用于派生 hasAsking：subagent 内任意层级的工具进入 asking 态时，
 * subagent 头部需要显示"待确认"标签 + 强制展开，让用户能直接看到内嵌对话框。
 */
export function hasAskingInParts(parts: Part[]): boolean {
  return parts.some(p => {
    if (p.type === 'tool' && p.state.status === 'asking') return true
    if (p.type === 'subagent') return hasAskingInParts(p.children)
    return false
  })
}
