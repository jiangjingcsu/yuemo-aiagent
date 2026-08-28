/**
 * useVoiceInput 语音模式行为测试。
 *
 * 只测纯回调接线（转写文字→onSubmit 自动提交），
 * 不实际加载 silero/ONNX（mock 掉 @ricky0123/vad-web 与上传转写）。
 * 用 vi.resetModules + 动态 import 保证每个用例拿到干净的模块单例状态。
 *
 * 打断逻辑已下沉到 sendMessage 内部（streaming 时先 interrupt 再 admit），
 * useVoiceInput 不再回调 onInterrupt，故此处不再测打断时序。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'

// 捕获 vad-web 回调的容器（模块级，mock 工厂内写入，测试内读取）
let vadOpts: { onSpeechEnd: (a: Float32Array) => void; onSpeechStart: () => void } | null = null

// 模拟 MicVAD 实例：listening 为实时监听状态，pause/start 同步翻转（对齐 vad-web 语义）
let vadHandle: {
  listening: boolean
  start: ReturnType<typeof vi.fn>
  pause: ReturnType<typeof vi.fn>
} | null = null

vi.mock('@ricky0123/vad-web', () => ({
  default: {
    utils: { encodeWAV: () => new ArrayBuffer(8) },
    MicVAD: {
      new: vi.fn(async (opts: any) => {
        vadOpts = opts
        vadHandle = {
          listening: true,
          start: vi.fn(async () => {
            vadHandle!.listening = true
          }),
          pause: vi.fn(async () => {
            vadHandle!.listening = false
          })
        }
        return vadHandle
      })
    }
  }
}))

vi.mock('@renderer/api/session', () => ({
  uploadAudio: vi.fn(async () => ({ url: 'http://x/voice.wav' })),
  transcribeAudio: vi.fn(async () => ({ text: '转写文字' })),
  blobToBase64: vi.fn(async () => 'base64data'),
  transcribeAudioBase64: vi.fn(async () => ({ text: '转写文字' }))
}))

// 屏蔽 settings store 的 Pinia 依赖：返回无默认 ASR 模型，触发批式链路（投递方式默认 base64 → transcribeAudioBase64 已 mock）
vi.mock('@renderer/stores/settings-config', () => ({
  useSettingsConfigStore: () => ({ settings: { asrModels: null } })
}))

// 因为是动态 import，需在 beforeEach 重置模块单例
async function loadComposable() {
  vi.resetModules()
  vadOpts = null
  vadHandle = null
  return await import('./useVoiceInput')
}

describe('useVoiceInput 语音模式', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('转写成功后调用 onSubmit 自动提交文字', async () => {
    const mod = await loadComposable()
    const { useVoiceInput } = mod
    const { start } = useVoiceInput()
    const onSubmit = vi.fn()
    await start({ onSubmit })

    // 模拟一段语音结束 → 批式转写（mock 返回 '转写文字'）→ 自动提交
    vadOpts!.onSpeechEnd(new Float32Array(1600))
    await vi.waitFor(() => expect(onSubmit).toHaveBeenCalled())
    expect(onSubmit).toHaveBeenCalledWith('转写文字')
  })

  it('用户开口（onSpeechStart）与 onSpeechEnd 均不直接提交，仅识别出文本后才 onSubmit', async () => {
    const mod = await loadComposable()
    const { useVoiceInput } = mod
    const { start } = useVoiceInput()
    const onSubmit = vi.fn()
    await start({ onSubmit })

    // onSpeechStart 仅疑似语音，不应提交
    vadOpts!.onSpeechStart()
    expect(onSubmit).not.toHaveBeenCalled()

    // onSpeechEnd 仅代表 VAD 捕获到语音段，尚未转写，不应提交（回声/噪音无文本时不提交）
    vadOpts!.onSpeechEnd(new Float32Array(1600))
    expect(onSubmit).not.toHaveBeenCalled()

    // 转写识别出有效文本后才提交
    await vi.waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1))
  })

  it('start 后 voiceMode 为 true，stop 后为 false', async () => {
    const mod = await loadComposable()
    const { useVoiceInput } = mod
    const { start, stop, voiceMode } = useVoiceInput()
    await start({ onSubmit: vi.fn() })
    expect(voiceMode.value).toBe(true)
    await stop()
    expect(voiceMode.value).toBe(false)
  })

  it('忽略输入开启且 turn 运行中时暂停 VAD 收录，turn 结束自动恢复', async () => {
    const mod = await loadComposable()
    const { useVoiceInput } = mod
    const { start, setTurnRunning, ignoreInput } = useVoiceInput()
    await start({ onSubmit: vi.fn() })
    expect(vadHandle!.listening).toBe(true)

    // 未开启忽略：turn 运行不暂停（正常对话时 LLM 生成期间仍可说话打断）
    setTurnRunning(true)
    expect(vadHandle!.listening).toBe(true)

    // 开启忽略 + turn 运行 → 麦克风暂停收录
    ignoreInput.value = true
    setTurnRunning(true)
    expect(vadHandle!.listening).toBe(false)

    // turn 结束 → 恢复收录
    setTurnRunning(false)
    expect(vadHandle!.listening).toBe(true)

    // 忽略开启但 turn 未运行 → 保持监听（只影响 turn 运行期间）
    setTurnRunning(true)
    expect(vadHandle!.listening).toBe(false)
    setTurnRunning(false)
    expect(vadHandle!.listening).toBe(true)
  })

  it('退出语音模式后重置忽略开关与 turn 状态', async () => {
    const mod = await loadComposable()
    const { useVoiceInput } = mod
    const { start, stop, setTurnRunning, ignoreInput } = useVoiceInput()
    await start({ onSubmit: vi.fn() })
    ignoreInput.value = true
    setTurnRunning(true)
    expect(vadHandle!.listening).toBe(false)

    await stop()
    // 下次进入语音默认不忽略：开关与 turn 状态均复位
    expect(ignoreInput.value).toBe(false)
    expect(vadHandle!.listening).toBe(false)
  })
})