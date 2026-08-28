// TTS store：会话级 TTS 开关 + 播放状态 + audio 事件转发。
//
// 职责：
//   1. 从 session store 派生当前会话 TTS 启用状态（per-session，不再有全局开关）
//   2. 从 useTtsAudioPlayer 派生播放状态（驱动 InputBar 按钮脉冲动画）
//   3. 提供 toggleTts 方法：经 session store 切换当前会话 ttsEnabled，关闭时停止当前播放
//   4. 转发 audio 事件到 player（session store handleEvent 调用）
//
// 设计：TTS 开关已 per-session 化，由后端 session.meta 的 ttsEnabled 持久化（新建会话默认 false）。
//   - InputBar 喇叭按钮 <-> 麦克风联动（开启语音模式时自动打开当前会话 TTS）均读写当前会话的 ttsEnabled
//   - 关闭后后端 TtsRequesterFactory 返回 NoOp 实例（零开销），不再调用 TTS provider 合成音频，
//     也不推送 Audio 系列事件
//   - 前端也不再收到 Audio 事件，播放器自动空闲

import { defineStore } from 'pinia'
import { computed } from 'vue'
import { useTtsAudioPlayer } from '@renderer/composables/useTtsAudioPlayer'
import { useSettingsConfigStore } from './settings-config'
import { useSessionStore } from './session'
import { toastWarning } from '@renderer/utils/message'

