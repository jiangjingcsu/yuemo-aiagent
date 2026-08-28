// TTS Provider 字段 schema 定义
//
// 按用户需求："根据 api 中有哪些参数就需要创建这么多参数的输入框"。
// 每个 provider type 的 API 参数集合完全不同（DashScope 用 model/voice/format/sampleRate，
// 百度用 per/spd/pit/vol/aue/audioCtrl/textCtrl），无法用统一字段名描述。
// 本文件为每种 provider type 定义其 provider 级别和 model 级别的字段 schema，
// 弹窗组件据此动态渲染输入框：
//   - 必填字段标记 *
//   - 选填字段显示默认值作为说明（默认值来自后端 TtsProvider/TtsModelDefinition 兜底逻辑）
//   - 去掉通用 extra 输入框（用户明确要求），改由 schema 中具体字段替代
//
// 字段存储约定（保存时由 dialog 组件实现）：
//   - providerFields 中 key === 'apiKey'/'baseUrl' → TtsProviderDefinition 顶层字段
//   - providerFields 中其他 key（如 baidu.secretKey） → provider.extra[key]
//   - modelFields 全部 key → model.params[key]
//
// ponytail: 后端 BaiduTtsProvider 从 provider.extra.secretKey 读取，
// 前端 schema 把它显式化为独立 password 字段而非通用 extra 输入框，对后端透明（仍写 extra.secretKey）。

/** 字段类型（驱动渲染对应 Naive UI 组件） */
export type TtsFieldType = 'text' | 'password' | 'number' | 'select' | 'textarea'

/** 单个字段 schema（provider 级 / model 级共用） */
export interface TtsFieldSchema {
  /** 字段名（params 的 key 或 provider 顶层字段名） */
  key: string
  /** 中文标签 */
  label: string
  /** 字段类型 */
  type: TtsFieldType
  /** 是否必填（必填项渲染时追加 * 标记） */
  required: boolean
  /** 默认值（选填字段才有，显示为说明） */
  defaultValue?: string | number
  /** 占位符 */
  placeholder?: string
  /** select 类型的选项 */
  options?: Array<{ label: string; value: string | number }>
  /**
   * 是否允许自由输入（type 为 select 时生效，Combobox 风格）。
   * 开启后渲染为可输入下拉框：既可从候选列表点选，也可直接输入自定义值（按回车确认）。
   * 适用于模型名、音色 ID 等可能需要填写候选列表之外值（如自定义复刻音色）的字段。
   */
  allowCustom?: boolean
  /**
   * 动态选项来源标识（type 为 select 时生效）。
   * 渲染组件据此从后端接口拉取选项：'systemVoices' → GET /api/config/tts/system-voices。
   * 存在时忽略静态 options 与 linkedOptions。
   */
  optionsSource?: 'systemVoices'
  /**
   * 联动依赖字段 key（type 为 select 时生效，如 DashScope 的 voice 依赖 model）。
   * 存在时下拉选项根据「联动源字段当前值」从 linkedOptions 中取对应集合，
   * 联动源字段无匹配项时选项为空数组。dependsOn 优先于静态 options。
   */
  dependsOn?: string
  /**
   * 联动选项映射：key = 联动源字段值（如具体 model），value = 该模型下的选项列表。
   * 仅当 dependsOn 存在时生效。
   */
  linkedOptions?: Record<string, Array<{ label: string; value: string | number }>>
  /** 数字字段的最小值 */
  min?: number
  /** 数字字段的最大值 */
  max?: number
  /** 数字字段的步长 */
  step?: number
  /** 字段说明（显示在输入框下方） */
  description?: string
}

/** Provider 类型 schema（一组 providerFields + 一组 modelFields） */
export interface TtsProviderTypeSchema {
  /** provider 类型标识（与后端 TtsProviderFactory switch case 对齐） */
  type: string
  /** 中文标签（用于下拉选项与卡片展示） */
  label: string
  /** API 参考文档 URL（显示在 model 弹窗表单顶部） */
  docUrl?: string
  /**
   * 额度/用量控制台 URL（provider 卡片「查看额度」按钮跳转）。
   * 各厂商剩余额度无公开 API，仅能跳转控制台由用户自行查看；免费/本地产物（system/edge-tts）不配置。
   */
  quotaUrl?: string
  /**
   * Provider 级字段。
   * apiKey/baseUrl/rateLimit 自动写入 TtsProviderDefinition 顶层字段；
   * 其他字段（如 baidu.secretKey）写入 provider.extra[key]。
   */
  providerFields: TtsFieldSchema[]
  /**
   * Model 级字段。
   * 全部写入 TtsModelDefinition.params[key]。
   */
  modelFields: TtsFieldSchema[]
}

/**
 * DashScope TTS 模型下拉选项（当前有免费计划、可用的模型）。
 * 仅保留 4 个有免费计划的模型：cosyvoice-v1、cosyvoice-clone-v1、qwen-audio-3.0-tts-plus、qwen-audio-3.0-tts-flash。
 * 其余模型（消费计划）不再列入候选，如需可借助 allowCustom 在输入框自由填写。
 */
const DASHSCOPE_MODEL_OPTIONS: Array<{ label: string; value: string }> = [
  { label: 'cosyvoice-v1（经典音色，免费）', value: 'cosyvoice-v1' },
  { label: 'cosyvoice-clone-v1（声音复刻，免费）', value: 'cosyvoice-clone-v1' },
  { label: 'qwen-audio-3.0-tts-plus（旗舰音色，免费）', value: 'qwen-audio-3.0-tts-plus' },
  { label: 'qwen-audio-3.0-tts-flash（精品中文/英文，免费）', value: 'qwen-audio-3.0-tts-flash' }
]

/**
 * cosyvoice-v1 经典系统音色（免费计划）。
 * 完整音色多达上百个，此处仅列常用，其余可手动在 params 中填写 voice 参数。
 */
