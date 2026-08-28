// ASR store：供 SettingsView ASR tab 使用，管理 ASR 配置的编辑状态。
//
// 与 tts.ts 不同，ASR 不需要实时音频播放等前端运行时状态（ASR 是转录，不是播放）。
// 本 store 当前仅作为占位，实际编辑逻辑直接使用 settingsConfigStore 的 saveAsr() 方法。
// 未来若需要 ASR 相关的前端运行时状态（如转录进度、历史记录等），可扩展本 store。
//
// ASR 无全局 enabled 开关：是否启用由前端按麦克风进入语音模式时触发（见 InputBar handleMicClick）。
// 本 store 无需维护 backendEnabled，仅派生 ASR 配置状态供 SettingsView ASR tab 使用。
//
// 职责：
//   1. 从 settingsConfigStore 派生 ASR 配置状态
//   2. 提供便捷方法供 SettingsView ASR tab 使用

import { defineStore } from 'pinia'
import { computed } from 'vue'
import { useSettingsConfigStore } from './settings-config'
import type { AsrSegmentValue } from '@renderer/types/api'

export const useAsrStore = defineStore('asr', () => {
  const settingsConfigStore = useSettingsConfigStore()

  /** ASR 配置（从 settingsConfigStore 派生） */
  const asrConfig = computed<AsrSegmentValue | null>(() => settingsConfigStore.settings.asrModels)

  return {
    /** ASR 配置（只读派生） */
    asrConfig
  }
})