// TTS 音频播放器：按 audioId 聚合 base64 音频块，用 Web Audio API（decodeAudioData + AudioBufferSourceNode）
// 按分段序号顺序解码播放。SSE 实时与历史回放统一走该路径。
//
// 后端 TtsStreamingService 按 step 产生 4 种音频事件：
//   AudioStarted -> AudioDelta(N) -> AudioEnded
//   AudioStarted -> AudioDelta(N) -> AudioFailed
//
// 设计约束（音频事件与 turn/step/session 生命周期解耦后）：
//   - audioId 为 per-step 独立 ID，一个 step 视为一个播放流；step 内多个分段（segmentId）共享同一 audioId。
//   - segmentId 为音频流内从 0 起连续递增的 int 序号（IntIdentifier）。多个分段由后端并发异步合成，
//     到达顺序与序号顺序不一致，前端按 segmentId 缓冲、按序号连续性顺序播放，避免「谁先到播谁」导致乱序。
//   - 同一 audioId 下新分段（AudioStarted）到达时【不重置】播放队列（仅登记分段开始），
//     保证「说话过程中后续分段不打断前一分段」。
//   - 单一播放限制：播放器是全局单例，同一时刻仅一个 session 发声。
//     通过 activeSessionId 暴露当前发声的 session，供切换 session / 开关声音时做硬性阻止。
//   - 全 session 串行：audioId 由 OrderedId.ascending() 生成，创建顺序 = step 顺序，其字符串序即播放先后序。
//     同一 session 内，更小 audioId 的流未播完时，更大 audioId 的流只缓冲不播放；前一流播完（被清理）后
//     才轮到下一流播放（跨 turn 也串行）。门控集中在 startNext：播放前判定本流是否为同 session 内最小未完成流。
//
// 播放路径（历史回放与 SSE 实时统一 Web Audio API）：
//   - 历史回放：用户显式回听，按 AudioEnded.meta.audioRef 拉取持久化文件字节，整段 decodeAudioData 播放。
//   - SSE 实时：一个 segment 的多个 AudioDelta base64 累积成完整文件字节后整段 decodeAudioData 播放。
//   - 为什么统一用 Web Audio 而非 <audio>：<audio> 元素在「后台隐藏 + 连续切换 blob」场景下，
//     Chromium/Electron 存在「currentTime 走满但无声」的缺陷——解码、媒体时间线、事件流（canplay/
//     timeupdate/onended）全部正常，但音频输出管线没有真正送声到设备，且间歇性发作（重启后能播的段会变，
//     同一文件外部播放器与 decodeAudioData 均正常）。历史回放 seg_1/seg_2 与 SSE 实时部分无声皆源于此。
//     decodeAudioData 走独立解码器，输出确定可靠，两路径均已验证可 100% 出声。
//   - AEC 说明（ponytail: 需实测复验）：<audio> 曾被引入以借助浏览器 AEC 输出参考信号消除回音。
//     统一改 Web Audio 后，输出经 ctx.destination 混入系统默认输出，Chromium 的 AEC 参考同样采集该
//     输出流；若语音模式下 TTS 再次漏进麦克风形成自听循环，再评估恢复 <audio> 或改走 MediaStream 路由。
//
// 顺序播放机制：
//   - 每个 segment 的 delta 先累积到 seg.chunks；该 segment 闭合（AudioEnded/AudioFailed）后，
//     把 chunks 拼接成完整文件字节（ArrayBuffer）入队，并推进 nextSegment。按序号闭合（缺失中间分段时等待）。
//   - startNext 按队列 FIFO 用 Web Audio 逐段解码播放，上一段播完（source.onended）再播下一段。
//   - 不做 segment 内部分入队：decodeAudioData 需要完整容器（文件头），中间切块无法解码，
//     必须等 AudioEnded 后整段合成（因此放弃 <audio> 时代的 PARTIAL_FLUSH 首音流式优化）。
//
// 静音控制已移除：TTS 开关已 per-session 化，由 tts store toggleTts 委托 session store 修改
// 当前会话的 ttsEnabled（后端 session.meta 持久化）。关闭后后端 TtsRequesterFactory 返回 NoOp，
// 不再推送 Audio 事件，播放器自然空闲。不再需要在播放器层做静音过滤。
//
// ponytail: 模块级单例（非 per-component composable），因为音频输出是全局唯一的硬件资源
// 占用者。playing 状态用 Vue ref 暴露，供 InputBar 按钮显示脉冲动画。