const COSYVOICE_V1_VOICES: Array<{ label: string; value: string }> = [
  { label: 'longxiaochun（龙小淳，知性女声）', value: 'longxiaochun' },
  { label: 'longxiaoxia（龙小夏，沉稳女声）', value: 'longxiaoxia' },
  { label: 'longxiaofei（龙小斐，温柔女声）', value: 'longxiaofei' },
  { label: 'longhua（龙华，元气女声）', value: 'longhua' },
  { label: 'longge（龙阁，磁性男声）', value: 'longge' },
  { label: 'longshu（龙书，新闻男声）', value: 'longshu' },
  { label: 'longcheng（龙成，阳光男声）', value: 'longcheng' },
  { label: 'longyun（龙云，低沉男声）', value: 'longyun' },
  { label: 'longjing（龙静，温柔女声）', value: 'longjing' },
  { label: 'longlu（龙露，甜美女声）', value: 'longlu' }
]

/**
 * cosyvoice-clone-v1 声音复刻：无预设系统音色。
 * 音色为用户自行创建/上传的复刻声音 ID，需在输入框自由填写，故下拉候选为空。
 */
const COSYVOICE_CLONE_V1_VOICES: Array<{ label: string; value: string }> = []

/** qwen-audio-3.0-tts-flash 全部系统音色 */
const QWEN_AUDIO_FLASH_VOICES: Array<{ label: string; value: string }> = [
  { label: 'longanfengyue（龙安风悦，自然亲切·女30）', value: 'longanfengyue' },
  { label: 'longanyuanfei（龙安元妃，高傲妃子·女30）', value: 'longanyuanfei' },
  { label: 'longanlingxi（龙安灵希，可爱甜美·女25）', value: 'longanlingxi' },
  { label: 'longanxiaoxin（龙安小昕，亲切活泼·女22）', value: 'longanxiaoxin' },
  { label: 'longanhuan_v3.6（龙安欢·女25）', value: 'longanhuan_v3.6' },
  { label: 'longjielidou_v3.6（龙杰力豆，天真男童·男5）', value: 'longjielidou_v3.6' },
  { label: 'longpaopao_v3.6（龙泡泡，软糯可爱·女5）', value: 'longpaopao_v3.6' },
  { label: 'longhuohuo_v3.6（龙火火，顽皮少年·男8）', value: 'longhuohuo_v3.6' },
  { label: 'longchuanshu_v3.6（龙川叔，川普大叔·男40）', value: 'longchuanshu_v3.6' },
  { label: 'loongmary（温暖英音·女20）', value: 'loongmary' },
  { label: 'loongeva_v3.6（高智美音·女28）', value: 'loongeva_v3.6' },
  { label: 'loongjohn（沉稳美音·男28）', value: 'loongjohn' }
]

/** qwen-audio-3.0-tts-plus 全部系统音色 */
const QWEN_AUDIO_PLUS_VOICES: Array<{ label: string; value: string }> = [
  { label: 'longanlingxin（龙安灵心，知心温暖·女25）', value: 'longanlingxin' },
  { label: 'longanlufeng（龙安鲁风，明亮开朗·男25）', value: 'longanlufeng' }
]

/**
 * 火山引擎豆包语音合成大模型 2.0（seed-tts-2.0）全部标准音色。
 * 数据来源：火山引擎官方文档「音色列表」之"豆包语音合成模型2.0"章节（2026-08 抓取）。
 * 仅纳入 SEED 2.0 系统标准音色（以 _uranus_bigtts 结尾，共 93 个）；
 * 声音复刻/角色扮演类 ICL 音色需搭配 seed-icl-2.0，不在本字段标准选项内，可通过 allowCustom 手工填写。
 */
