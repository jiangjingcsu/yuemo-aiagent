<!--
  添加模型弹窗：在 Settings → Models tab 点击「添加模型」时弹出。

  交互流程：
    1. 用户切换"使用已有 Provider / 新建 Provider"
       - 已有 Provider：下拉选择 providerKey
       - 新建 Provider：输入 provider 标识、baseUrl、apiKey、apiFormat
    2. 输入模型信息：model id、display name、temperature
    3. 勾选"设为默认值"（可选）
    4. 点击确定 → 调 settingsConfigStore.addProvider/addModel/setDefaultModel → saveSettings → emit 'saved'
    5. 关闭弹窗 + reset 表单

  ponytail:
    - apiFormat 下拉与编辑弹窗保持一致（openai/volcano/ollama），anthropic 为后端预留 case，前端 UI 暂不暴露
    - 新建 Provider 模式下 addProvider 已自动避免 key 冲突（store 内部 uniqueProviderKey）
    - 表单校验通过 required + 简单 if 判断，避免引入重型校验库
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  NModal,
  NForm,
  NFormItem,
  NInput,
  NInputNumber,
  NButton,
  NSpace,
  NSelect,
  NIcon,
  NRadioGroup,
  NRadio,
  NCheckbox,
  useMessage
} from 'naive-ui'
import { AddOutline, CheckmarkCircleOutline, CloseCircleOutline } from '@vicons/ionicons5'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import { useStorageStore } from '@renderer/stores/storage'
import { DELIVERY_OPTIONS, DEFAULT_DELIVERY, DEFAULT_MAX_TOKENS, DEFAULT_INPUT_MAX_TOKENS } from '@renderer/types/session'

const props = defineProps<{ show: boolean; presetProviderKey?: string }>()
const emit = defineEmits<{
  (e: 'update:show', value: boolean): void
  (e: 'saved'): void
}>()

const settingsConfigStore = useSettingsConfigStore()
const storageStore = useStorageStore()
const message = useMessage()

/** 对象存储 provider 下拉选项（url 投递时选择存储后端；来自 storageStore） */
const storageProviderOptions = computed(() => {
  const list = storageStore.providerList
  return [
    { label: '默认（后端自动选择）', value: '' },
    ...list.map((item) => ({ label: item.key, value: item.key }))
  ]
})

/** Provider 选择模式 */
type ProviderMode = 'select' | 'new'

const form = ref({
  mode: 'select' as ProviderMode,
  // 已有 provider 模式
  selectedProviderKey: '' as string,
  // 新建 provider 模式
  newProviderName: '',
  baseUrl: '',
  apiKey: '',
  apiFormat: 'openai',
  // 模型字段（两种模式共用）
  modelId: '',
  displayName: '',
  temperature: null as number | null,
  // 是否支持多模态
  multimodal: false,
  // 图片投递方式（url=对象存储上传 / base64=直接编码），仅 multimodal=true 时有意义
  deliveryMode: DEFAULT_DELIVERY.mode as 'url' | 'base64',
  // 对象存储 provider key（''/null 表示使用后端默认，仅 mode=url 时有意义）
  deliveryProvider: '' as string,
  // 最大输出 token 数（null 表示使用后端默认 64000）
  maxTokens: null as number | null,
  // 输入最大 token 数 / 上下文窗口大小（null 表示未配置，压缩阈值回退到 yml 固定值）
  inputMaxTokens: null as number | null,
  // 推理等级（low/medium/high/max/xhigh，''/null 表示不设置，普通聊天模型不发送该参数）
  reasoningEffort: '',
  // 是否回传推理内容给 LLM（关闭/开启两态，默认关闭）
  // 用字符串承载（'true' / 'false'），因 NSelect 的 Value 类型仅支持 string|number
  pushReasoning: 'false',
  // extraBody JSON 字符串（提交时解析为对象，空串表示不设置）
  extraBodyText: '',
  // 设为默认值（默认勾选：用户添加模型通常希望它成为默认模型）
  setDefault: true
})

/**
 * extraBody 实时输入值。
 * ponytail: Naive UI NInput 在 IME composition 期间不更新 v-model，
 * 用独立的 ref 通过原生 input 事件捕获 textarea 实时值，绕过 IME 延迟。
 */
const extraBodyRawText = ref('')

