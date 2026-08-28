// ASR 语音输入 composable：基于 @ricky0123/vad-web 的 silero VAD 实时检测人声。
//
// 语音≡输入方式设计：
//   - 语音模式（voiceMode）：进入后 VAD 持续监听，每段语音转写后经 onSubmit 自动提交，与手动输入互斥。
//   - 打断统一由 sendMessage 内部处理（streaming 时先 interrupt 再 admit），useVoiceInput 只负责转写+提交，
//     不再回调 onInterrupt。是否打断由 sendMessage 依据会话状态决定，与打字场景走同一套逻辑。
//   - 两条转写链路（按默认 ASR provider 类型分流）：
//       * 火山引擎（volcengine）：走后端 WebSocket 双向流式代理（/api/asr/stream），边说边上屏——
//         张嘴发 start 开启一轮 utterance，说话中逐帧推 PCM 分片，闭嘴发 end 触发最终结果；
//         实时 partial 经 partialText 上屏，final 自动提交。
//       * 其他 provider：保留"分段录音 → 封装 WAV → 上传 → 同步转写 → 自动提交"的批式链路。
//   - 模块级单例：麦克风是全局共享硬件资源。
//   - 模型懒加载：MicVAD.new() 首次调用加载 silero ONNX + onnxruntime-web wasm（已本地化）。
//
// ponytail: 复用 vad-web 自带 utils.encodeWAV（批式链路）与 onFrameProcessed 逐帧推片（流式链路），
// 不另写 WAV 编码器；PCM16 转换仅需一个窄函数。

import { ref } from 'vue'
import type { MicVAD as MicVADType } from '@ricky0123/vad-web'
import {
  uploadAudio,
  transcribeAudio,
  blobToBase64,
  transcribeAudioBase64
} from '@renderer/api/session'
import { resolveBaseURL } from '@renderer/api/client'
import { resolveAsrDelivery } from '@renderer/api/asr-field-schemas'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'

/** 语音模式回调契约（由调用方在 start 时注入） */
export interface VoiceInputCallbacks {
  /** 语音段转写成功后的文字（调用方用于自动提交到文字聊天流程，streaming 时由 sendMessage 内部先 interrupt 再 admit） */
  onSubmit: (text: string) => void | Promise<void>
}

/** 火山引擎 provider type（对应后端 AsrProviderFactory switch case） */
const VOLCENGINE_TYPE = 'volcengine'

/** 后端双向流式 ASR WebSocket 端点路径 */
const ASR_STREAM_WS_PATH = '/api/asr/stream'

/** handler 回推的 message type */
const MSG_PARTIAL = 'partial'
const MSG_FINAL = 'final'
const MSG_ERROR = 'error'

/** 控制消息 type（前端 → 后端） */
const CTRL_START = 'start'
const CTRL_END = 'end'

/** 语音模式下按空格切换「忽略语音输入」的键值 */
const IGNORE_TOGGLE_KEY = ' '

// ponytail: 动态 import 懒加载 vad-web（CJS-only，依赖 onnxruntime-web）。
// utils 保留 module 级供批式链路 handleSpeechEnd 跨函数复用。
let utils: typeof import('@ricky0123/vad-web').utils | undefined

/** VAD 帧采样率（silero VAD 固定 16kHz） */
const VAD_SAMPLE_RATE = 16000

/** VAD 实例（懒创建，模块级单例） */
let micVad: MicVADType | null = null

/** VAD 初始化进行中的 Promise（防止重复并发初始化） */
let initPromise: Promise<MicVADType> | null = null

/** 语音模式回调（由调用方在 start 时注入） */
let callbacks: VoiceInputCallbacks | null = null

/** 流式链路 WebSocket 实例（火山引擎，进入语音模式时建立，退出时关闭） */
let streamWs: WebSocket | null = null

/** 是否处于语音模式（VAD 已 start，麦克风占用中） */
const voiceMode = ref(false)

/** 模型加载中（首次 start 拉本地模型 + wasm 期间为 true） */
const loading = ref(false)

/** 正在说话（onSpeechStart 后、onSpeechEnd 前） */
const speaking = ref(false)

/** 正在转写（批式：上传+ASR roundtrip 期间） */
const transcribing = ref(false)

// 兼容旧字段名（listening 等价 voiceMode，供 InputBar 按钮态复用）
const listening = ref(false)

/** 流式识别中的实时 partial 文本（火山引擎边说边上屏，全量替换语义） */
const partialText = ref('')

