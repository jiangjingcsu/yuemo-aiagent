/**
 * 工具兜底输出 composable。
 *
 * 背景：后端部分 executor 在错误兜底/空结果场景使用 ToolExecutionResult.text(...) 工厂，
 * 导致 completed 态的 structured=null。前端特化组件（Read/Write/Edit/Grep/Glob/Agent/WebFetch/WebSearch）
 * 的 hasDetails 直接依赖 structured !== null，于是这些场景下工具无法展开查看错误信息。
 *
 * 本 composable 提供基于 content/error 的兜底文本，用于：
 *   - hasDetails 兜底：structured=null 但有兜底文本时允许展开
 *   - slot 兜底渲染：展开后显示错误/输出文本，避免空白
 *
 * 响应式设计：接收 getter 函数而非 ToolPart 值，避免父组件 props.tool 引用变化时
 * （如 ToolSuccess 事件后 projector 创建新 ToolPart 对象）内部 computed 闭包绑定到旧对象，
 * 导致 fallbackText/hasFallback/hasInput 不更新——这是 Vue 3 解构 props 丢失响应式的经典陷阱。
 */
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import { toolContentText } from '@renderer/utils/toolContent'

/**
 * 计算工具的兜底输出文本与是否有兜底内容。
 *
 * @param toolGetter 工具 Part 的 getter 函数（响应式追踪 props.tool 引用变化）
 * - error 态：取 error.message
 * - completed/running 态：复用 toolContentText 从 content 重建文本
 * - pending 态：无兜底（流式 input 未解析）
 */
export function useToolFallback(toolGetter: () => ToolPart) {
  const fallbackText = computed(() => {
    const tool = toolGetter()
    const s = tool.state
    if (s.status === 'error') return s.error.message
    if (s.status === 'completed' || s.status === 'running') {
      return toolContentText(s.content, s.structured)
    }
    return ''
  })

  const hasFallback = computed(() => fallbackText.value.length > 0)

  /** 是否有输入参数（running 态也有 input，用于让 hasDetails 在执行期间即可展开） */
  const hasInput = computed(() => {
    const tool = toolGetter()
    const s = tool.state
    if (s.status === 'pending') return false
    return !!tool.input && Object.keys(tool.input).length > 0
  })

  return { fallbackText, hasFallback, hasInput }
}