/** 原生 input 事件处理器：捕获 textarea 实时值（含 IME 输入中的文本） */
function handleExtraBodyInput(value: string): void {
  extraBodyRawText.value = value
}

/** apiFormat 下拉选项（与编辑弹窗保持一致，与后端 ChatModelRegistry 分发一致；anthropic 为后端预留 case，前端 UI 暂不暴露） */
const apiFormatOptions = [
  { label: 'openai', value: 'openai' },
  { label: 'volcano', value: 'volcano' },
  { label: 'ollama', value: 'ollama' }
]

/** 推理等级下拉选项（'' 表示不设置，普通聊天模型不发送该参数；low/medium 与 xhigh 为兼容取值，DeepSeek 服务端分别映射为 high/max） */
const reasoningEffortOptions = [
  { label: '不设置', value: '' },
  { label: 'low', value: 'low' },
  { label: 'medium', value: 'medium' },
  { label: 'high', value: 'high' },
  { label: 'max', value: 'max' },
  { label: 'xhigh', value: 'xhigh' }
]

/** 推理内容回传下拉选项（关闭/开启两态，用字符串承载以适配 NSelect Value 类型） */
const pushReasoningOptions = [
  { label: '关闭', value: 'false' },
  { label: '开启', value: 'true' }
]

/** 已有 provider 列表（用于下拉选项） */
const providerOptions = computed(() => {
  const cm = settingsConfigStore.settings.chatModels
  if (!cm) return []
  return Object.keys(cm.providers).map((key) => {
    const def = cm.providers[key]
    return {
      label: `${key} · ${def.apiFormat}`,
      value: key
    }
  })
})

/** 是否已有 provider 可选 */
const hasExistingProvider = computed(() => providerOptions.value.length > 0)

/** 是否处于「在指定 provider 内添加模型」模式（锁定使用已有 Provider，隐藏新建 Provider 分支） */
const presetLocked = computed(() =>
  !!props.presetProviderKey && providerOptions.value.some((o) => o.value === props.presetProviderKey)
)

/** 弹窗显示/隐藏双向绑定 */
const dialogShow = computed({
  get: () => props.show,
  set: (v: boolean) => emit('update:show', v)
})

/** extraBody JSON 格式实时校验错误信息（null 表示通过） */
const extraBodyError = computed(() => {
  const text = extraBodyRawText.value.trim()
  if (!text) return null
  try {
    JSON.parse(text)
    return null
  } catch {
    return 'extraBody 不是合法的 JSON 格式'
  }
})

/** 表单校验：返回错误消息（null 表示通过） */
function validate(): string | null {
  if (form.value.mode === 'select') {
    if (!form.value.selectedProviderKey) return '请选择 Provider'
  } else {
    if (!form.value.newProviderName.trim()) return '请输入 Provider 标识'
    if (!form.value.baseUrl.trim()) return '请输入 baseUrl'
  }
  if (!form.value.modelId.trim()) return '请输入模型 ID'
  if (form.value.maxTokens !== null && form.value.maxTokens < 4096) {
    return 'maxTokens 不能小于 4096'
  }
  return null
}

/** 解析 extraBody 文本为对象，空串返回 null */
function parseExtraBody(): Record<string, unknown> | null {
  const text = extraBodyRawText.value.trim()
  if (!text) return null
  return JSON.parse(text)
}

/** 重置表单到初始状态（每次打开时调用） */
function resetForm(): void {
  const preset = props.presetProviderKey
  const presetExists = !!preset && providerOptions.value.some((o) => o.value === preset)
  form.value = {
    // 预选 provider 时锁定「使用已有 Provider」模式；否则按是否有 provider 决定默认模式
    mode: presetExists ? 'select' : hasExistingProvider.value ? 'select' : 'new',
    selectedProviderKey: presetExists ? preset : hasExistingProvider.value ? providerOptions.value[0]?.value ?? '' : '',
    newProviderName: '',
    baseUrl: '',
    apiKey: '',
    apiFormat: 'openai',
    modelId: '',
    displayName: '',
    temperature: null,
    multimodal: false,
    deliveryMode: DEFAULT_DELIVERY.mode,
    deliveryProvider: '',
    maxTokens: null,
    inputMaxTokens: null,
    extraBodyText: '',
    reasoningEffort: '',
    pushReasoning: 'false',
    setDefault: true
  }
  extraBodyRawText.value = ''
}