/** 「忽略语音输入」开关：语音模式下按空格切换。开启时 turn 运行期间麦克风暂停收录，turn 结束恢复。 */
const ignoreInput = ref(false)

/** turn 运行中（LLM 生成或 TTS 播报期间，由 useVoiceController 依据 isStreaming/playing 驱动） */
const turnRunning = ref(false)

/**
 * 依据「忽略开关 × turn 运行」应用 VAD 暂停/恢复：
 * - 忽略开启 && turn 运行 → pause（麦克风停止收录，TTS 播放不受影响）
 * - 其余 → resume（恢复收录）
 * 无 VAD 实例时静默跳过（状态已记录，start 后会应用）。
 */
function syncVadPauseResume(): void {
  if (!micVad) return
  const shouldPause = ignoreInput.value && turnRunning.value
  if (shouldPause) {
    if (micVad.listening) void micVad.pause()
  } else if (!micVad.listening) {
    // ponytail: vad-web 无 resume()，已初始化后 start() 即恢复监听；listening 为实时状态守卫。
    // 极端竞态（pause/start 快速交替）可能短暂错位，下一次状态变化会自愈，不做串行化。
    void micVad.start()
  }
}

/** 通知 turn 运行状态（useVoiceController 在 isStreaming/playing 变化时调用） */
function setTurnRunning(running: boolean): void {
  turnRunning.value = running
  syncVadPauseResume()
}

/** 切换「忽略语音输入」开关（语音模式下按空格触发） */
function toggleIgnoreInput(): void {
  ignoreInput.value = !ignoreInput.value
  syncVadPauseResume()
}

// 语音模式下按一下空格切换忽略开关：不 preventDefault（不干扰打字空格）、忽略按住连发（repeat）。
// ponytail: 模块级绑定一次 + voiceMode 守卫，避免重复绑定/解绑；仅语音模式激活时生效。
if (typeof window !== 'undefined') {
  window.addEventListener('keydown', (e: KeyboardEvent) => {
    if (!voiceMode.value) return
    if (e.repeat || e.key !== IGNORE_TOGGLE_KEY) return
    toggleIgnoreInput()
  })
}

/**
 * 懒初始化 VAD 实例。首次调用加载 silero 模型 + wasm（已本地化，零网络依赖）。
 * 并发调用通过 initPromise 去重。
 */
async function ensureVad(): Promise<MicVADType> {
  if (micVad) return micVad
  if (initPromise) return initPromise
  loading.value = true
  initPromise = (async () => {
    const mod = await import('@ricky0123/vad-web')
    const vad = (mod as any).default ?? mod
    const micVADCtor = vad.MicVAD as typeof import('@ricky0123/vad-web').MicVAD
    utils = vad.utils

    const ortWasmBasePath = import.meta.env.DEV
      ? '/ort-wasm/'
      : new URL('ort-wasm/', document.baseURI).href
    const vadAssetsBasePath = import.meta.env.DEV
      ? '/vad-assets/'
      : new URL('vad-assets/', document.baseURI).href

    const v = await micVADCtor.new({
      baseAssetPath: vadAssetsBasePath,
      onnxWASMBasePath: ortWasmBasePath,
      onFrameProcessed: (_probs, frame) => {
        // 流式链路：说话中逐帧推 PCM 分片到后端（仅在启用了流式 WS 且正在说话时）
        if (streamWs && streamWs.readyState === WebSocket.OPEN && speaking.value) {
          streamWs.send(floatToPCM16(frame))
        }
      },
      onSpeechEnd: (_audio) => {
        speaking.value = false
        // 打断统一由 sendMessage 内部处理（streaming 时先 interrupt 再 admit），useVoiceInput 不再触发打断。
        // VAD 的 onSpeechEnd 仅代表捕获到一段达阈值的"人声"，无法区分真实语音与 TTS 回声/瞬时噪音，
        // 提前打断会导致"无有效输入也打断"（回声误打断）。是否打断由 sendMessage 依据会话状态决定。
        if (streamWs && streamWs.readyState === WebSocket.OPEN) {
          // 闭嘴：发结束包，后端触发最终结果，final 经 WS 回推自动提交
          streamWs.send(JSON.stringify({ type: CTRL_END }))
        } else {
          // 非流式链路：批式上传 + 同步转写
          void handleSpeechEnd(_audio)
        }
      },
      onSpeechStart: () => {
        speaking.value = true
        if (streamWs && streamWs.readyState === WebSocket.OPEN) {
          // 张嘴：开启一轮新的 utterance 会话
          streamWs.send(JSON.stringify({ type: CTRL_START }))
        }
        // 打断已推迟到 onSpeechEnd（此处不再触发，避免疑似语音误打断）
      },
      onVADMisfire: () => {
        speaking.value = false
      }
    })
    micVad = v
    return v
  })().finally(() => {
    loading.value = false
    initPromise = null
  })
  return initPromise
}

