// 语音对话控制器：把「开启/关闭语音对话」的编排逻辑从 InputBar 中抽出为共享入口。
//
// 全局快捷键（Ctrl+Space）与 InputBar 麦克风按钮共用同一个 toggleVoice()，
// 保证两种触发方式行为完全一致（加载 ASR/TTS 配置 → 校验默认模型 → 联动开启会话 TTS → 启动 VAD）。
// isVoiceActive 供 Sidebar 在语音激活时阻止切换 session。

import { computed, watch } from 'vue'
import { useMessage } from 'naive-ui'
import { useSessionStore } from '@renderer/stores/session'
import { useTtsStore } from '@renderer/stores/tts'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import { useVoiceInput } from './useVoiceInput'

/** ASR/TTS 段的最小形状（仅取本控制器用到的字段判默认模型是否存在） */
interface VoiceSegment {
  defaultModel?: { provider?: string; model?: string } | null
  providers?: Record<string, { models?: Record<string, unknown> }>
}

/**
 * 模块级"切换进行中"标志：AppLayout 与 InputBar 各自 useVoiceController 实例共享。
 * loading 只覆盖 useVoiceInput 的启动/停止期，此标志兜住检查阶段（fetchSegment 等 await 期间）
 * 的同刻重复触发——如快捷键监听泄漏 / 按钮连点——避免重复弹提示或重复启动。
 */
let toggling = false

/** 进入语音前的会话 TTS 开关原值：关闭语音时还原（后端经现有 tts-enabled API 同步） */
let prevTtsEnabled: boolean | null = null

export function useVoiceController() {
  const sessionStore = useSessionStore()
  const ttsStore = useTtsStore()
  const settingsConfigStore = useSettingsConfigStore()
  const message = useMessage()
  const { voiceMode, loading, start, stop, setTurnRunning } = useVoiceInput()

  /** 是否处于语音对话中（Sidebar 据此禁用 session 切换） */
  const isVoiceActive = computed<boolean>(() => voiceMode.value)

  // turn 运行判定驱动「忽略语音输入」：LLM 生成（isStreaming）或 TTS 播报（playing）期间为运行中。
  // watch 生命周期随调用方组件（AppLayout/InputBar setup）自动回收；重复调用 setTurnRunning 幂等。
  watch(
    () => sessionStore.isStreaming || ttsStore.playing,
    (running) => setTurnRunning(running),
    { immediate: true }
  )

  /** 段是否已配置可用的默认模型（defaultModel 能解析到 providers[provider].models[model]） */
  function hasDefaultModel(segment: VoiceSegment | null | undefined): boolean {
    if (!segment?.defaultModel) return false
    const { provider, model } = segment.defaultModel
    if (!provider || !model) return false
    return !!segment.providers?.[provider]?.models?.[model]
  }

  /**
   * 切换语音对话（全局快捷键 / InputBar 麦克风按钮共用）。
   *
   * 当前关闭时开启：懒加载 ASR/TTS 配置、校验默认模型（缺失时友好提示）、
   * 联动开启当前会话 per-session TTS，再注入 onSubmit/onInterrupt 启动 VAD。
   * 当前开启时关闭：stop() 退出语音模式。
   */
  async function toggleVoice(): Promise<void> {
    if (toggling || loading.value) return
    toggling = true
    try {
      if (voiceMode.value) {
        await stop()
        // 关闭语音：停止当前 TTS 播放，并还原进入语音前的会话 TTS 开关原值。
        // 后端经现有 PUT /api/session/:id/tts-enabled 同步关闭（草稿态仅更新内存），失败仅提示不阻断退出。
        ttsStore.stopAll()
        if (prevTtsEnabled !== null) {
          try {
            await sessionStore.switchTtsEnabled(prevTtsEnabled)
          } catch {
            message.warning('TTS 开关还原失败，AI 回复语音设置可能未同步')
          }
          prevTtsEnabled = null
        }
        // 关闭成功：浮动提示（快捷键 / 麦克风按钮共用此入口）
        message.success('语音对话已关闭')
        return
      }
      await settingsConfigStore.fetchSegment('asr')
      if (!hasDefaultModel(settingsConfigStore.settings.asrModels)) {
        message.warning('未配置 ASR 模型，请先到设置中添加后再使用语音输入')
        return
      }
      await settingsConfigStore.fetchSegment('tts')
      if (!hasDefaultModel(settingsConfigStore.settings.ttsModels)) {
        message.warning('未配置 TTS 模型，语音交互需要 AI 语音回复，请先到设置中添加后再使用')
        return
      }
      // 记录进入语音前的会话 TTS 开关原值（退出语音时还原）
      prevTtsEnabled = ttsStore.enabled
      // 语音模式联动：自动打开当前会话 per-session TTS（即使之前关闭，进入语音模式也自动开启）。
      // 开启失败仅提示，不阻断语音转写（ASR 仍可用，AI 回复无语音而已）。
      if (!ttsStore.enabled) {
        try {
          await sessionStore.switchTtsEnabled(true)
        } catch {
          message.warning('TTS 开启失败，语音输入仍可用，但 AI 回复将无语音')
        }
      }
      // 停掉当前正在播放的历史回放，避免与语音对话的 live TTS 叠加
      ttsStore.stopAll()
      try {
        await start({
          onSubmit: async (text) => {
            // 统一由 sendMessage 内部处理"streaming 时先 interrupt 再 admit"（interruptCurrent 内部已 stopAll TTS）。
            // LLM 已完成但 TTS 仍在播放的场景（isStreaming=false），sendMessage 不会 interrupt，需在此停掉旧 TTS，
            // 避免旧流留在 streams 中阻塞新对话音频（isEligibleToPlay 串行门控，旧 audioId 更小未清理）。
            if (!sessionStore.isStreaming && ttsStore.playing) {
              ttsStore.stopAll()
            }
            await sessionStore.sendMessage(text, undefined, undefined, 'voice')
          }
        })
        // 开启成功：浮动提示（快捷键 / 麦克风按钮共用此入口）
        message.success('语音对话已开启')
      } catch {
        message.error('语音输入启动失败，请检查麦克风权限与网络')
      }
    } finally {
      toggling = false
    }
  }

  return { isVoiceActive, toggleVoice }
}