// 弹窗打开时初始化表单（确保拉到最新 provider 列表）+ 刷新对象存储 provider（供存储 Provider 下拉）
watch(
  () => props.show,
  (show) => {
    if (show) {
      resetForm()
      void storageStore.fetchConfig()
    }
  }
)

/** 提交：构造 provider+model 数据并保存 */
async function handleSubmit(): Promise<void> {
  const err = validate()
  if (err) {
    message.warning(err)
    return
  }

  const modelId = form.value.modelId.trim()
  const displayName = form.value.displayName.trim() || modelId
  const temperature = form.value.temperature
  const multimodal = form.value.multimodal
  const maxTokens = form.value.maxTokens ?? DEFAULT_MAX_TOKENS
  const inputMaxTokens = form.value.inputMaxTokens ?? DEFAULT_INPUT_MAX_TOKENS
  const extraBody = parseExtraBody()
  const model = {
    model: modelId,
    displayName,
    temperature,
    multimodal,
    delivery: multimodal
      ? { mode: form.value.deliveryMode, provider: form.value.deliveryProvider || null }
      : null,
    maxTokens,
    inputMaxTokens,
    reasoningEffort: form.value.reasoningEffort === '' ? null : form.value.reasoningEffort,
    pushReasoningToLlm: form.value.pushReasoning === 'true',
    extraBody
  }

  let providerKey: string
  if (form.value.mode === 'select') {
    providerKey = form.value.selectedProviderKey
  } else {
    // 新建 provider
    providerKey = settingsConfigStore.addProvider(form.value.newProviderName.trim(), {
      baseUrl: form.value.baseUrl.trim(),
      apiKey: form.value.apiKey.trim() || undefined,
      apiFormat: form.value.apiFormat
    })
  }

  settingsConfigStore.addModel(providerKey, model)

  // 设为默认值
  if (form.value.setDefault) {
    settingsConfigStore.setDefaultModel(providerKey, modelId)
  }

  const ok = await settingsConfigStore.saveSettings()
  if (ok) {
    message.success('模型添加成功')
    emit('saved')
    dialogShow.value = false
  } else {
    message.error(settingsConfigStore.error ?? '保存失败')
  }
}

/** 取消：直接关闭弹窗 */
function handleCancel(): void {
  dialogShow.value = false
}
</script>