/**
 * 批式链路：处理一段语音 PCM → WAV → 上传 → 转写 → onSubmit 自动提交。
 * 多段并发安全：每段独立 roundtrip；失败静默丢弃本段，不中断语音模式。
 */
async function handleSpeechEnd(audio: Float32Array): Promise<void> {
  transcribing.value = true
  try {
    const wavBuffer = utils!.encodeWAV(audio, 1, VAD_SAMPLE_RATE, 1, 16)
    const blob = new Blob([wavBuffer], { type: 'audio/wav' })
    // 按当前默认 ASR 模型的 delivery 分支：base64 直接编码推送（省去上传往返），url 走对象存储
    const delivery = resolveAsrDelivery(useSettingsConfigStore().settings.asrModels)
    let text: string
    if (delivery === 'base64') {
      const audioBase64 = await blobToBase64(blob)
      text = (await transcribeAudioBase64(audioBase64)).text
    } else {
      const { url } = await uploadAudio(blob, 'voice.wav')
      text = (await transcribeAudio(url)).text
    }
    if (text && callbacks) {
      // 识别出有效文本后才提交：避免 TTS 回声/噪音无文本误触发。
      // streaming 时的打断由 sendMessage 内部统一处理（先 interrupt 再 admit），与打字场景同一套逻辑。
      await callbacks.onSubmit(text)
    }
  } catch (e) {
    console.warn('[VoiceInput] 语音段转写失败，已跳过 | error=', e)
  } finally {
    transcribing.value = false
  }
}

/**
 * 判断默认 ASR provider 是否为火山引擎（决定走双向流式 WS 还是批式链路）。
 * 未加载 ASR 配置或读取异常时视为非流式（走批式，与旧行为一致）。
 */
function isVolcengineStream(): boolean {
  try {
    const asr = useSettingsConfigStore().settings.asrModels
    const providerKey = asr?.defaultModel?.provider
    if (!providerKey) return false
    return asr?.providers?.[providerKey]?.type === VOLCENGINE_TYPE
  } catch {
    return false
  }
}

/** 读取默认 ASR provider/model（用于流式 WS query 参数）。 */
function resolveDefaultAsrModel(): { provider?: string; model?: string } {
  try {
    const dm = useSettingsConfigStore().settings.asrModels?.defaultModel
    return dm ? { provider: dm.provider, model: dm.model } : {}
  } catch {
    return {}
  }
}

/** 构造后端流式 ASR WebSocket URL（http→ws，https→wss）。 */
function buildStreamWsUrl(): string {
  const base = resolveBaseURL().replace(/^https/, 'wss').replace(/^http/, 'ws')
  const { provider, model } = resolveDefaultAsrModel()
  const params = new URLSearchParams()
  if (provider) params.set('provider', provider)
  if (model) params.set('model', model)
  const qs = params.toString()
  return qs ? `${base}${ASR_STREAM_WS_PATH}?${qs}` : `${base}${ASR_STREAM_WS_PATH}`
}

/** 建立流式 WS 连接并绑定 partial/final/error 回推。 */
function openStreamWs(): void {
  if (streamWs) return
  try {
    const ws = new WebSocket(buildStreamWsUrl())
    streamWs = ws
    ws.onmessage = (event) => {
      try {
        const msg = JSON.parse(String(event.data))
        if (msg.type === MSG_PARTIAL && typeof msg.text === 'string') {
          partialText.value = msg.text
        } else if (msg.type === MSG_FINAL && typeof msg.text === 'string') {
          partialText.value = ''
          if (msg.text && callbacks) {
            // 识别出有效文本后才提交：避免 TTS 回声/噪音无文本误触发。
            // streaming 时的打断由 sendMessage 内部统一处理（先 interrupt 再 admit），与打字场景同一套逻辑。
            // ws.onmessage 为同步回调，用 IIFE 承接 async onSubmit。
            void (async () => {
              await callbacks.onSubmit(msg.text)
            })()
          }
        } else if (msg.type === MSG_ERROR) {
          partialText.value = ''
          console.warn('[VoiceInput] ASR 流式识别失败 | code=', msg.code, '| message=', msg.message)
        }
      } catch (e) {
        console.warn('[VoiceInput] 解析流式 ASR 回推失败 | error=', e)
      }
    }
    ws.onclose = () => {
      if (streamWs === ws) streamWs = null
    }
    ws.onerror = () => {
      if (streamWs === ws) streamWs = null
    }
  } catch (e) {
    console.warn('[VoiceInput] 建立流式 WS 失败，回退批式链路 | error=', e)
    streamWs = null
  }
}