const VOLCENGINE_SEED2_VOICES: Array<{ label: string; value: string }> = [
  { label: 'zh_female_vv_uranus_bigtts（Vivi 2.0）', value: 'zh_female_vv_uranus_bigtts' },
  { label: 'zh_female_xiaohe_uranus_bigtts（小何 2.0）', value: 'zh_female_xiaohe_uranus_bigtts' },
  { label: 'zh_male_m191_uranus_bigtts（云舟 2.0）', value: 'zh_male_m191_uranus_bigtts' },
  { label: 'zh_male_taocheng_uranus_bigtts（小天 2.0）', value: 'zh_male_taocheng_uranus_bigtts' },
  { label: 'zh_male_liufei_uranus_bigtts（刘飞 2.0）', value: 'zh_male_liufei_uranus_bigtts' },
  { label: 'zh_female_sophie_uranus_bigtts（魅力苏菲 2.0）', value: 'zh_female_sophie_uranus_bigtts' },
  { label: 'zh_female_qingxinnvsheng_uranus_bigtts（清新女声 2.0）', value: 'zh_female_qingxinnvsheng_uranus_bigtts' },
  { label: 'zh_female_cancan_uranus_bigtts（知性灿灿 2.0）', value: 'zh_female_cancan_uranus_bigtts' },
  { label: 'zh_female_sajiaoxuemei_uranus_bigtts（撒娇学妹 2.0）', value: 'zh_female_sajiaoxuemei_uranus_bigtts' },
  { label: 'zh_female_tianmeixiaoyuan_uranus_bigtts（甜美小源 2.0）', value: 'zh_female_tianmeixiaoyuan_uranus_bigtts' },
  { label: 'zh_female_tianmeitaozi_uranus_bigtts（甜美桃子 2.0）', value: 'zh_female_tianmeitaozi_uranus_bigtts' },
  { label: 'zh_female_shuangkuaisisi_uranus_bigtts（爽快思思 2.0）', value: 'zh_female_shuangkuaisisi_uranus_bigtts' },
  { label: 'zh_female_peiqi_uranus_bigtts（佩奇猪 2.0）', value: 'zh_female_peiqi_uranus_bigtts' },
  { label: 'zh_female_linjianvhai_uranus_bigtts（邻家女孩 2.0）', value: 'zh_female_linjianvhai_uranus_bigtts' },
  { label: 'zh_male_shaonianzixin_uranus_bigtts（少年梓辛 2.0）', value: 'zh_male_shaonianzixin_uranus_bigtts' },
  { label: 'zh_male_sunwukong_uranus_bigtts（猴哥 2.0）', value: 'zh_male_sunwukong_uranus_bigtts' },
  { label: 'zh_female_yingyujiaoxue_uranus_bigtts（Tina老师 2.0）', value: 'zh_female_yingyujiaoxue_uranus_bigtts' },
  { label: 'zh_female_kefunvsheng_uranus_bigtts（暖阳女声 2.0）', value: 'zh_female_kefunvsheng_uranus_bigtts' },
  { label: 'zh_female_xiaoxue_uranus_bigtts（儿童绘本 2.0）', value: 'zh_female_xiaoxue_uranus_bigtts' },
  { label: 'zh_male_dayi_uranus_bigtts（大壹 2.0）', value: 'zh_male_dayi_uranus_bigtts' },
  { label: 'zh_female_mizai_uranus_bigtts（黑猫侦探社咪仔 2.0）', value: 'zh_female_mizai_uranus_bigtts' },
  { label: 'zh_female_jitangnv_uranus_bigtts（鸡汤女 2.0）', value: 'zh_female_jitangnv_uranus_bigtts' },
  { label: 'zh_female_meilinvyou_uranus_bigtts（魅力女友 2.0）', value: 'zh_female_meilinvyou_uranus_bigtts' },
  { label: 'zh_female_liuchangnv_uranus_bigtts（流畅女声 2.0）', value: 'zh_female_liuchangnv_uranus_bigtts' },
  { label: 'zh_male_ruyayichen_uranus_bigtts（儒雅逸辰 2.0）', value: 'zh_male_ruyayichen_uranus_bigtts' },
  { label: 'en_male_tim_uranus_bigtts（Tim）', value: 'en_male_tim_uranus_bigtts' },
  { label: 'en_female_dacey_uranus_bigtts（Dacey）', value: 'en_female_dacey_uranus_bigtts' },
  { label: 'en_female_stokie_uranus_bigtts（Stokie）', value: 'en_female_stokie_uranus_bigtts' },
  { label: 'zh_female_wenroumama_uranus_bigtts（温柔妈妈 2.0）', value: 'zh_female_wenroumama_uranus_bigtts' },
  { label: 'zh_male_jieshuoxiaoming_uranus_bigtts（解说小明 2.0）', value: 'zh_male_jieshuoxiaoming_uranus_bigtts' },
  { label: 'zh_female_tvbnv_uranus_bigtts（TVB女声 2.0）', value: 'zh_female_tvbnv_uranus_bigtts' },
  { label: 'zh_male_yizhipiannan_uranus_bigtts（译制片男 2.0）', value: 'zh_male_yizhipiannan_uranus_bigtts' },
  { label: 'zh_female_qiaopinv_uranus_bigtts（俏皮女声 2.0）', value: 'zh_female_qiaopinv_uranus_bigtts' },
  { label: 'zh_female_zhishuaiyingzi_uranus_bigtts（直率英子 2.0）', value: 'zh_female_zhishuaiyingzi_uranus_bigtts' },
  { label: 'zh_male_linjiananhai_uranus_bigtts（邻家男孩 2.0）', value: 'zh_male_linjiananhai_uranus_bigtts' },
  { label: 'zh_male_silang_uranus_bigtts（四郎 2.0）', value: 'zh_male_silang_uranus_bigtts' },
  { label: 'zh_male_ruyaqingnian_uranus_bigtts（儒雅青年 2.0）', value: 'zh_male_ruyaqingnian_uranus_bigtts' },
  { label: 'zh_male_qingcang_uranus_bigtts（擎苍 2.0）', value: 'zh_male_qingcang_uranus_bigtts' },
  { label: 'zh_male_xionger_uranus_bigtts（熊二 2.0）', value: 'zh_male_xionger_uranus_bigtts' },
  { label: 'zh_female_yingtaowanzi_uranus_bigtts（樱桃丸子 2.0）', value: 'zh_female_yingtaowanzi_uranus_bigtts' },
  { label: 'zh_male_wennuanahu_uranus_bigtts（温暖阿虎 2.0）', value: 'zh_male_wennuanahu_uranus_bigtts' },
  { label: 'zh_male_naiqimengwa_uranus_bigtts（奶气萌娃 2.0）', value: 'zh_male_naiqimengwa_uranus_bigtts' },
  { label: 'zh_female_popo_uranus_bigtts（婆婆 2.0）', value: 'zh_female_popo_uranus_bigtts' },
  { label: 'zh_female_gaolengyujie_uranus_bigtts（高冷御姐 2.0）', value: 'zh_female_gaolengyujie_uranus_bigtts' },
  { label: 'zh_male_aojiaobazong_uranus_bigtts（傲娇霸总 2.0）', value: 'zh_male_aojiaobazong_uranus_bigtts' },
  { label: 'zh_male_lanyinmianbao_uranus_bigtts（懒音绵宝 2.0）', value: 'zh_male_lanyinmianbao_uranus_bigtts' },
  { label: 'zh_male_fanjuanqingnian_uranus_bigtts（反卷青年 2.0）', value: 'zh_male_fanjuanqingnian_uranus_bigtts' },
  { label: 'zh_female_wenroushunv_uranus_bigtts（温柔淑女 2.0）', value: 'zh_female_wenroushunv_uranus_bigtts' },
  { label: 'zh_female_gufengshaoyu_uranus_bigtts（古风少御 2.0）', value: 'zh_female_gufengshaoyu_uranus_bigtts' },
  { label: 'zh_male_huolixiaoge_uranus_bigtts（活力小哥 2.0）', value: 'zh_male_huolixiaoge_uranus_bigtts' },
  { label: 'zh_male_baqiqingshu_uranus_bigtts（霸气青叔 2.0）', value: 'zh_male_baqiqingshu_uranus_bigtts' },
  { label: 'zh_male_xuanyijieshuo_uranus_bigtts（悬疑解说 2.0）', value: 'zh_male_xuanyijieshuo_uranus_bigtts' },
  { label: 'zh_female_mengyatou_uranus_bigtts（萌丫头 2.0）', value: 'zh_female_mengyatou_uranus_bigtts' },
  { label: 'zh_female_tiexinnvsheng_uranus_bigtts（贴心女声 2.0）', value: 'zh_female_tiexinnvsheng_uranus_bigtts' },
  { label: 'zh_female_jitangmei_uranus_bigtts（鸡汤妹妹 2.0）', value: 'zh_female_jitangmei_uranus_bigtts' },
  { label: 'zh_male_cixingjieshuonan_uranus_bigtts（磁性解说男声 2.0）', value: 'zh_male_cixingjieshuonan_uranus_bigtts' },
  { label: 'zh_male_liangsangmengzai_uranus_bigtts（亮嗓萌仔 2.0）', value: 'zh_male_liangsangmengzai_uranus_bigtts' },
  { label: 'zh_female_kailangjiejie_uranus_bigtts（开朗姐姐 2.0）', value: 'zh_female_kailangjiejie_uranus_bigtts' },
  { label: 'zh_male_gaolengchenwen_uranus_bigtts（高冷沉稳 2.0）', value: 'zh_male_gaolengchenwen_uranus_bigtts' },
  { label: 'zh_male_shenyeboke_uranus_bigtts（深夜播客 2.0）', value: 'zh_male_shenyeboke_uranus_bigtts' },
  { label: 'zh_male_lubanqihao_uranus_bigtts（鲁班七号 2.0）', value: 'zh_male_lubanqihao_uranus_bigtts' },
  { label: 'zh_female_jiaochuannv_uranus_bigtts（娇喘女声 2.0）', value: 'zh_female_jiaochuannv_uranus_bigtts' },
  { label: 'zh_female_linxiao_uranus_bigtts（林潇 2.0）', value: 'zh_female_linxiao_uranus_bigtts' },
  { label: 'zh_female_lingling_uranus_bigtts（玲玲姐姐 2.0）', value: 'zh_female_lingling_uranus_bigtts' },
  { label: 'zh_female_chunribu_uranus_bigtts（春日部姐姐 2.0）', value: 'zh_female_chunribu_uranus_bigtts' },
  { label: 'zh_male_tangseng_uranus_bigtts（唐僧 2.0）', value: 'zh_male_tangseng_uranus_bigtts' },
  { label: 'zh_male_zhuangzhou_uranus_bigtts（庄周 2.0）', value: 'zh_male_zhuangzhou_uranus_bigtts' },
  { label: 'zh_male_kailangdidi_uranus_bigtts（开朗弟弟 2.0）', value: 'zh_male_kailangdidi_uranus_bigtts' },
  { label: 'zh_male_zhubajie_uranus_bigtts（猪八戒 2.0）', value: 'zh_male_zhubajie_uranus_bigtts' },
  { label: 'zh_female_ganmaodianyin_uranus_bigtts（感冒电音姐姐 2.0）', value: 'zh_female_ganmaodianyin_uranus_bigtts' },
  { label: 'zh_female_chanmeinv_uranus_bigtts（谄媚女声 2.0）', value: 'zh_female_chanmeinv_uranus_bigtts' },
  { label: 'zh_female_nvleishen_uranus_bigtts（女雷神 2.0）', value: 'zh_female_nvleishen_uranus_bigtts' },
  { label: 'zh_female_qinqienv_uranus_bigtts（亲切女声 2.0）', value: 'zh_female_qinqienv_uranus_bigtts' },
  { label: 'zh_male_kuailexiaodong_uranus_bigtts（快乐小东 2.0）', value: 'zh_male_kuailexiaodong_uranus_bigtts' },
  { label: 'zh_male_kailangxuezhang_uranus_bigtts（开朗学长 2.0）', value: 'zh_male_kailangxuezhang_uranus_bigtts' },
  { label: 'zh_male_youyoujunzi_uranus_bigtts（悠悠君子 2.0）', value: 'zh_male_youyoujunzi_uranus_bigtts' },
  { label: 'zh_female_wenjingmaomao_uranus_bigtts（文静毛毛 2.0）', value: 'zh_female_wenjingmaomao_uranus_bigtts' },
  { label: 'zh_female_zhixingnv_uranus_bigtts（知性女声 2.0）', value: 'zh_female_zhixingnv_uranus_bigtts' },
  { label: 'zh_male_qingshuangnanda_uranus_bigtts（清爽男大 2.0）', value: 'zh_male_qingshuangnanda_uranus_bigtts' },
  { label: 'zh_male_yuanboxiaoshu_uranus_bigtts（渊博小叔 2.0）', value: 'zh_male_yuanboxiaoshu_uranus_bigtts' },
  { label: 'zh_male_yangguangqingnian_uranus_bigtts（阳光青年 2.0）', value: 'zh_male_yangguangqingnian_uranus_bigtts' },
  { label: 'zh_female_qingchezizi_uranus_bigtts（清澈梓梓 2.0）', value: 'zh_female_qingchezizi_uranus_bigtts' },
  { label: 'zh_female_tianmeiyueyue_uranus_bigtts（甜美悦悦 2.0）', value: 'zh_female_tianmeiyueyue_uranus_bigtts' },
  { label: 'zh_female_xinlingjitang_uranus_bigtts（心灵鸡汤 2.0）', value: 'zh_female_xinlingjitang_uranus_bigtts' },
  { label: 'zh_male_wenrouxiaoge_uranus_bigtts（温柔小哥 2.0）', value: 'zh_male_wenrouxiaoge_uranus_bigtts' },
  { label: 'zh_female_roumeinvyou_uranus_bigtts（柔美女友 2.0）', value: 'zh_female_roumeinvyou_uranus_bigtts' },
  { label: 'zh_male_dongfanghaoran_uranus_bigtts（东方浩然 2.0）', value: 'zh_male_dongfanghaoran_uranus_bigtts' },
  { label: 'zh_female_wenrouxiaoya_uranus_bigtts（温柔小雅 2.0）', value: 'zh_female_wenrouxiaoya_uranus_bigtts' },
  { label: 'zh_male_tiancaitongsheng_uranus_bigtts（天才童声 2.0）', value: 'zh_male_tiancaitongsheng_uranus_bigtts' },
  { label: 'zh_female_wuzetian_uranus_bigtts（武则天 2.0）', value: 'zh_female_wuzetian_uranus_bigtts' },
  { label: 'zh_female_gujie_uranus_bigtts（顾姐 2.0）', value: 'zh_female_gujie_uranus_bigtts' },
  { label: 'zh_male_guanggaojieshuo_uranus_bigtts（广告解说 2.0）', value: 'zh_male_guanggaojieshuo_uranus_bigtts' },
  { label: 'zh_female_shaoergushi_uranus_bigtts（少儿故事 2.0）', value: 'zh_female_shaoergushi_uranus_bigtts' }
]