import { ref } from 'vue'

/** 流空闲超时（毫秒）：兜底清理用的判定阈值，见 {@link ensureIdleScanner} */
const STREAM_IDLE_TIMEOUT_MS = 60_000
/** 空闲扫描周期（毫秒）：周期性扫描所有音频流，清理空闲超时的流，防止事件缺失导致内存泄漏 */
const STREAM_SCAN_INTERVAL_MS = 10_000

/** 单个分段（一个 segmentId）的累积状态 */
interface SegmentState {
  /** 本分段累积的 base64 音频块（闭合时拼接成完整文件字节） */
  chunks: string[]
  /** 本分段是否已收到 AudioEnded（闭合） */
  ended: boolean
  /** 本分段是否已收到 AudioFailed（跳过，不阻塞后续分段顺序） */
  failed: boolean
}

/**
 * 单个音频流（一个 step = 一个 audioId = 一个流）的内部状态。
 *
 * 队列存放各分段闭合后合成的完整音频字节（ArrayBuffer），startNext 用 Web Audio API 逐段
 * decodeAudioData 解码播放。同一时刻仅一个流真正发声（由 isEligibleToPlay 串行门控保证）。
 */
interface StreamState {
  /** 待播放的完整音频字节队列（FIFO，每项是一个完整 segment 的音频文件字节） */
  queue: ArrayBuffer[]
  /**
   * 预解码缓冲：已从 queue 取出并完成解码的段（FIFO，与播放顺序对齐）。
   * 段 N 播放期间并行解码段 N+1，消除段间 10~200ms 的解码停顿，让连续播报更接近真人说话。
   */
  decoded: AudioBuffer[]
  /** 在飞的单个预解码任务（同一时刻最多一个，防止解码与播放抢资源） */
  decoding: Promise<AudioBuffer | null> | null
  /** 当前是否在播放某段 */
  playing: boolean
  /** 已开始但尚未 ended/failed 的分段数（AudioStarted 递增，AudioEnded/AudioFailed 递减） */
  pendingSegments: number
  /** 按 segmentId 累积音频与闭合状态（多分段并发乱序时据此按序号顺序播放） */
  segments: Map<number, SegmentState>
  /** 下一个应闭合/播放的分段序号（从 0 起，闭合的分段才被合成入队并推进） */
  nextSegment: number
  /**
   * 最近一次音频事件（AudioStarted/AudioDelta/AudioEnded）到达的时间戳（ms）。
   *
   * 用于空闲超时兜底：若某流长期未收到任何事件且处于空闲（未播放 + 队列空），
   * 说明事件缺失（如 AudioEnded 丢失），由 {@link ensureIdleScanner} 周期性扫描清理。
   * 该判定仅基于音频流自身活动，与 turn/step/session 生命周期无关——音频可能晚于
   * step/turn 结束才到达，故不能以 turn/step 结束作为清理依据。
   */
  lastActivityAt: number
  /** 该音频流所属的 session ID（用于单一播放限制判定） */
  sessionId: string
}

/** 当前是否有任一音频流在播放（驱动 InputBar 按钮脉冲动画） */
const playing = ref(false)

/** 当前正在发声的 session ID（任一音频流在播放时为其 sessionId，空闲时为 null） */
const activeSessionId = ref<string | null>(null)

/** 当前正在播放的 audioId 列表（供历史回放按钮显示"播放中"态） */
const playingAudioIds = ref<string[]>([])

/** per-audioId 流状态 */
const streams = new Map<string, StreamState>()

/**
 * 被 stopAll 时记录的 audioId 集合（中断场景专用）。
 *
 * 后端 interrupt 不取消正在执行的 TTS，旧 turn 的音频事件仍会通过 SSE 到达。
 * 若不抑制，这些迟到事件会重建旧流（audioId 更小），通过 isEligibleToPlay 串行门控
 * 阻塞新 turn 的音频播放。新 turn 的音频事件（audioId 不在此集合）到达时自动清空。
 */
const interruptedAudioIds = new Set<string>()