<template>
  <NModal
    v-model:show="dialogShow"
    :mask-closable="false"
    :close-on-esc="true"
    preset="card"
    style="width: 560px; max-width: 90vw; max-height: 85vh; overflow: auto;"
    :bordered="false"
  >
    <template #header>
      <div class="dialog-header">
        <NIcon size="18" class="header-icon">
          <AddOutline />
        </NIcon>
        <span>添加模型</span>
      </div>
    </template>

    <NForm label-placement="top" class="add-model-form">
      <!-- Provider 模式切换（预选 provider 时隐藏，直接进入「仅添加模型」） -->
      <NFormItem v-if="!presetLocked" label="Provider 模式">
        <NRadioGroup v-model:value="form.mode">
          <NRadio value="select" :disabled="!hasExistingProvider">
            使用已有 Provider
          </NRadio>
          <NRadio value="new">新建 Provider</NRadio>
        </NRadioGroup>
      </NFormItem>

      <!-- 已有 Provider 模式 -->
      <template v-if="form.mode === 'select'">
        <NFormItem label="选择 Provider" required>
          <NSelect
            v-model:value="form.selectedProviderKey"
            :options="providerOptions"
            :disabled="presetLocked"
            placeholder="请选择 Provider"
          />
        </NFormItem>
      </template>

      <!-- 新建 Provider 模式 -->
      <template v-else>
        <NFormItem label="Provider 标识" required>
          <NInput
            v-model:value="form.newProviderName"
            placeholder="如 openai-compatible / deepseek / glm"
          />
        </NFormItem>
        <div class="form-row">
          <NFormItem label="baseUrl" required>
            <NInput
              v-model:value="form.baseUrl"
              placeholder="https://api.openai.com / http://localhost:11434"
            />
          </NFormItem>
          <NFormItem label="API 格式">
            <NSelect
              v-model:value="form.apiFormat"
              :options="apiFormatOptions"
            />
          </NFormItem>
        </div>
        <NFormItem label="API Key">
          <NInput
            v-model:value="form.apiKey"
            type="password"
            show-password-on="click"
            placeholder="Ollama 可留空"
          />
        </NFormItem>
      </template>

      <div class="separator"></div>

      <!-- 模型字段（两种模式共用） -->
      <div class="form-row">
        <NFormItem label="模型 ID" required>
          <NInput
            v-model:value="form.modelId"
            placeholder="如 gpt-4o / qwen2.5:7b / agnes-2.0-flash"
          />
        </NFormItem>
        <NFormItem label="模型别名">
          <NInput
            v-model:value="form.displayName"
            placeholder="留空则使用模型 ID"
          />
        </NFormItem>
      </div>
      <div class="form-row">
        <NFormItem label="temperature">
          <NInputNumber
            v-model:value="form.temperature"
            :step="0.1"
            :min="0"
            :max="2"
            placeholder="留空使用模型默认值"
            style="width: 100%"
          />
        </NFormItem>
        <NFormItem label="支持多模态">
          <NCheckbox v-model:checked="form.multimodal">
            支持图片输入
          </NCheckbox>
        </NFormItem>
      </div>
      <NFormItem v-if="form.multimodal" label="图片投递方式">
        <NSelect
          v-model:value="form.deliveryMode"
          :options="DELIVERY_OPTIONS"
          placeholder="选择图片投递方式"
        />
      </NFormItem>
      <NFormItem v-if="form.multimodal && form.deliveryMode === 'url'" label="存储 Provider">
        <NSelect
          v-model:value="form.deliveryProvider"
          :options="storageProviderOptions"
          placeholder="选择对象存储 Provider"
        />
      </NFormItem>
      <NFormItem label="maxTokens">
        <NInputNumber
          v-model:value="form.maxTokens"
          :step="1024"
          :min="4096"
          placeholder="留空使用默认值 32000"
          style="width: 100%"
        />
      </NFormItem>
      <NFormItem label="inputMaxTokens">
        <NInputNumber
          v-model:value="form.inputMaxTokens"
          :step="1024"
          :min="1"
          placeholder="留空使用默认值 128000"
          style="width: 100%"
        />
      </NFormItem>
      <NFormItem label="推理等级">
        <NSelect
          v-model:value="form.reasoningEffort"
          :options="reasoningEffortOptions"
          placeholder="选择推理等级"
        />
      </NFormItem>
      <NFormItem label="推理内容回传" help="默认关闭。使用 DeepSeek、Kimi 等思考模型并开启推理时，必须开启回传，否则工具调用轮次可能报 400。">
        <NSelect
          v-model:value="form.pushReasoning"
          :options="pushReasoningOptions"
          placeholder="选择是否回传推理内容"
        />
      </NFormItem>
      <NFormItem
        label="extraBody"
        :validation-status="extraBodyError ? 'error' : undefined"
        :feedback="extraBodyError ?? undefined"
      >
        <NInput
          v-model:value="form.extraBodyText"
          type="textarea"
          :autosize="{ minRows: 4, maxRows: 8 }"
          @update:value="handleExtraBodyInput"
          placeholder='OpenAI 兼容 provider 扩展参数（JSON），如 {"chat_template_kwargs":{"enable_thinking":true}}，留空不设置'
        />
      </NFormItem>
      <NFormItem label="设为默认值">
        <NCheckbox v-model:checked="form.setDefault">
          设为默认模型
        </NCheckbox>
      </NFormItem>
    </NForm>

    <template #footer>
      <NSpace justify="end" :size="8">
        <NButton @click="handleCancel">
          <template #icon><NIcon><CloseCircleOutline /></NIcon></template>
          取消
        </NButton>
        <NButton
          type="primary"
          :loading="settingsConfigStore.saving"
          :disabled="!!extraBodyError"
          @click="handleSubmit"
        >
          <template #icon><NIcon><CheckmarkCircleOutline /></NIcon></template>
          确定
        </NButton>
      </NSpace>
    </template>
  </NModal>
</template>

<style scoped>
.dialog-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm, 8px);
}

.header-icon {
  color: var(--color-primary);
}

.add-model-form {
  display: flex;
  flex-direction: column;
}

.form-row {
  display: flex;
  gap: 12px;
}

.form-row > * {
  flex: 1;
}

.separator {
  height: 1px;
  background: var(--border-color, rgba(255, 255, 255, 0.1));
  margin: 8px 0 16px;
}
</style>