/** DashScope 各模型 → 可选音色映射（驱动 voice 下拉联动） */
const DASHSCOPE_MODEL_VOICES: Record<string, Array<{ label: string; value: string }>> = {
  'cosyvoice-v1': COSYVOICE_V1_VOICES,
  'cosyvoice-clone-v1': COSYVOICE_CLONE_V1_VOICES,
  'qwen-audio-3.0-tts-plus': QWEN_AUDIO_PLUS_VOICES,
  'qwen-audio-3.0-tts-flash': QWEN_AUDIO_FLASH_VOICES
}

/** 所有 TTS provider 类型的 schema 注册表 */
export const TTS_PROVIDER_SCHEMAS: Record<string, TtsProviderTypeSchema> = {
  dashscope: {
    type: 'dashscope',
    label: 'DashScope（阿里云 CosyVoice）',
    docUrl: 'https://help.aliyun.com/zh/model-studio/cosyvoice-tts-http-api',
    quotaUrl: 'https://bailian.console.aliyun.com/?tab=costing-balance#/costing-balance/free-quota',
    providerFields: [
      {
        key: 'apiKey',
        label: 'API Key',
        type: 'password',
        required: true,
        placeholder: '阿里云百炼 API Key'
      },
      {
        key: 'baseUrl',
        label: 'Base URL',
        type: 'text',
        required: false,
        defaultValue: 'https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/api/v1/services/audio/tts/SpeechSynthesizer',
        placeholder: '留空使用默认端点',
        description: '需将 {WorkspaceId} 替换为业务空间 ID（新端点要求域名带 WorkspaceId）'
      },
      {
        key: 'rateLimit',
        label: '每秒请求数上限',
        type: 'number',
        required: false,
        defaultValue: 3,
        min: 1,
        step: 1,
        description: '限制每秒发起的 TTS 合成请求数，默认 3（参考阿里云百炼 RPS=3），避免请求突发触发 429'
      }
    ],
    modelFields: [
      {
        key: 'model',
        label: '模型',
        type: 'select',
        required: false,
        defaultValue: 'qwen-audio-3.0-tts-flash',
        options: DASHSCOPE_MODEL_OPTIONS,
        allowCustom: true,
        placeholder: '选择模型或输入自定义模型名',
        description: '下拉列出当前有免费计划的模型，也可直接输入其他模型名；选择后下方「音色」下拉自动联动'
      },
      {
        key: 'voice',
        label: '音色 ID',
        type: 'select',
        required: true,
        defaultValue: 'longanhuan_v3.6',
        dependsOn: 'model',
        linkedOptions: DASHSCOPE_MODEL_VOICES,
        allowCustom: true,
        placeholder: '选择音色或输入自定义音色 ID',
        description: '必填，随「模型」联动展示该模型支持的系统音色（精选常用项），也可直接输入自定义音色 ID（如声音复刻的已创建音色）'
      },
      {
        key: 'format',
        label: '音频格式',
        type: 'select',
        required: false,
        defaultValue: 'mp3',
        options: [
          { label: 'mp3', value: 'mp3' },
          { label: 'wav', value: 'wav' },
          { label: 'pcm', value: 'pcm' },
          { label: 'opus', value: 'opus' }
        ]
      },
      {
        key: 'sampleRate',
        label: '采样率',
        type: 'number',
        required: false,
        defaultValue: 22050,
        min: 8000,
        max: 48000,
        step: 1000,
        description: '单位 Hz，可选值：8000、16000、22050（默认）、24000、44100、48000'
      },
      {
        key: 'volume',
        label: '音量',
        type: 'number',
        required: false,
        defaultValue: 50,
        min: 0,
        max: 100,
        step: 1,
        description: '0-100，默认 50'
      },
      {
        key: 'rate',
        label: '语速',
        type: 'number',
        required: false,
        defaultValue: 1.0,
        min: 0.5,
        max: 2.0,
        step: 0.1,
        description: '0.5-2.0，默认 1.0'
      },
      {
        key: 'pitch',
        label: '音调',
        type: 'number',
        required: false,
        defaultValue: 1.0,
        min: 0.5,
        max: 2.0,
        step: 0.1,
        description: '0.5-2.0，默认 1.0'
      },
      {
        key: 'seed',
        label: '随机种子',
        type: 'number',
        required: false,
        defaultValue: 0,
        min: 0,
        max: 65535,
        step: 1,
        description: '0-65535，相同 seed 可复现相同合成结果，默认 0'
      },
      {
        key: 'instruction',
        label: '指令（方言/情感/角色）',
        type: 'textarea',
        required: false,
        placeholder: '如 用四川话朗读、用悲伤的语气',
        description: '控制方言、情感或角色等合成效果，参考官方文档'
      }
    ]
  },
  baidu: {
    type: 'baidu',
    label: '百度短文本在线合成',
    docUrl: 'https://ai.baidu.com/ai-doc/SPEECH/Tk6j0zq0i',
    quotaUrl: 'https://console.bce.baidu.com/ai-engine',
    providerFields: [
      {
        key: 'apiKey',
        label: 'API Key',
        type: 'password',
        required: true,
        placeholder: '百度智能云 API Key'
      },
      {
        key: 'secretKey',
        label: 'Secret Key',
        type: 'password',
        required: true,
        placeholder: '百度智能云 Secret Key',
        description: '与 API Key 一起换取 access_token（30 天有效，后端自动刷新）'
      },
      {
        key: 'baseUrl',
        label: 'Base URL',
        type: 'text',
        required: false,
        defaultValue: 'https://tsn.baidu.com/text2audio',
        placeholder: '留空使用默认端点'
      },
      {
        key: 'rateLimit',
        label: '每秒请求数上限',
        type: 'number',
        required: false,
        defaultValue: 3,
        min: 1,
        step: 1,
        description: '限制每秒发起的 TTS 合成请求数，默认 3，避免请求突发被服务端限流'
      }
    ],
    modelFields: [
      {
        key: 'per',
        label: '发音人 ID',
        type: 'select',
        required: true,
        defaultValue: '0',
        options: [
          { label: '0（度小甜）', value: '0' },
          { label: '1（度小宇）', value: '1' },
          { label: '3（度小美）', value: '3' },
          { label: '4（度丫丫）', value: '4' },
          { label: '103（度米朵）', value: '103' },
          { label: '106（度博文）', value: '106' },
          { label: '110（度小童）', value: '110' },
          { label: '111（度小萌）', value: '111' },
          { label: '5003（度逍遥）', value: '5003' },
          { label: '5118（度小鹿）', value: '5118' },
          { label: '4117（度小萍）', value: '4117' },
          { label: '3688（度小峰）', value: '3688' },
          { label: '3689（度小雯）', value: '3689' },
          { label: '3690（度小琪）', value: '3690' },
          { label: '3691（度小飞）', value: '3691' },
          { label: '3692（度小莉）', value: '3692' },
          { label: '3693（度小娅）', value: '3693' },
          { label: '3694（度小茵）', value: '3694' },
          { label: '3695（度小妮）', value: '3695' },
          { label: '3696（度小帅）', value: '3696' },
          { label: '3697（度小菲）', value: '3697' },
          { label: '3698（度小元）', value: '3698' },
          { label: '3699（度小娇）', value: '3699' },
          { label: '3700（度小新）', value: '3700' },
          { label: '3701（度小璇）', value: '3701' },
          { label: '3702（度小彤）', value: '3702' },
          { label: '3703（度小强）', value: '3703' },
          { label: '3704（度小枫）', value: '3704' },
          { label: '3705（度小燕）', value: '3705' },
          { label: '3706（度小萱）', value: '3706' },
          { label: '3707（度小果）', value: '3707' },
          { label: '3708（度小嘟）', value: '3708' },
          { label: '3709（度小言）', value: '3709' },
          { label: '3710（度小莹）', value: '3710' },
          { label: '3711（度小辰）', value: '3711' },
          { label: '3712（度小维）', value: '3712' },
          { label: '3713（度小泽）', value: '3713' },
          { label: '3714（度小瑞）', value: '3714' },
          { label: '3715（度小雨）', value: '3715' },
          { label: '3716（度小洛）', value: '3716' },
          { label: '3717（度小糖）', value: '3717' },
          { label: '3718（度小兔）', value: '3718' },
          { label: '3719（度小曼）', value: '3719' },
          { label: '3720（度小云）', value: '3720' },
          { label: '3721（度小冉）', value: '3721' },
          { label: '3722（度小岚）', value: '3722' },
          { label: '3723（度小芹）', value: '3723' },
          { label: '3724（度小芸）', value: '3724' },
          { label: '3725（度小蕙）', value: '3725' },
          { label: '3726（度小薇）', value: '3726' },
          { label: '3727（度小芙）', value: '3727' },
          { label: '3728（度小菁）', value: '3728' },
          { label: '3729（度小瑶）', value: '3729' },
          { label: '3730（度小瑛）', value: '3730' },
          { label: '3731（度小莹）', value: '3731' },
          { label: '3732（度小璟）', value: '3732' },
          { label: '3733（度小璐）', value: '3733' },
          { label: '3734（度小珍）', value: '3734' },
          { label: '3735（度小玲）', value: '3735' },
          { label: '3736（度小珊）', value: '3736' },
          { label: '3737（度小玥）', value: '3737' },
          { label: '3738（度小琪）', value: '3738' },
          { label: '3739（度小琳）', value: '3739' },
          { label: '3740（度小璇）', value: '3740' },
          { label: '3741（度小瑜）', value: '3741' },
          { label: '3742（度小瑛）', value: '3742' },
          { label: '3743（度小瑶）', value: '3743' },
          { label: '3744（度小瑾）', value: '3744' },
          { label: '3745（度小璐）', value: '3745' },
          { label: '3746（度小瑾）', value: '3746' },
          { label: '3747（度小瑞）', value: '3747' },
          { label: '3748（度小萱）', value: '3748' },
          { label: '3749（度小甜）', value: '3749' },
          { label: '3750（度小萌）', value: '3750' },
          { label: '3751（度小然）', value: '3751' },
          { label: '3752（度小可）', value: '3752' },
          { label: '3753（度小爱）', value: '3753' },
          { label: '3754（度小暖）', value: '3754' },
          { label: '3755（度小汐）', value: '3755' },
          { label: '3756（度小沫）', value: '3756' },
          { label: '3757（度小清）', value: '3757' },
          { label: '3758（度小淇）', value: '3758' },
          { label: '3759（度小洛）', value: '3759' },
          { label: '3760（度小汐）', value: '3760' },
          { label: '3761（度小洁）', value: '3761' },
          { label: '3762（度小雯）', value: '3762' },
          { label: '3763（度小涵）', value: '3763' },
          { label: '3764（度小滢）', value: '3764' },
          { label: '3765（度小潇）', value: '3765' },
          { label: '3766（度小漩）', value: '3766' },
          { label: '3767（度小澈）', value: '3767' },
          { label: '3768（度小澜）', value: '3768' },
          { label: '3769（度小泓）', value: '3769' }
        ],
        placeholder: '请选择发音人',
        description: '参考百度语音官方文档获取发音人 ID'
      },
      {
        key: 'aue',
        label: '音频格式',
        type: 'select',
        required: false,
        defaultValue: '3',
        options: [
          { label: 'mp3', value: '3' },
          { label: 'pcm 16k', value: '4' },
          { label: 'pcm 8k', value: '5' },
          { label: 'wav', value: '6' }
        ]
      },
      {
        key: 'spd',
        label: '语速',
        type: 'number',
        required: false,
        defaultValue: 5,
        min: 0,
        max: 15,
        step: 1,
        description: '0-15，默认 5'
      },
      {
        key: 'pit',
        label: '音调',
        type: 'number',
        required: false,
        defaultValue: 5,
        min: 0,
        max: 15,
        step: 1,
        description: '0-15，默认 5'
      },
      {
        key: 'vol',
        label: '音量',
        type: 'number',
        required: false,
        defaultValue: 5,
        min: 0,
        max: 15,
        step: 1,
        description: '0-15，默认 5'
      },
      {
        key: 'audioCtrl',
        label: 'audio_ctrl',
        type: 'textarea',
        required: false,
        placeholder: 'JSON 字符串（采样率/AIGC 标识），留空不设置',
        description: '百度要求传 JSON 字符串，如 {"aigc":1}'
      },
      {
        key: 'textCtrl',
        label: 'text_ctrl',
        type: 'textarea',
        required: false,
        placeholder: 'JSON 字符串（情感 emo），留空不设置',
        description: '百度要求传 JSON 字符串，如 {"emo":1}'
      }
    ]
  },
  volcengine: {
    type: 'volcengine',
    label: '火山引擎（豆包语音合成大模型 2.0）',
    docUrl: 'https://www.volcengine.com/docs/6561/2528925',
    quotaUrl: 'https://console.volcengine.com/speech/new/setting/activate?projectName=default',
    providerFields: [
      {
        key: 'apiKey',
        label: 'API Key',
        type: 'password',
        required: true,
        placeholder: '火山引擎语音合成 API Key',
        description: '新版控制台「API Key 管理」获取，鉴权头 X-Api-Key，无需 App ID'
      },
      {
        key: 'baseUrl',
        label: 'TTS API 地址',
        type: 'text',
        required: false,
        defaultValue: 'https://openspeech.bytedance.com/api/v3/tts/unidirectional',
        placeholder: '留空使用默认 TTS 端点',
        description: '火山引擎单向流式语音合成端点（默认 /api/v3/tts/unidirectional）'
      },
      {
        key: 'rateLimit',
        label: '每秒请求数上限',
        type: 'number',
        required: false,
        defaultValue: 3,
        min: 1,
        step: 1,
        description: '限制每秒发起的 TTS 合成请求数，默认 3，避免请求突发被服务端限流'
      }
    ],
    modelFields: [
      {
        key: 'resourceId',
        label: '资源 ID',
        type: 'select',
        required: true,
        defaultValue: 'seed-tts-2.0',
        options: [
          { label: 'seed-tts-2.0（豆包语音合成大模型 2.0，推荐）', value: 'seed-tts-2.0' },
          { label: 'seed-tts-1.0（豆包语音合成大模型 1.0）', value: 'seed-tts-1.0' },
          { label: 'seed-icl-2.0（豆包声音复刻大模型 2.0）', value: 'seed-icl-2.0' }
        ],
        placeholder: '请选择资源 ID',
        description: '即鉴权头 X-Api-Resource-Id。2.0 需与下方音色配套（2.0 只能搭配 2.0 音色）'
      },
      {
        key: 'speaker',
        label: '音色 ID',
        type: 'select',
        required: true,
        defaultValue: 'zh_female_vv_uranus_bigtts',
        allowCustom: true,
        options: VOLCENGINE_SEED2_VOICES,
        placeholder: '可下拉选择或输入自定义音色 ID',
        description: '必填。豆包语音合成大模型 2.0 标准音色共 93 个（下拉可筛选）；声音复刻/角色扮演类 ICL 音色需搭配 seed-icl-2.0，可借助 allowCustom 直接输入相应 voice_id'
      },
      {
        key: 'format',
        label: '音频格式',
        type: 'select',
        required: false,
        defaultValue: 'mp3',
        options: [
          { label: 'mp3', value: 'mp3' },
          { label: 'pcm', value: 'pcm' },
          { label: 'ogg_opus', value: 'ogg_opus' },
          { label: 'wav', value: 'wav' }
        ],
        description: '流式场景推荐 pcm，不建议 wav'
      },
      {
        key: 'sampleRate',
        label: '采样率',
        type: 'number',
        required: false,
        defaultValue: 24000,
        min: 8000,
        max: 48000,
        step: 1000,
        description: '单位 Hz，可选 8000、16000、22050、24000、32000、44100、48000'
      },
      {
        key: 'speechRate',
        label: '语速',
        type: 'number',
        required: false,
        defaultValue: 0,
        min: -50,
        max: 100,
        step: 1,
        description: '-50~100，100 为 2.0 倍速、-50 为 0.5 倍速，默认 0'
      },
      {
        key: 'loudnessRate',
        label: '音量',
        type: 'number',
        required: false,
        defaultValue: 0,
        min: -50,
        max: 100,
        step: 1,
        description: '-50~100，100 为 2.0 倍音量、-50 为 0.5 倍音量，默认 0'
      },
      {
        key: 'silenceDuration',
        label: '末尾静音时长',
        type: 'number',
        required: false,
        defaultValue: 0,
        min: 0,
        max: 30000,
        step: 10,
        description: '文本末尾追加静音时长（ms），范围 0~30000，默认 0'
      },
      {
        key: 'enableSubtitle',
        label: '字幕时间戳',
        type: 'select',
        required: false,
        defaultValue: 'false',
        options: [
          { label: '关闭', value: 'false' },
          { label: '开启', value: 'true' }
        ],
        description: '仅 2.0 支持，开启后返回字级别时间戳（本项目当前不展示，建议关闭）'
      }
    ]
  },
  system: {
    type: 'system',
    label: '系统播报（Windows SAPI / macOS say，离线）',
    docUrl: 'https://learn.microsoft.com/zh-cn/dotnet/api/system.speech.synthesis.speechsynthesizer',
    // 无 provider 级字段：系统播报调用操作系统自带能力，无需 apiKey/baseUrl
    providerFields: [],
    modelFields: [
      {
        key: 'voice',
        label: '音色',
        type: 'select',
        required: false,
        optionsSource: 'systemVoices',
        placeholder: '请选择系统已安装音色',
        description: '下拉列出当前系统已安装的音色（Windows SAPI / macOS say），留空使用系统默认音色'
      },
      {
        key: 'rate',
        label: '语速',
        type: 'number',
        required: false,
        defaultValue: 0,
        min: -10,
        max: 300,
        step: 1,
        description: 'Windows：-10~+10（SAPI Rate）；macOS：每分钟字数 100~300（say -r，0 表示不设置）'
      },
      {
        key: 'volume',
        label: '音量',
        type: 'number',
        required: false,
        defaultValue: 100,
        min: 0,
        max: 100,
        step: 1,
        description: '0-100，仅 Windows 生效（SAPI Volume）；macOS say 不支持音量参数'
      }
    ]
  },
  'edge-tts': {
    type: 'edge-tts',
    label: 'Edge TTS（微软免费在线）',
    docUrl: 'https://github.com/rany2/edge-tts',
    // 无 provider 级字段：edge-tts 为命令行接口，无需 apiKey/baseUrl
    providerFields: [],
    modelFields: [
      {
        key: 'voice',
        label: '音色',
        type: 'select',
        required: true,
        defaultValue: 'zh-CN-XiaoxiaoNeural',
        options: [
          { label: 'zh-CN-XiaoxiaoNeural（晓晓）', value: 'zh-CN-XiaoxiaoNeural' },
          { label: 'zh-CN-XiaoyiNeural（晓伊）', value: 'zh-CN-XiaoyiNeural' },
          { label: 'zh-CN-YunjianNeural（云健）', value: 'zh-CN-YunjianNeural' },
          { label: 'zh-CN-YunxiNeural（云希）', value: 'zh-CN-YunxiNeural' },
          { label: 'zh-CN-YunyangNeural（云扬）', value: 'zh-CN-YunyangNeural' }
        ],
        placeholder: '请选择音色',
        description: '微软免费在线中文音色，质量极佳'
      },
      {
        key: 'rate',
        label: '语速',
        type: 'text',
        required: false,
        defaultValue: '+0%',
        placeholder: '如 +0%、+10%、-20%',
        description: '语速百分比，默认 +0%'
      },
      {
        key: 'volume',
        label: '音量',
        type: 'text',
        required: false,
        defaultValue: '+0%',
        placeholder: '如 +0%、+10%、-20%',
        description: '音量百分比，默认 +0%'
      },
      {
        key: 'pitch',
        label: '音调',
        type: 'text',
        required: false,
        defaultValue: '+0Hz',
        placeholder: '如 +0Hz、+10Hz、-5Hz',
        description: '音调偏移，默认 +0Hz'
      }
    ]
  }
}