/**
 * SSE 实时播放专用 AudioContext（懒创建，复用）。
 *
 * 与历史回放共用同一条 Web Audio 解码播放路径（规避 <audio> 元素「currentTime 走满但无声」缺陷）。
 * AEC 依赖需实测复验（见文件头 AEC 说明）。
 */
let liveAudioContext: AudioContext | null = null
/** 正在路由到 AudioContext 的实时播放源节点（stopAll 时逐个 stop） */
let liveSources: AudioBufferSourceNode[] = []
/** 是否被 stopAll 打断（打断后抑制在途播放的收尾动作） */
let liveStopped = false

/**
 * 历史回放专用 AudioContext（懒创建，复用）。
 *
 * 历史回放是用户显式回听，无 AEC 需求（见文件头注释），走 Web Audio API
 * （decodeAudioData + AudioBufferSourceNode）确定性解码播放。
 * 这规避了 Chromium/Electron 的 <audio> 连续切 blob 时"currentTime 走满但无声"的缺陷
 * （历史回放 seg_1/seg_2 无声问题的根因）。
 */
let historyAudioContext: AudioContext | null = null
/** 正在路由到 AudioContext 的历史回放源节点（stopAll 时逐个 stop） */
let historySources: AudioBufferSourceNode[] = []
/** 是否为历史回放发声（stopAll 打断时为 true，用于抑制 finally 复位播放标记） */
let historyStopped = false

/** 空闲扫描定时器句柄（懒启动，无流时自动停止） */
let idleScanner: ReturnType<typeof setInterval> | null = null

/**
 * 空闲扫描：周期性清理长时间无任何音频事件且处于空闲的流。
 *
 * 兜底场景：正常闭合由 maybeCleanupStream（事件配对 + 播放状态）完成，但当事件缺失
 * （如 AudioEnded 丢失、SSE 断线期间）时，流会被 pendingSegments 卡住不清理，长期驻留
 * 造成内存泄漏。本扫描仅依赖音频流【自身】的 lastActivityAt 与空闲状态，与 turn/step/session
 * 生命周期完全无关——音频可在 step/turn 结束后才到达，故绝不以这些结束事件作为清理依据。
 *
 * 只清理"空闲"流（未播放 + 队列空），正在播放或队列有内容的流不打断。
 */
function ensureIdleScanner(): void {
  if (idleScanner) return
  idleScanner = setInterval(() => {
    const now = Date.now()
    for (const [audioId, s] of streams) {
      if (!s.playing && s.queue.length === 0 && now - s.lastActivityAt >= STREAM_IDLE_TIMEOUT_MS) {
        cleanupStream(audioId)
      }
    }
    // 无流时停止扫描，避免空转
    if (streams.size === 0) {
      if (idleScanner) {
        clearInterval(idleScanner)
        idleScanner = null
      }
    }
  }, STREAM_SCAN_INTERVAL_MS)
}

/**
 * base64 字符串 -> ArrayBuffer（完整音频文件字节，供 decodeAudioData 解码）。
 *
 * Web Audio 的 decodeAudioData 从字节自身识别容器格式（wav/mp3），无需前端额外指定 MIME。
 */
function base64ToArrayBuffer(base64: string): ArrayBuffer {
  const binaryString = atob(base64)
  const len = binaryString.length
  const bytes = new Uint8Array(len)
  for (let i = 0; i < len; i++) {
    bytes[i] = binaryString.charCodeAt(i)
  }
  return bytes.buffer
}

/** 更新全局 playing 标记、activeSessionId 与 playingAudioIds（任一 stream 在播放即为对应 session 发声） */
function updatePlayingFlag(): void {
  const playingEntries = Array.from(streams.entries()).filter(([, s]) => s.playing)
  playing.value = playingEntries.length > 0
  activeSessionId.value = playingEntries.length > 0 ? playingEntries[0][1].sessionId : null
  playingAudioIds.value = playingEntries.map(([id]) => id)
}

/**
 * 释放某流资源：清空待播队列与各分段累积（ArrayBuffer 由 GC 回收，无需显式释放）。
 *
 * 在途的实时播放源节点由 stopAll 统一 stop（cleanupStream 仅发生在未播放的空闲流上，
 * 不存在在途 source）。
 */
function releaseStreamResources(stream: StreamState): void {
  stream.queue = []
  stream.decoded = []
  stream.decoding = null
  stream.segments.clear()
  stream.nextSegment = 0
}

