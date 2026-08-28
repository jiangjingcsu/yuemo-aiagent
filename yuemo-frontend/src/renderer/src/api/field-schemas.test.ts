/**
 * TTS/ASR 字段 schema 正确性验证测试。
 *
 * 验证目标：
 * 1. 所有 schema 的 provider type 映射完整（TTS_PROVIDER_SCHEMAS / ASR_PROVIDER_SCHEMAS）
 * 2. 每个 provider 的 modelFields 默认值与 API 文档一致
 * 3. 必填字段标记正确
 * 4. 数字字段的范围（min/max）正确
 * 5. select 类型的选项值合法
 * 6. 工具函数（buildModelFields / buildProviderFields）行为正确
 */
import { describe, it, expect } from 'vitest'
import {
  TTS_PROVIDER_SCHEMAS,
  TTS_PROVIDER_TYPE_OPTIONS,
  applyLinkedReset,
  buildModelFields,
  buildProviderFields
} from './tts-field-schemas'
import {
  ASR_PROVIDER_SCHEMAS,
  ASR_PROVIDER_TYPE_OPTIONS,
  buildAsrModelFields,
  buildAsrProviderFields
} from './asr-field-schemas'

// ============================================================
// TTS Schema 验证
// ============================================================

describe('TTS 字段 schema', () => {
  it('provider type 映射完整', () => {
    expect(TTS_PROVIDER_TYPE_OPTIONS).toHaveLength(5)
    const types = TTS_PROVIDER_TYPE_OPTIONS.map((o) => o.value)
    expect(types).toContain('dashscope')
    expect(types).toContain('baidu')
    expect(types).toContain('volcengine')
    expect(types).toContain('system')
    expect(types).toContain('edge-tts')
  })

  describe('DashScope TTS', () => {
    const schema = TTS_PROVIDER_SCHEMAS.dashscope

    it('provider 级字段正确', () => {
      expect(schema.providerFields).toHaveLength(3)
      const apiKey = schema.providerFields.find((f) => f.key === 'apiKey')
      expect(apiKey).toBeDefined()
      expect(apiKey!.required).toBe(true)
      expect(apiKey!.type).toBe('password')
      const baseUrl = schema.providerFields.find((f) => f.key === 'baseUrl')
      expect(baseUrl).toBeDefined()
      expect(baseUrl!.required).toBe(false)
      const rateLimit = schema.providerFields.find((f) => f.key === 'rateLimit')
      expect(rateLimit).toBeDefined()
      expect(rateLimit!.type).toBe('number')
      expect(rateLimit!.defaultValue).toBe(3)
      expect(rateLimit!.min).toBe(1)
    })

    it('model 字段完整', () => {
      const keys = schema.modelFields.map((f) => f.key)
      expect(keys).toContain('model')
      expect(keys).toContain('voice')
      expect(keys).toContain('format')
      expect(keys).toContain('sampleRate')
      // 新增字段
      expect(keys).toContain('volume')
      expect(keys).toContain('rate')
      expect(keys).toContain('pitch')
      expect(keys).toContain('seed')
      expect(keys).toContain('instruction')
    })

    it('model 为支持自由输入的 select 字段，选项覆盖 4 个免费模型', () => {
      const model = schema.modelFields.find((f) => f.key === 'model')
      expect(model).toBeDefined()
      expect(model!.type).toBe('select')
      expect(model!.allowCustom).toBe(true)
      const values = model!.options!.map((o) => o.value)
      expect(values).toContain('cosyvoice-v1')
      expect(values).toContain('cosyvoice-clone-v1')
      expect(values).toContain('qwen-audio-3.0-tts-plus')
      expect(values).toContain('qwen-audio-3.0-tts-flash')
      expect(model!.options!.length).toBe(4)
    })

    it('voice 为必填可自由输入的 select 字段，随 model 联动（linkedOptions 覆盖全部模型）', () => {
      const voice = schema.modelFields.find((f) => f.key === 'voice')
      expect(voice).toBeDefined()
      expect(voice!.required).toBe(true)
      expect(voice!.type).toBe('select')
      expect(voice!.allowCustom).toBe(true)
      expect(voice!.dependsOn).toBe('model')
      expect(voice!.linkedOptions).toBeDefined()
      // cosyvoice-v1 与 qwen-audio 系列有预设音色；cosyvoice-clone-v1 无预设（需自由填写复刻音色）
      expect(voice!.linkedOptions!['cosyvoice-v1'].length).toBeGreaterThan(0)
      expect(voice!.linkedOptions!['cosyvoice-clone-v1'].length).toBe(0)
      expect(voice!.linkedOptions!['qwen-audio-3.0-tts-plus'].length).toBeGreaterThan(0)
      expect(voice!.linkedOptions!['qwen-audio-3.0-tts-flash'].length).toBeGreaterThan(0)
      // qwen-audio-3.0-tts-flash 系统音色含常见项
      const flashValues = voice!.linkedOptions!['qwen-audio-3.0-tts-flash'].map((o) => o.value)
      expect(flashValues).toContain('longanhuan_v3.6')
      expect(flashValues).toContain('longjielidou_v3.6')
      expect(flashValues).toContain('loongeva_v3.6')
      expect(flashValues).toContain('loongjohn')
    })

    it('format select 选项包含 opus', () => {
      const format = schema.modelFields.find((f) => f.key === 'format')
      expect(format).toBeDefined()
      expect(format!.type).toBe('select')
      const values = format!.options!.map((o) => o.value)
      expect(values).toContain('mp3')
      expect(values).toContain('wav')
      expect(values).toContain('pcm')
      expect(values).toContain('opus')
    })

    it('volume 范围正确', () => {
      const vol = schema.modelFields.find((f) => f.key === 'volume')
      expect(vol).toBeDefined()
      expect(vol!.min).toBe(0)
      expect(vol!.max).toBe(100)
      expect(vol!.defaultValue).toBe(50)
    })

    it('rate（语速）范围正确', () => {
      const rate = schema.modelFields.find((f) => f.key === 'rate')
      expect(rate).toBeDefined()
      expect(rate!.min).toBe(0.5)
      expect(rate!.max).toBe(2.0)
      expect(rate!.defaultValue).toBe(1.0)
      expect(rate!.step).toBe(0.1)
    })

    it('pitch（音调）范围正确', () => {
      const pitch = schema.modelFields.find((f) => f.key === 'pitch')
      expect(pitch).toBeDefined()
      expect(pitch!.min).toBe(0.5)
      expect(pitch!.max).toBe(2.0)
      expect(pitch!.defaultValue).toBe(1.0)
      expect(pitch!.step).toBe(0.1)
    })

    it('seed 范围正确', () => {
      const seed = schema.modelFields.find((f) => f.key === 'seed')
      expect(seed).toBeDefined()
      expect(seed!.min).toBe(0)
      expect(seed!.max).toBe(65535)
      expect(seed!.defaultValue).toBe(0)
    })

    it('sampleRate 范围正确', () => {
      const sr = schema.modelFields.find((f) => f.key === 'sampleRate')
      expect(sr).toBeDefined()
      expect(sr!.min).toBe(8000)
      expect(sr!.max).toBe(48000)
      expect(sr!.defaultValue).toBe(22050)
      expect(sr!.step).toBe(1000)
    })
  })

  describe('百度 TTS', () => {
    const schema = TTS_PROVIDER_SCHEMAS.baidu

    it('provider 级字段正确', () => {
      expect(schema.providerFields).toHaveLength(4)
      const apiKey = schema.providerFields.find((f) => f.key === 'apiKey')
      expect(apiKey).toBeDefined()
      expect(apiKey!.required).toBe(true)
      const secretKey = schema.providerFields.find((f) => f.key === 'secretKey')
      expect(secretKey).toBeDefined()
      expect(secretKey!.required).toBe(true)
      const rateLimit = schema.providerFields.find((f) => f.key === 'rateLimit')
      expect(rateLimit).toBeDefined()
      expect(rateLimit!.defaultValue).toBe(3)
    })

    it('model 字段完整', () => {
      const keys = schema.modelFields.map((f) => f.key)
      expect(keys).toContain('per')
      expect(keys).toContain('aue')
      expect(keys).toContain('spd')
      expect(keys).toContain('pit')
      expect(keys).toContain('vol')
      expect(keys).toContain('audioCtrl')
      expect(keys).toContain('textCtrl')
    })

    it('per 为必填 select 字段，选项包含常见发音人', () => {
      const per = schema.modelFields.find((f) => f.key === 'per')
      expect(per).toBeDefined()
      expect(per!.required).toBe(true)
      expect(per!.type).toBe('select')
      const values = per!.options!.map((o) => o.value)
      expect(values).toContain('0')
      expect(values).toContain('3')
      expect(values).toContain('4')
      expect(values).toContain('5003')
      expect(values).toContain('5118')
      expect(values).toContain('4117')
      // 至少 50 个选项
      expect(per!.options!.length).toBeGreaterThanOrEqual(50)
    })

    it('aue select 选项正确', () => {
      const aue = schema.modelFields.find((f) => f.key === 'aue')
      expect(aue).toBeDefined()
      expect(aue!.type).toBe('select')
      const values = aue!.options!.map((o) => o.value)
      expect(values).toContain('3') // mp3
      expect(values).toContain('4') // pcm 16k
      expect(values).toContain('5') // pcm 8k
      expect(values).toContain('6') // wav
    })

    it('spd/pit/vol 范围正确（0-15）', () => {
      for (const key of ['spd', 'pit', 'vol']) {
        const field = schema.modelFields.find((f) => f.key === key)
        expect(field).toBeDefined()
        expect(field!.min).toBe(0)
        expect(field!.max).toBe(15)
        expect(field!.defaultValue).toBe(5)
      }
    })
  })

  describe('火山引擎 TTS', () => {
    const schema = TTS_PROVIDER_SCHEMAS.volcengine

    it('provider 级字段正确（X-Api-Key 鉴权，无 App ID）', () => {
      expect(schema.providerFields).toHaveLength(3)
      const apiKey = schema.providerFields.find((f) => f.key === 'apiKey')
      expect(apiKey).toBeDefined()
      expect(apiKey!.required).toBe(true)
      const baseUrl = schema.providerFields.find((f) => f.key === 'baseUrl')
      expect(baseUrl).toBeDefined()
      expect(baseUrl!.defaultValue).toBe('https://openspeech.bytedance.com/api/v3/tts/unidirectional')
      const rateLimit = schema.providerFields.find((f) => f.key === 'rateLimit')
      expect(rateLimit).toBeDefined()
      expect(rateLimit!.defaultValue).toBe(3)
    })

    it('model 字段为 2.0 结构，移除 v1 字段', () => {
      const keys = schema.modelFields.map((f) => f.key)
      // 2.0 新字段
      expect(keys).toContain('resourceId')
      expect(keys).toContain('speaker')
      expect(keys).toContain('format')
      expect(keys).toContain('sampleRate')
      expect(keys).toContain('speechRate')
      expect(keys).toContain('loudnessRate')
      expect(keys).toContain('silenceDuration')
      expect(keys).toContain('enableSubtitle')
      // 不再有 v1 字段（含 App ID 场景的 appid/cluster）
      expect(keys).not.toContain('appid')
      expect(keys).not.toContain('cluster')
      expect(keys).not.toContain('voiceType')
      expect(keys).not.toContain('encoding')
      expect(keys).not.toContain('speedRatio')
      expect(keys).not.toContain('volumeRatio')
      expect(keys).not.toContain('pitchRatio')
      expect(keys).not.toContain('rate')
      expect(keys).not.toContain('emotion')
      expect(keys).not.toContain('silence_duration')
    })

    it('resourceId 为必填 select，含 seed-tts-2.0', () => {
      const resourceId = schema.modelFields.find((f) => f.key === 'resourceId')
      expect(resourceId).toBeDefined()
      expect(resourceId!.required).toBe(true)
      expect(resourceId!.type).toBe('select')
      expect(resourceId!.defaultValue).toBe('seed-tts-2.0')
      const values = resourceId!.options!.map((o) => o.value)
      expect(values).toContain('seed-tts-2.0')
      expect(values).toContain('seed-tts-1.0')
      expect(values).toContain('seed-icl-2.0')
    })

    it('speaker 为必填，支持自由输入', () => {
      const speaker = schema.modelFields.find((f) => f.key === 'speaker')
      expect(speaker).toBeDefined()
      expect(speaker!.required).toBe(true)
      expect(speaker!.allowCustom).toBe(true)
      expect(speaker!.defaultValue).toBe('zh_female_vv_uranus_bigtts')
    })

    it('format 选项包含 ogg_opus', () => {
      const fmt = schema.modelFields.find((f) => f.key === 'format')
      expect(fmt).toBeDefined()
      expect(fmt!.type).toBe('select')
      const values = fmt!.options!.map((o) => o.value)
      expect(values).toContain('mp3')
      expect(values).toContain('wav')
      expect(values).toContain('pcm')
      expect(values).toContain('ogg_opus')
    })

    it('sampleRate 范围正确', () => {
      const sampleRate = schema.modelFields.find((f) => f.key === 'sampleRate')
      expect(sampleRate).toBeDefined()
      expect(sampleRate!.min).toBe(8000)
      expect(sampleRate!.max).toBe(48000)
      expect(sampleRate!.defaultValue).toBe(24000)
    })

    it('speechRate/loudnessRate 范围正确', () => {
      const speechRate = schema.modelFields.find((f) => f.key === 'speechRate')
      expect(speechRate).toBeDefined()
      expect(speechRate!.min).toBe(-50)
      expect(speechRate!.max).toBe(100)
      expect(speechRate!.defaultValue).toBe(0)

      const loudnessRate = schema.modelFields.find((f) => f.key === 'loudnessRate')
      expect(loudnessRate).toBeDefined()
      expect(loudnessRate!.min).toBe(-50)
      expect(loudnessRate!.max).toBe(100)
      expect(loudnessRate!.defaultValue).toBe(0)
    })

    it('silenceDuration 范围正确', () => {
      const sd = schema.modelFields.find((f) => f.key === 'silenceDuration')
      expect(sd).toBeDefined()
      expect(sd!.min).toBe(0)
      expect(sd!.max).toBe(30000)
      expect(sd!.defaultValue).toBe(0)
    })

    it('enableSubtitle 为 select', () => {
      const es = schema.modelFields.find((f) => f.key === 'enableSubtitle')
      expect(es).toBeDefined()
      expect(es!.type).toBe('select')
      const values = es!.options!.map((o) => o.value)
      expect(values).toContain('true')
      expect(values).toContain('false')
      expect(es!.defaultValue).toBe('false')
    })
  })
})

