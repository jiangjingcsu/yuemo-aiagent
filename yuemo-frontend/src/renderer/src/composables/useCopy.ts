// 复制到剪贴板组合式工具 —— 统一各组件复制逻辑。
//
// 原散落在 7 处、3 种实现（简单复制 / 复制+copied 反馈 / 复制+区分外部复制）的
// navigator.clipboard.writeText 逻辑，集中为一处，消除重复与行为漂移。
//
// 用法：
//   const { copiedKey, copy, reset } = useCopy({ resetOnExternalCopy: true })
//   await copy('key', text)   // 返回是否成功
//   copiedKey.value === 'key' // 判断该按钮是否为「已复制」态
//   reset()                   // 手动重置（如消息项 mouseleave 时清空）
//
// 重置策略：
//   - 默认：复制成功后 2000ms 自动重置（CodeBlock / MermaidBlock / ContextPanel 等按钮反馈）
//   - resetOnExternalCopy=true：不自动重置，监听全局 copy 事件，外部复制时重置
//     （FeedbackBar / MessageItem 用于「区分外部复制」的持续反馈态）

import { onMounted, onUnmounted, ref, type Ref } from 'vue'

/** useCopy 返回：copiedKey 记录最近复制的 key；copy 执行复制并返回是否成功；reset 手动清空 */
export function useCopy(options?: { resetOnExternalCopy?: boolean }): {
  copiedKey: Ref<string | null>
  copy: (key: string, text: string) => Promise<boolean>
  reset: () => void
} {
  const copiedKey = ref<string | null>(null)
  let resetTimer: ReturnType<typeof setTimeout> | null = null
  let isOurCopy = false

  async function copy(key: string, text: string): Promise<boolean> {
    try {
      if (options?.resetOnExternalCopy) isOurCopy = true
      await navigator.clipboard.writeText(text)
      copiedKey.value = key
      if (!options?.resetOnExternalCopy) {
        if (resetTimer) clearTimeout(resetTimer)
        resetTimer = setTimeout(() => {
          copiedKey.value = null
        }, 2000)
      }
      return true
    } catch {
      copiedKey.value = null
      return false
    } finally {
      if (options?.resetOnExternalCopy) {
        // 延迟重置标志，确保 copy 事件冒泡到 document 后才放开
        setTimeout(() => {
          isOurCopy = false
        }, 100)
      }
    }
  }

  function reset(): void {
    copiedKey.value = null
    if (resetTimer) {
      clearTimeout(resetTimer)
      resetTimer = null
    }
  }

  /** 全局 copy 事件监听：外部复制时重置 copiedKey（区分外部复制） */
  function onDocumentCopy(): void {
    if (!isOurCopy) copiedKey.value = null
  }

  if (options?.resetOnExternalCopy) {
    onMounted(() => document.addEventListener('copy', onDocumentCopy))
    onUnmounted(() => document.removeEventListener('copy', onDocumentCopy))
  }

  return { copiedKey, copy, reset }
}