/** 清理指定 audioId 的流状态（从 Map 移除并更新 playing 标记） */
function cleanupStream(audioId: string): void {
  const removed = streams.get(audioId)
  const sessionId = removed?.sessionId
  if (removed) releaseStreamResources(removed)
  streams.delete(audioId)
  updatePlayingFlag()
  // 全 session 串行推进：更小 audioId 的流已播完被清理，重放同 session 剩余流，
  // 让下一个应播流（同 session 内最小未完成流）开始播放。
  if (sessionId) {
    const pending = Array.from(streams.entries())
      .filter(([, s]) => s.sessionId === sessionId && !s.playing)
      .map(([id]) => id)
      .sort((a, b) => (a < b ? -1 : a > b ? 1 : 0))
    for (const id of pending) {
      const s = streams.get(id)
      if (s && !s.playing) void startNext(id)
    }
  }
}

/**
 * 流清理判定：仅当"未在播放 + 队列空 + 无未闭合分段"时才清理。
 *
 * 覆盖 onDelta（合成完成后）、onEnded、startNext（队列耗尽）、tryAssemble 四处清理时机，
 * 统一收敛判定逻辑，避免 AUDIO_ENDED 先于 AudioDelta 到达时把流提前清掉。
 */
function maybeCleanupStream(audioId: string): void {
  const s = streams.get(audioId)
  if (!s) return
  if (!s.playing && s.queue.length === 0 && s.pendingSegments === 0) {
    cleanupStream(audioId)
  }
}

/**
 * 播放下一个分段（Web Audio API 确定性解码播放，支持预解码缓冲）。
 *
 * 取段顺序：预解码缓冲（decoded，零等待）-> 在飞的预解码（decoding）-> 同步解码队头（首段路径）。
 * 段 N 播放期间由 {@link schedulePrefetch} 并行解码段 N+1，消除段间解码停顿。
 * 队列空时：若已无未闭合分段则清理，否则等待后续分段。
 * 用 AudioContext.decodeAudioData 整段解码后经 AudioBufferSourceNode 播放，
 * 规避 <audio> 元素在隐藏/连续切换场景下"currentTime 走满但无声"的缺陷
 * （历史回放 seg_1/seg_2 与 SSE 实时部分无声的共同根因）。
 */
async function startNext(audioId: string): Promise<void> {
  const stream = streams.get(audioId)
  if (!stream) {
    console.log('[TTS-PLAYER] startNext 流不存在', { audioId })
    return
  }

  // 全 session 串行门控：同 session 内若有更小 audioId（更早 step）的流仍未播完，本流只缓冲不播放。
  // 更小流播完被清理时，由 cleanupStream 重放本 session 剩余流触发本流播放。
  if (!isEligibleToPlay(audioId)) {
    console.log('[TTS-PLAYER] startNext 被串行门控阻止', { audioId })
    stream.playing = false
    return
  }

  // 立即置为播放中（同步），避免异步取段/解码期间被 tryAssemble 重复触发
  stream.playing = true
  updatePlayingFlag()

  // 取段：预解码缓冲 -> 等待在飞预解码落地 -> 同步解码队头（注意：不可在此主动 pull decoding）。
  // 原因：schedulePrefetch 的解码 promise 完成后会把 buffer 回写进 decoded，若 startNext 再直接取走同一
  // promise，buffer 会在 decoded 残留一份，下一轮 startNext 会把同一缓冲二次播放（login 后复现的根因）。
  let audioBuffer = stream.decoded.shift() ?? null
  if (!audioBuffer && stream.decoding) {
    await stream.decoding
    audioBuffer = stream.decoded.shift() ?? null
  }
  if (!audioBuffer && stream.queue.length > 0) {
    audioBuffer = await decodeLiveAudio(stream.queue.shift()!)
  }
  if (!audioBuffer) {
    if (stream.queue.length > 0 || stream.decoded.length > 0 || stream.decoding) {
      // 解码失败被丢弃但后续还有段：继续驱动（避免整流卡死）
      return startNext(audioId)
    }
    // 队列空：若已无未闭合分段则清理，否则等待后续分段合成入队
    console.log('[TTS-PLAYER] startNext 队列空', { audioId, pendingSegments: stream.pendingSegments })
    stream.playing = false
    updatePlayingFlag()
    maybeCleanupStream(audioId)
    return
  }

  // 新一轮播放开始，清除 stopAll 的中断标记（stopAll 会清空 streams，此处必然是存活的新流）
  liveStopped = false

  try {
    if (!liveAudioContext) {
      liveAudioContext = new AudioContext()
    }
    const ctx = liveAudioContext
    if (ctx.state !== 'running') {
      try {
        await ctx.resume()
      } catch {
        // resume 失败（如被浏览器策略阻止）时继续尝试播放，交由下方异常处理
      }
    }
    // 取段期间流可能被清理（stopAll / cleanupStream），放弃播放过期请求
    if (streams.get(audioId) !== stream) {
      console.log('[TTS-PLAYER] 取段完成但流已清理，放弃播放', { audioId })
      return
    }
    if (liveStopped) return
    // 当前段开始播放，同时预解码下一段（若已入队），实现段间零解码停顿
    schedulePrefetch(stream)
    const src = ctx.createBufferSource()
    src.buffer = audioBuffer
    src.connect(ctx.destination)
    liveSources.push(src)
    console.log('[TTS-PLAYER] live 开始播放', {
      audioId,
      duration: audioBuffer.duration,
      queuedSegments: stream.queue.length
    })
    await new Promise<void>((resolve) => {
      src.onended = () => resolve()
      src.start()
    })
    const idx = liveSources.indexOf(src)
    if (idx >= 0) liveSources.splice(idx, 1)
    console.log('[TTS-PLAYER] live 播放完成', { audioId, duration: audioBuffer.duration })
  } catch (err) {
    console.error('[TTS-PLAYER] live 解码/播放失败', {
      audioId,
      name: (err as Error)?.name,
      message: (err as Error)?.message
    })
  } finally {
    // 仅在流仍存在时复位播放标记并播下一段（stopAll 清空 streams 后不再触碰，避免复活已中断流）
    if (streams.get(audioId) === stream) {
      stream.playing = false
      updatePlayingFlag()
      void startNext(audioId)
    }
  }
}