// ============================================================
// ASR Schema 验证
// ============================================================

describe('ASR 字段 schema', () => {
  it('provider type 映射完整', () => {
    expect(ASR_PROVIDER_TYPE_OPTIONS).toHaveLength(4)
    const types = ASR_PROVIDER_TYPE_OPTIONS.map((o) => o.value)
    expect(types).toContain('dashscope')
    expect(types).toContain('baidu')
    expect(types).toContain('volcengine')
    expect(types).toContain('system')
  })

  describe('DashScope ASR', () => {
    const schema = ASR_PROVIDER_SCHEMAS.dashscope

    it('provider 级字段正确', () => {
      expect(schema.providerFields).toHaveLength(2)
      const apiKey = schema.providerFields.find((f) => f.key === 'apiKey')
      expect(apiKey).toBeDefined()
      expect(apiKey!.required).toBe(true)
    })

    it('model 字段完整', () => {
      const keys = schema.modelFields.map((f) => f.key)
      expect(keys).toContain('model')
      expect(keys).toContain('format')
      expect(keys).toContain('sampleRate')
      // 新增字段
      expect(keys).toContain('punctuation_prediction_enabled')
      expect(keys).toContain('disfluency_removal_enabled')
      expect(keys).toContain('semantic_punctuation_enabled')
      expect(keys).toContain('max_sentence_silence')
      expect(keys).toContain('multi_threshold_mode_enabled')
      expect(keys).toContain('vocabulary_id')
      expect(keys).toContain('inverse_text_normalization_enabled')
      expect(keys).toContain('heartbeat')
    })

    it('format select 选项完整', () => {
      const fmt = schema.modelFields.find((f) => f.key === 'format')
      expect(fmt).toBeDefined()
      expect(fmt!.type).toBe('select')
      const values = fmt!.options!.map((o) => o.value)
      expect(values).toContain('pcm')
      expect(values).toContain('wav')
      expect(values).toContain('mp3')
      expect(values).toContain('m4a')
    })

    it('max_sentence_silence 范围正确', () => {
      const mss = schema.modelFields.find((f) => f.key === 'max_sentence_silence')
      expect(mss).toBeDefined()
      expect(mss!.min).toBe(200)
      expect(mss!.max).toBe(6000)
      expect(mss!.defaultValue).toBe(1300)
      expect(mss!.step).toBe(100)
    })

    it('布尔型 select 字段默认值正确', () => {
      const pp = schema.modelFields.find((f) => f.key === 'punctuation_prediction_enabled')
      expect(pp).toBeDefined()
      expect(pp!.defaultValue).toBe('true')

      const dr = schema.modelFields.find((f) => f.key === 'disfluency_removal_enabled')
      expect(dr).toBeDefined()
      expect(dr!.defaultValue).toBe('false')

      const sp = schema.modelFields.find((f) => f.key === 'semantic_punctuation_enabled')
      expect(sp).toBeDefined()
      expect(sp!.defaultValue).toBe('false')

      const itn = schema.modelFields.find((f) => f.key === 'inverse_text_normalization_enabled')
      expect(itn).toBeDefined()
      expect(itn!.defaultValue).toBe('true')

      const hb = schema.modelFields.find((f) => f.key === 'heartbeat')
      expect(hb).toBeDefined()
      expect(hb!.defaultValue).toBe('false')

      const mtm = schema.modelFields.find((f) => f.key === 'multi_threshold_mode_enabled')
      expect(mtm).toBeDefined()
      expect(mtm!.defaultValue).toBe('false')
    })
  })

  describe('百度 ASR', () => {
    const schema = ASR_PROVIDER_SCHEMAS.baidu

    it('provider 级字段正确', () => {
      expect(schema.providerFields).toHaveLength(3)
      const apiKey = schema.providerFields.find((f) => f.key === 'apiKey')
      expect(apiKey).toBeDefined()
      expect(apiKey!.required).toBe(true)
      const secretKey = schema.providerFields.find((f) => f.key === 'secretKey')
      expect(secretKey).toBeDefined()
      expect(secretKey!.required).toBe(true)
    })

    it('model 字段完整', () => {
      const keys = schema.modelFields.map((f) => f.key)
      expect(keys).toContain('format')
      expect(keys).toContain('rate')
      expect(keys).toContain('dev_pid')
      expect(keys).toContain('cuid')
    })

    it('format 和 rate 为必填', () => {
      const fmt = schema.modelFields.find((f) => f.key === 'format')
      expect(fmt).toBeDefined()
      expect(fmt!.required).toBe(true)
      const rate = schema.modelFields.find((f) => f.key === 'rate')
      expect(rate).toBeDefined()
      expect(rate!.required).toBe(true)
    })

    it('format select 选项完整', () => {
      const fmt = schema.modelFields.find((f) => f.key === 'format')
      expect(fmt).toBeDefined()
      const values = fmt!.options!.map((o) => o.value)
      expect(values).toContain('pcm')
      expect(values).toContain('wav')
      expect(values).toContain('amr')
      expect(values).toContain('m4a')
    })
  })

  describe('火山引擎 ASR', () => {
    const schema = ASR_PROVIDER_SCHEMAS.volcengine

    it('provider 级字段正确', () => {
      expect(schema.providerFields).toHaveLength(2)
    })

    it('model 字段完整（仅 resourceId，音频格式由后端按链路硬编码不开放配置）', () => {
      const keys = schema.modelFields.map((f) => f.key)
      expect(keys).toContain('resourceId')
      expect(keys).not.toContain('format')
      expect(keys).not.toContain('rate')
    })

    it('resourceId 为必填 select，覆盖 2.0/1.0 小时版与并发版', () => {
      const resourceId = schema.modelFields.find((f) => f.key === 'resourceId')
      expect(resourceId).toBeDefined()
      expect(resourceId!.required).toBe(true)
      expect(resourceId!.type).toBe('select')
      const values = resourceId!.options!.map((o) => o.value)
      expect(values).toContain('volc.seedasr.sauc.duration')
      expect(values).toContain('volc.seedasr.sauc.concurrent')
      expect(values).toContain('volc.bigasr.sauc.duration')
      expect(values).toContain('volc.bigasr.sauc.concurrent')
    })
  })
})

