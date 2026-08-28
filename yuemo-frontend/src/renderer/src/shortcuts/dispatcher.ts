// yuemo-frontend/src/renderer/src/shortcuts/dispatcher.ts
// 渲染进程集中分发器：window 上单一 keydown（capture）监听，
// 规范化 → 查 app scope 生效表 → 命中则 preventDefault + 分发。
// 组件不再各自 addEventListener；主进程回传路径（mainBridge）复用 dispatchShortcut。
import { dispatchShortcut, effectiveDefinitions } from './registry'
import { normalizeKeyEvent } from './normalizer'

/** 当前是否已挂载监听（幂等启动/停止） */
let listening = false

/** 是否处于快捷键录制态（录制期间抑制分发——录制时按下的组合不应触发真实命令） */
let recordingActive = false

/**
 * 设置录制态（KeyRecorder 挂载/卸载时切换）。
 * 分发器监听先于 KeyRecorder 注册，stopPropagation 拦不住它，
 * 因此录制期间由该标志让分发器整体跳过。
 */
export function setRecordingActive(active: boolean): void {
  recordingActive = active
}

/** 集中 keydown 处理：normalize → 查表 → 命中分发 */
function onKeyDown(e: KeyboardEvent): void {
  if (e.isComposing) return
  if (recordingActive) return
  const keys = normalizeKeyEvent(e)
  if (!keys) return
  for (const item of effectiveDefinitions()) {
    if (item.scope !== 'app' || !item.enabled) continue
    if (item.keys === keys) {
      e.preventDefault()
      dispatchShortcut(item.commandId, e)
      return
    }
  }
}

/** 启动分发器（AppLayout onMounted 调用；幂等） */
export function startShortcutDispatcher(): void {
  if (listening) return
  window.addEventListener('keydown', onKeyDown, true)
  listening = true
}

/** 停止分发器（AppLayout onBeforeUnmount 调用；幂等） */
export function stopShortcutDispatcher(): void {
  if (!listening) return
  window.removeEventListener('keydown', onKeyDown, true)
  listening = false
}