/**
 * 实时音频解码（失败返回 null 由调用方丢弃该段）。
 *
 * decodeAudioData 在 AudioContext suspended 状态下同样可用（解码不依赖运行态），
 * 因此预解码路径无需 resume；播放路径在 startNext 中统一 resume。
 */
async function decodeLiveAudio(data: ArrayBuffer): Promise<AudioBuffer | null> {
  try {
    if (!liveAudioContext) {
      liveAudioContext = new AudioContext()
    }
    return await liveAudioContext.decodeAudioData(data)
  } catch (err) {
    console.error('[TTS-PLAYER] 解码失败，丢弃该段', {
      name: (err as Error)?.name,
      message: (err as Error)?.message
    })
    return null
  }
}

/**
 * 预取解码下一段：把队头的完整音频字节并行解码进 decoded 缓冲。
 *
 * 同一时刻最多一个在飞解码（decoding 非空时跳过），decoded 已有内容时不重复预取。
 * 流被清理后 promise 完成时仅写入已脱离 Map 的对象，无副作用。
 */
function schedulePrefetch(stream: StreamState): void {
  if (stream.decoding || stream.decoded.length > 0) return
  if (stream.queue.length === 0) return
  if (!liveAudioContext) return // context 未创建：留给 startNext 首段路径创建后再预取
  const data = stream.queue.shift()!
  stream.decoding = decodeLiveAudio(data).then((buffer) => {
    stream.decoding = null
    if (buffer) stream.decoded.push(buffer)
    return buffer
  })
}

/**
 * 判定某流是否可播放（全 session 串行门控的判定依据）。
 *
 * audioId 由 OrderedId.ascending() 生成，字符串序即 step 创建先后序。同一 session 内，若存在
 * audioId 更小（更早 step）且仍在 {@link streams} 中的流，说明它尚未播完（未清理），本流必须等待——
 * 只有当自己是同 session 内最小未完成流时才可播放。
 */
function isEligibleToPlay(audioId: string): boolean {
  const stream = streams.get(audioId)
  if (!stream) return false
  for (const [id, s] of streams) {
    if (s !== stream && s.sessionId === stream.sessionId && id < audioId) {
      return false
    }
  }
  return true
}

/**
 * 新建音频流（AudioStarted 首次出现或 AudioDelta 兜底创建时）。
 */