// ============================================================
// 工具函数行为验证
// ============================================================

describe('TTS buildModelFields', () => {
  it('空值跳过', () => {
    const schema = TTS_PROVIDER_SCHEMAS.dashscope
    const result = buildModelFields(schema, { model: '', voice: undefined, format: 'mp3' })
    expect(result).not.toHaveProperty('model')
    expect(result).not.toHaveProperty('voice')
    expect(result).toHaveProperty('format')
    expect(result.format).toBe('mp3')
  })

  it('null 值跳过', () => {
    const schema = TTS_PROVIDER_SCHEMAS.dashscope
    const result = buildModelFields(schema, { model: null, format: 'wav' })
    expect(result).not.toHaveProperty('model')
    expect(result).toHaveProperty('format')
  })
})

describe('TTS buildProviderFields', () => {
  it('apiKey/baseUrl 写入顶层字段', () => {
    const schema = TTS_PROVIDER_SCHEMAS.dashscope
    const result = buildProviderFields(schema, { apiKey: 'test-key', baseUrl: 'https://example.com' })
    expect(result.apiKey).toBe('test-key')
    expect(result.baseUrl).toBe('https://example.com')
  })

  it('rateLimit 写入顶层字段，非法值兜底 null', () => {
    const schema = TTS_PROVIDER_SCHEMAS.dashscope
    const ok = buildProviderFields(schema, { rateLimit: 5 })
    expect(ok.rateLimit).toBe(5)
    const empty = buildProviderFields(schema, { rateLimit: '' })
    expect(empty.rateLimit).toBeNull()
    const invalid = buildProviderFields(schema, { rateLimit: 0 })
    expect(invalid.rateLimit).toBeNull()
  })
})