export const useTtsStore = defineStore('tts', () => {
  const player = useTtsAudioPlayer()
  const settingsConfigStore = useSettingsConfigStore()
  const sessionStore = useSessionStore()

  /**
   * 当前会话 TTS 是否启用（从 session store 的 currentTtsEnabled 派生，per-session）。
   *
   * 草稿态由前端 draftTtsEnabled 提供 UI 即时反馈；已有会话取后端 session.meta 持久化值。
   * 与 Settings 页不再有全局开关联动（TTS 开关已 per-session 化）。
   */
  const enabled = computed(() => sessionStore.currentTtsEnabled)

  /**
   * 后端是否配置了 TTS provider（providers 映射非空）。
   *
   * 决定 InputBar 喇叭按钮是否可点击：
   *   - true：按钮可点，用户可随时开关当前会话 TTS（即使 enabled=false 也能点击重新启用）
   *   - false：按钮置灰，提示去设置页添加 TTS 提供商
   * 与 enabled 正交：enabled 是当前会话意图开关，hasTtsProvider 是后端能力是否存在。
   */
  const hasTtsProvider = computed(() => {
    const providers = settingsConfigStore.settings.ttsModels?.providers
    return !!providers && Object.keys(providers).length > 0
  })

  /** 当前是否有音频在播放（从 player 派生，驱动 InputBar 脉冲动画） */
  const playing = computed(() => player.playing.value)

  /** 当前正在发声的 session ID（从 player 派生，空闲为 null；单一播放限制判定用） */
  const activeSessionId = computed(() => player.activeSessionId.value)

  /** 当前正在播放的 audioId 列表（从 player 派生，供历史回放按钮显示"播放中"态） */
  const playingAudioIds = computed(() => player.playingAudioIds.value)

  /**
   * 切换当前会话 TTS 开关。
   *
   * InputBar 喇叭按钮点击调用。经 session store 委托：
   *   - 草稿态：仅更新前端 draftTtsEnabled（UI 即时反馈）
   *   - 已有会话：PATCH 后端 session.meta 的 ttsEnabled，持久化 per-session。
   * 关闭时后端 TtsRequester 返回 NoOp 实例，不再调用 TTS provider；前端停止当前播放 + 清空队列。
   *
   * 单一播放限制：若当前有其他 session 正在播放声音，且当前查看的 session 不是该活跃 session，
   * 则硬性阻止开关并提示（「自身」规则：活跃 session 即当前查看的 session 时允许自由开关）。
   *
   * @param currentSessionId 当前正在查看的 session ID（null 表示无会话上下文，如设置页）
   * @returns 是否成功执行了切换（false 表示被单一播放限制阻止）
   */
  async function toggleTts(currentSessionId: string | null): Promise<boolean> {
    // 单一播放限制：活跃播放 session 存在且非当前查看的 session → 硬性阻止
    if (activeSessionId.value && currentSessionId !== null && activeSessionId.value !== currentSessionId) {
      toastWarning('当前有其他会话正在播放音频，请先切换回该会话再开关声音')
      return false
    }

    const newEnabled = !enabled.value
    // 关闭时先停止当前播放，避免用户听到残余音频
    if (!newEnabled) {
      player.stopAll()
    }
    await sessionStore.switchTtsEnabled(newEnabled)
    return true
  }

  // ============ audio 事件转发（session store handleEvent 调用） ============

  /** 音频流开始（对应 AudioStarted，segmentId 为音频流内从 0 起的分段序号；format 为后端下发格式，可选） */
  function onAudioStarted(sessionId: string, audioId: string, segmentId: number, format?: string): void {
    player.onStarted(sessionId, audioId, segmentId, format)
  }

  /** 音频流增量（对应 AudioDelta，audioChunk 为后端 byte[] 序列化的 base64 字符串） */
  async function onAudioDelta(sessionId: string, audioId: string, segmentId: number, audioChunk: string): Promise<void> {
    await player.onDelta(sessionId, audioId, segmentId, audioChunk)
  }

  /** 音频流结束（对应 AudioEnded，segmentId 与 AudioStarted 一致） */
  function onAudioEnded(sessionId: string, audioId: string, segmentId: number): void {
    player.onEnded(sessionId, audioId, segmentId)
  }

  /** 音频流失败（对应 AudioFailed，segmentId 与 AudioStarted 一致） */
  function onAudioFailed(sessionId: string, audioId: string, segmentId: number): void {
    player.onFailed(sessionId, audioId, segmentId)
  }

  /**
   * 历史音频回放（用户点击消息上的播放按钮触发）。
   *
   * 与 live 事件转发不同：历史回放是用户显式触发，不依赖当前会话 TTS 开关（即使关闭，
   * 用户仍可回听已合成的历史音频）。但受单一播放限制约束：若当前有其他 session 正在播放声音，
   * 则硬性阻止并提示（「自身」规则：活跃 session 即传入的 currentSessionId 时允许）。
   *
   * @param currentSessionId 当前正在查看的 session ID
   * @param sessionId 历史音频流所属的 session ID（与 currentSessionId 一致）
   * @param audioId 音频流 ID
   * @param buffers 各分段的音频字节（按分段顺序）
   * @returns 是否成功开始播放（false 表示被单一播放限制阻止）
   */
  async function playHistory(
    currentSessionId: string,
    sessionId: string,
    audioId: string,
    buffers: ArrayBuffer[]
  ): Promise<boolean> {
    // 单一播放限制：活跃播放 session 存在且非当前查看的 session → 硬性阻止
    if (activeSessionId.value && activeSessionId.value !== currentSessionId) {
      toastWarning('当前有其他会话正在播放音频，请先切换回该会话')
      return false
    }
    // await 播放完成：session store 顺序播放多 step 时依赖此 promise 判定上一流播完
    await player.playHistory(sessionId, audioId, buffers)
    return true
  }

  /**
   * 停止所有播放（切换会话/中断 turn 时调用）。
   *
   * 清空 player 所有音频流队列，停止当前播放的 source。
   * 不改变会话 TTS 开关状态——TTS 开关是用户意图，切换会话不应改变它。
   */
  function stopAll(): void {
    player.stopAll()
  }

  return {
    /** 当前会话 TTS 是否启用（只读派生，per-session） */
    enabled,
    /** 后端是否配置了 TTS provider（只读派生，决定 InputBar 按钮是否可点） */
    hasTtsProvider,
    /** 当前是否在播放（只读派生，驱动 InputBar 脉冲动画） */
    playing,
    /** 当前正在发声的 session ID（只读派生，空闲为 null；单一播放限制判定用） */
    activeSessionId,
    /** 当前正在播放的 audioId 列表（只读派生，供历史回放按钮显示"播放中"态） */
    playingAudioIds,
    /** 切换当前会话 TTS 开关（委托 session store + 停止播放） */
    toggleTts,
    /** audio 事件转发 */
    onAudioStarted,
    onAudioDelta,
    onAudioEnded,
    onAudioFailed,
    /** 历史音频回放（用户触发，按字节播放） */
    playHistory,
    /** 停止所有播放 */
    stopAll
  }
})