function createStream(sessionId: string, audioId: string): StreamState {
  const stream: StreamState = {
    queue: [],
    decoded: [],
    decoding: null,
    playing: false,
    pendingSegments: 0,
    segments: new Map(),
    nextSegment: 0,
    lastActivityAt: Date.now(),
    sessionId
  }
  streams.set(audioId, stream)
  ensureIdleScanner()
  return stream
}

/** 获取（不存在则创建）某 audioId 的流 */
function getOrCreateStream(sessionId: string, audioId: string): StreamState {
  let stream = streams.get(audioId)
  if (!stream) {
    stream = createStream(sessionId, audioId)
  }
  return stream
}

/** 确保某分段在流中登记（不存在则初始化） */
function ensureSegment(stream: StreamState, segmentId: number): SegmentState {
  let seg = stream.segments.get(segmentId)
  if (!seg) {
    seg = { chunks: [], ended: false, failed: false }
    stream.segments.set(segmentId, seg)
  }
  return seg
}

/**
 * 尝试按分段序号闭合并合成音频字节入队。
 *
 * 推进规则（按 nextSegment 顺序）：
 * - failed 分段：直接跳过，推进 nextSegment（不产音频）；
 * - ended 分段：把累积 chunks 拼接成完整文件字节（ArrayBuffer）入队，推进 nextSegment；
 * - 未闭合分段：等待后续 delta 或 AudioEnded（decodeAudioData 需完整容器，不做 segment 内部分入队）。
 *
 * 不做 PARTIAL_FLUSH 流式优化：中间切块（无文件头）无法被 decodeAudioData 解码，必须等
 * AudioEnded 后整段合成。每段现为单条完整 delta + 紧随其后的 AudioEnded，首音延迟可接受。
 */
function tryAssemble(audioId: string): void {
  const stream = streams.get(audioId)
  if (!stream) return

  let advanced = false
  for (;;) {
    const seg = stream.segments.get(stream.nextSegment)
    // 缺失中间分段：等待（不推进，避免跳序）
    if (!seg) break
    // 失败分段：跳过，推进
    if (seg.failed) {
      stream.segments.delete(stream.nextSegment)
      stream.nextSegment++
      advanced = true
      continue
    }
    // 已闭合：把累积 chunks 拼接成完整文件字节入队，推进 nextSegment
    if (seg.ended) {
      if (seg.chunks.length > 0) {
        const data = base64ToArrayBuffer(seg.chunks.join(''))
        stream.queue.push(data)
        console.log('[TTS-PLAYER] tryAssemble 入队完整音频 (segment 闭合)', {
          audioId,
          segmentId: stream.nextSegment,
          queueLen: stream.queue.length,
          bytes: data.byteLength,
          playing: stream.playing
        })
      }
      stream.segments.delete(stream.nextSegment)
      stream.nextSegment++
      advanced = true
      continue
    }
    // 未闭合：等待后续 delta 或 AudioEnded
    break
  }

  if (advanced) {
    // 新闭合入队的段尽早预解码：播放中为下一段备好（零解码停顿），被门控时提前就绪
    schedulePrefetch(stream)
    if (!stream.playing) {
      console.log('[TTS-PLAYER] tryAssemble 触发 startNext', { audioId, queueLen: stream.queue.length })
      void startNext(audioId)
    }
  }
}

/**
 * 音频流开始（对应 AudioStarted）。
 *
 * 一个 step = 一个 audioId = 一个流；step 内多个分段共享 audioId。
 * 因此已有流时【不重置】播放队列（仅登记新分段），保证前一分段不被截断。
 * 仅当 audioId 首次出现（新 step）时才创建流。
 *
 * @param format 后端下发格式（wav/mp3 等）。Web Audio 的 decodeAudioData 从字节自识别容器格式，
 *               无需再据 format 做 MIME 映射，故仅保留参数以维持 audio 事件转发契约。
 */
function onStarted(sessionId: string, audioId: string, segmentId: number, _format?: string): void {
  // 忽略被中断 turn 的迟到音频事件（后端 interrupt 不取消正在执行的 TTS）
  if (interruptedAudioIds.has(audioId)) {
    console.log('[TTS-PLAYER] onStarted 忽略被中断 turn 的迟到事件', { audioId, segmentId })
    return
  }
  // 新 turn 的音频到达，清空中断记录（旧 turn 的迟到事件不再可能到达）
  if (interruptedAudioIds.size > 0) {
    interruptedAudioIds.clear()
  }
  const stream = getOrCreateStream(sessionId, audioId)
  // 登记（或重置）该分段：segmentId 为音频流内从 0 起连续序号，正常不重复
  ensureSegment(stream, segmentId)
  stream.pendingSegments++
  stream.lastActivityAt = Date.now()
}