/** 关闭流式 WS（幂等）。 */
function closeStreamWs(): void {
  if (streamWs) {
    try {
      streamWs.close()
    } catch (e) {
      console.warn('[VoiceInput] 关闭流式 WS 失败 | error=', e)
    }
    streamWs = null
  }
}

/** Float32Array(PCM float) → Int16 小端字节（PCM s16le，供流式推片）。 */
function floatToPCM16(frame: Float32Array): ArrayBuffer {
  const buffer = new ArrayBuffer(frame.length * 2)
  const view = new DataView(buffer)
  for (let i = 0; i < frame.length; i++) {
    const s = Math.max(-1, Math.min(1, frame[i]))
    view.setInt16(i * 2, s < 0 ? s * 0x8000 : s * 0x7fff, true)
  }
  return buffer
}

/** 进入语音模式：开始监听。麦克风权限被拒/模型加载失败时抛错由调用方提示。 */
async function start(cb: VoiceInputCallbacks): Promise<void> {
  callbacks = cb
  try {
    const vad = await ensureVad()
    // 火山引擎走双向流式：进入语音模式即建立 WS 连接（会话按张嘴/闭嘴逐轮开启）
    if (isVolcengineStream()) {
      openStreamWs()
    }
    await vad.start()
    voiceMode.value = true
    listening.value = true
    // 应用忽略状态：进入语音模式时若「忽略开启 && turn 运行中」立即暂停收录
    syncVadPauseResume()
  } catch (e) {
    loading.value = false
    closeStreamWs()
    console.error('[VoiceInput] 启动失败（麦克风权限被拒或模型加载失败） | error=', e)
    throw e
  }
}

/** 退出语音模式：停止监听并关闭流式 WS，保留 VAD 实例与已加载模型。 */
async function stop(): Promise<void> {
  if (micVad) {
    try {
      await micVad.pause()
    } catch (e) {
      console.warn('[VoiceInput] 暂停失败 | error=', e)
    }
  }
  closeStreamWs()
  voiceMode.value = false
  listening.value = false
  speaking.value = false
  partialText.value = ''
  // 退出语音模式：重置忽略开关与 turn 状态（下次进入语音默认不忽略）
  ignoreInput.value = false
  turnRunning.value = false
}

/** 切换语音模式（麦克风按钮点击入口）。 */
async function toggle(cb: VoiceInputCallbacks): Promise<void> {
  if (listening.value) {
    await stop()
  } else {
    await start(cb)
  }
}

/**
 * 语音输入 composable（模块级单例）。
 * 返回响应式状态与控制方法，供 InputBar 麦克风按钮绑定：
 * - voiceMode/listening/loading/speaking/transcribing 驱动按钮态与语音模式样式
 * - partialText 驱动边说边上屏的浮动气泡（火山引擎流式链路）
 * - start(cb)/toggle(cb)：进入/切换语音模式，cb 提供 onSubmit（自动提交，streaming 时由 sendMessage 内部先 interrupt 再 admit）
 */
export function useVoiceInput() {
  return {
    /** 是否处于语音模式 */
    voiceMode,
    /** 是否在监听（兼容旧字段名，等价 voiceMode） */
    listening,
    /** 模型加载中 */
    loading,
    /** 正在说话 */
    speaking,
    /** 正在转写 */
    transcribing,
    /** 流式识别中的实时 partial 文本（空串表示无气泡） */
    partialText,
    /** 「忽略语音输入」开关是否开启（语音模式下按空格切换） */
    ignoreInput,
    /** 进入语音模式 */
    start,
    /** 退出语音模式 */
    stop,
    /** 切换语音模式 */
    toggle,
    /** 通知 turn 运行状态（useVoiceController 在 isStreaming/playing 变化时调用） */
    setTurnRunning
  }
}