/** TTS provider 类型下拉选项（从 schema 注册表派生） */
export const TTS_PROVIDER_TYPE_OPTIONS = Object.values(TTS_PROVIDER_SCHEMAS).map((s) => ({
  label: s.label,
  value: s.type
}))

/** TTS provider 类型 → 中文标签映射（卡片展示用） */
export const TTS_TYPE_LABEL: Record<string, string> = Object.fromEntries(
  Object.values(TTS_PROVIDER_SCHEMAS).map((s) => [s.type, s.label])
)

/** 根据 provider type 取 schema，找不到时返回 null */
export function getTtsProviderSchema(type: string): TtsProviderTypeSchema | null {
  return TTS_PROVIDER_SCHEMAS[type] ?? null
}

/**
 * 从 TtsProviderDefinition 读取指定 provider 级字段值。
 *
 * apiKey/baseUrl/rateLimit 从顶层字段读取，其他字段从 provider.extra 读取。
 * @returns 字段值（找不到时返回 undefined）
 */
export function readProviderField(
  provider: {
    apiKey: string | null
    baseUrl: string | null
    rateLimit?: number | null
    extra?: Record<string, unknown> | null
  },
  key: string
): unknown {
  if (key === 'apiKey') return provider.apiKey ?? ''
  if (key === 'baseUrl') return provider.baseUrl ?? ''
  if (key === 'rateLimit') return provider.rateLimit ?? ''
  return provider.extra?.[key] ?? ''
}