/** 音频流增量（对应 AudioDelta，base64 音频字节）：累积到所在分段，闭合后由 tryAssemble 合成播放 */
async function onDelta(sessionId: string, audioId: string, segmentId: number, audioBase64: string): Promise<void> {
  // 忽略被中断 turn 的迟到音频事件
  if (interruptedAudioIds.has(audioId)) {
    console.log('[TTS-PLAYER] onDelta 忽略被中断 turn 的迟到事件', { audioId, segmentId })
    return
  }
  const stream = getOrCreateStream(sessionId, audioId)
  const seg = ensureSegment(stream, segmentId)
  console.log('[TTS-PLAYER] onDelta 进入', {
    sessionId,
    audioId,
    segmentId,
    base64Len: audioBase64?.length,
    segEnded: seg.ended,
    segFailed: seg.failed
  })
  // 已闭合（AudioEnded 先于本 delta 到达）的分段不再累积——避免改动已合成入队的音频
  if (seg.ended || seg.failed) {
    console.log('[TTS-PLAYER] onDelta 分段已闭合，跳过累积', { audioId, segmentId })
    return
  }
  seg.chunks.push(audioBase64)
  stream.lastActivityAt = Date.now()
  tryAssemble(audioId)
  maybeCleanupStream(audioId)
}

/**
 * 音频流结束（对应 AudioEnded）：闭合当前分段，合成可播分段，全部播完且队列空时清理。
 *
 * 一个 step 可能有多个分段，每个分段各自闭合；需等所有分段都闭合、所有队列播完才清理流。
 *
 * 忽略被中断 turn 的迟到事件（与 onStarted/onDelta 一致）：stopAll 后该 audioId 可能被 playHistory
 * 历史回放复用创建新流，迟到的 live AudioEnded 若不拦截会误减新流的 pendingSegments 并触发提前清理，
 * 导致历史回放无声（问题3根因）。
 */
function onEnded(_sessionId: string, audioId: string, segmentId: number): void {
  // 忽略被中断 turn 的迟到事件
  if (interruptedAudioIds.has(audioId)) {
    console.log('[TTS-PLAYER] onEnded 忽略被中断 turn 的迟到事件', { audioId, segmentId })
    return
  }
  const stream = streams.get(audioId)
  if (!stream) return
  const seg = stream.segments.get(segmentId)
  if (seg) seg.ended = true
  stream.pendingSegments = Math.max(0, stream.pendingSegments - 1)
  stream.lastActivityAt = Date.now()
  tryAssemble(audioId)
  maybeCleanupStream(audioId)
}

/**
 * 音频流失败（对应 AudioFailed）：标记分段失败（跳过，不阻塞后续分段顺序），并按需清理流。
 *
 * 忽略被中断 turn 的迟到事件（与 onEnded 同理）。
 */
function onFailed(_sessionId: string, audioId: string, segmentId: number): void {
  // 忽略被中断 turn 的迟到事件
  if (interruptedAudioIds.has(audioId)) {
    console.log('[TTS-PLAYER] onFailed 忽略被中断 turn 的迟到事件', { audioId, segmentId })
    return
  }
  const stream = streams.get(audioId)
  if (!stream) return
  const seg = stream.segments.get(segmentId)
  if (seg) seg.failed = true
  stream.pendingSegments = Math.max(0, stream.pendingSegments - 1)
  stream.lastActivityAt = Date.now()
  tryAssemble(audioId)
  maybeCleanupStream(audioId)
}

/**
 * 历史音频回放（按字节播放）。
 *
 * 历史回放是用户显式回听，无 AEC 需求（见文件头注释），走 Web Audio API
 * （AudioContext.decodeAudioData + AudioBufferSourceNode）确定性解码播放。
 *
 * 一个 step 的多个分段（segmentId）对应多个 buffer，按分段顺序（历史事件流已按序号排列）
 * 依次解码播放，视为同一 audioId 流 FIFO 播放。
 *
 * @param sessionId 该音频流所属的 session ID
 * @param audioId 音频流 ID（per-step）
 * @param buffers 各分段的音频字节（按分段顺序）
 */