describe('TTS applyLinkedReset', () => {
  const schema = TTS_PROVIDER_SCHEMAS.dashscope

  it('model 变化后，voice 为 allowCustom 字段因此保留已填值（不重置）', () => {
    // 当前 model=flash，voice=longanhuan_v3.6（flash 音色）
    const before = { model: 'qwen-audio-3.0-tts-flash', voice: 'longanhuan_v3.6' }
    // 切到 cosyvoice-v1，longanhuan_v3.6 不在 v1 音色列表，但因 voice 支持自由输入故保留
    const after = applyLinkedReset(schema.modelFields, before, 'model', 'cosyvoice-v1')
    expect(after.model).toBe('cosyvoice-v1')
    expect(after.voice).toBe('longanhuan_v3.6')
  })

  it('非联动源字段变化不影响其他字段', () => {
    const after = applyLinkedReset(schema.modelFields, { model: 'qwen-audio-3.0-tts-flash', voice: 'longanhuan_v3.6', format: 'mp3' }, 'format', 'wav')
    expect(after.format).toBe('wav')
    expect(after.model).toBe('qwen-audio-3.0-tts-flash')
    expect(after.voice).toBe('longanhuan_v3.6')
  })
})

describe('ASR buildAsrModelFields', () => {
  it('空值跳过', () => {
    const schema = ASR_PROVIDER_SCHEMAS.dashscope
    const result = buildAsrModelFields(schema, { model: '', format: undefined, sampleRate: 16000 })
    expect(result).not.toHaveProperty('model')
    expect(result).not.toHaveProperty('format')
    expect(result).toHaveProperty('sampleRate')
    expect(result.sampleRate).toBe(16000)
  })
})

describe('ASR buildAsrProviderFields', () => {
  it('apiKey/baseUrl 写入顶层字段', () => {
    const schema = ASR_PROVIDER_SCHEMAS.dashscope
    const result = buildAsrProviderFields(schema, { apiKey: 'test-key', baseUrl: 'wss://example.com' })
    expect(result.apiKey).toBe('test-key')
    expect(result.baseUrl).toBe('wss://example.com')
  })
})