/**
 * 从 TtsModelDefinition 读取指定 model 级字段值。
 *
 * 所有字段从 model.params 读取，找不到时返回 undefined。
 */
export function readModelField(model: { params: Record<string, unknown> }, key: string): unknown {
  return model.params[key] ?? ''
}

/**
 * 把表单字段值列表写入 TtsProviderDefinition 形态的局部对象。
 *
 * apiKey/baseUrl/rateLimit 写入顶层字段，其他字段写入 extra。
 * @param values 字段值映射（key → value），空串/undefined 不写入
 */
export function buildProviderFields(
  schema: TtsProviderTypeSchema,
  values: Record<string, unknown>
): {
  apiKey: string | null
  baseUrl: string | null
  rateLimit: number | null
  extra: Record<string, unknown>
} {
  let apiKey: string | null = null
  let baseUrl: string | null = null
  let rateLimit: number | null = null
  const extra: Record<string, unknown> = {}

  for (const field of schema.providerFields) {
    const raw = values[field.key]
    if (field.key === 'apiKey') {
      const v = typeof raw === 'string' ? raw.trim() : raw
      apiKey = v ? String(v) : null
    } else if (field.key === 'baseUrl') {
      const v = typeof raw === 'string' ? raw.trim() : raw
      baseUrl = v ? String(v) : null
    } else if (field.key === 'rateLimit') {
      // 顶层数字字段：仅当为合法正整数时写入，否则置 null（后端用默认值 3）
      const n = typeof raw === 'number' ? raw : Number(raw)
      rateLimit = Number.isFinite(n) && n > 0 ? n : null
    } else {
      // 其他 provider 级字段（如 baidu.secretKey）写入 extra
      if (raw !== undefined && raw !== '' && raw !== null) {
        extra[field.key] = raw
      }
    }
  }
  return { apiKey, baseUrl, rateLimit, extra }
}