async function playHistory(sessionId: string, audioId: string, buffers: ArrayBuffer[]): Promise<void> {
  if (buffers.length === 0) return

  // 单一播放限制：若已有其他 session 在发声则跳过（调用方 playTurnAudio 已先 stopAll，正常无冲突）
  if (activeSessionId.value && activeSessionId.value !== sessionId) {
    console.log('[TTS-PLAYER] playHistory 被单一播放限制阻止', { sessionId, activeSessionId: activeSessionId.value })
    return
  }

  if (!historyAudioContext) {
    historyAudioContext = new AudioContext()
  }
  const ctx = historyAudioContext
  if (ctx.state !== 'running') {
    await ctx.resume()
  }
  historyStopped = false
  playing.value = true
  activeSessionId.value = sessionId
  playingAudioIds.value = [audioId]

  try {
    for (const ab of buffers) {
      if (historyStopped) break
      // decodeAudioData 会 detach 传入的 ArrayBuffer，需 slice 出副本
      const audioBuffer = await ctx.decodeAudioData(ab.slice(0))
      if (historyStopped) break
      const src = ctx.createBufferSource()
      src.buffer = audioBuffer
      src.connect(ctx.destination)
      historySources.push(src)
      await new Promise<void>((resolve) => {
        src.onended = () => resolve()
        src.start()
      })
      const idx = historySources.indexOf(src)
      if (idx >= 0) historySources.splice(idx, 1)
    }
  } finally {
    // 正常播完（未被 stopAll 打断）时复位发声标记
    if (!historyStopped) {
      playing.value = false
      activeSessionId.value = null
      playingAudioIds.value = []
    }
  }
}

/** 停止所有播放并清空队列 */
function stopAll(): void {
  // 停止历史回放（AudioContext 源）：置 historyStopped 抑制 playHistory 的 finally 复位发声标记，
  // 逐源 stop 以立即中断当前正在发的历史音频。
  historyStopped = true
  for (const src of historySources) {
    try {
      src.stop()
    } catch {
      // 源已自然结束，忽略
    }
  }
  historySources = []
  // 停止 SSE 实时播放（AudioContext 源）：置 liveStopped 抑制在途 startNext 的收尾播放动作。
  liveStopped = true
  for (const src of liveSources) {
    try {
      src.stop()
    } catch {
      // 源已自然结束，忽略
    }
  }
  liveSources = []
  // 记录当前活跃的 audioId，用于忽略旧 turn 迟到的音频事件（中断场景）
  for (const audioId of streams.keys()) {
    interruptedAudioIds.add(audioId)
  }
  for (const stream of streams.values()) {
    releaseStreamResources(stream)
  }
  streams.clear()
  // 停止空闲扫描（无流可扫描，避免空转）
  if (idleScanner) {
    clearInterval(idleScanner)
    idleScanner = null
  }
  playing.value = false
  activeSessionId.value = null
  playingAudioIds.value = []
}

/**
 * TTS 音频播放器 composable（模块级单例）。
 *
 * 返回的方法供 tts store 转发 audio 事件调用，playing ref 供 InputBar 显示脉冲动画，
 * activeSessionId 供切换 session / 开关声音时做单一播放限制。
 */
export function useTtsAudioPlayer() {
  return {
    /** 当前是否在播放（readonly ref，驱动 UI 脉冲动画） */
    playing,
    /** 当前正在发声的 session ID（readonly ref，空闲为 null；单一播放限制判定用） */
    activeSessionId,
    /** 当前正在播放的 audioId 列表（readonly ref，供历史回放按钮显示"播放中"态） */
    playingAudioIds,
    /** 音频流开始（对应 AudioStarted） */
    onStarted,
    /** 音频流增量（对应 AudioDelta，base64 音频字节） */
    onDelta,
    /** 音频流结束（对应 AudioEnded） */
    onEnded,
    /** 音频流失败（对应 AudioFailed） */
    onFailed,
    /** 历史音频回放（按字节 ArrayBuffer 顺序播放） */
    playHistory,
    /** 停止所有播放（切换会话/中断时调用） */
    stopAll
  }
}