/**
 * 把表单字段值列表写入 TtsModelDefinition 形态的局部对象。
 *
 * 所有字段写入 params，空串/undefined 不写入。
 */
export function buildModelFields(
  schema: TtsProviderTypeSchema,
  values: Record<string, unknown>
): Record<string, unknown> {
  const params: Record<string, unknown> = {}
  for (const field of schema.modelFields) {
    const raw = values[field.key]
    if (raw !== undefined && raw !== '' && raw !== null) {
      params[field.key] = raw
    }
  }
  return params
}

/**
 * 联动字段更新辅助：当联动源字段（如 model）值变化时，若其依赖字段（如 voice）的当前值
 * 不在新联动映射中，则将该字段值重置为空（避免保存一个与模型不匹配的音色）。
 *
 * 用于 Add/Edit Model 弹窗的字段更新回调，需在每次字段变化时调用。
 * 注意：allowCustom 字段（可下拉又可自由输入，如 model/voice）不参与重置，
 * 因为用户可能输入了候选列表之外的自定义值，切换模型时应保留其已填内容。
 * @param modelFields 当前 provider 的 modelFields schema
 * @param values 变化前的全部字段值映射
 * @param changedKey 本次变化的字段 key
 * @param changedValue 本次变化的字段新值
 * @returns 更新后的字段值映射（新对象）
 */
export function applyLinkedReset(
  modelFields: TtsFieldSchema[],
  values: Record<string, unknown>,
  changedKey: string,
  changedValue: unknown
): Record<string, unknown> {
  const next = { ...values, [changedKey]: changedValue }
  for (const field of modelFields) {
    if (field.dependsOn !== changedKey) continue
    // 允许自由输入的字段保留已填值，不强制重置
    if (field.allowCustom) continue
    const options = field.linkedOptions?.[String(changedValue)] ?? []
    const current = next[field.key]
    const isSet = current !== undefined && current !== null && current !== ''
    if (isSet && !options.some((o) => String(o.value) === String(current))) {
      next[field.key] = ''
    }
  }
  return next
}
