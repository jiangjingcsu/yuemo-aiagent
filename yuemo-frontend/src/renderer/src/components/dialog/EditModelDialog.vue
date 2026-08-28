<!--
  编辑模型弹窗：在 Models tab 中点击模型行的「编辑」按钮时弹出。

  交互流程：
    1. props.target 由父组件传入（{ providerKey, model } | null）
    2. 弹窗打开时根据 target 回填表单
    3. 用户编辑 model id / displayName / temperature / 是否设为默认模型
    4. 点击确定 → 在 store 中按 model id 查找索引 → updateModel → saveSettings → emit 'saved'
    5. 关闭弹窗 + reset 表单

  ponytail:
    - 通过 settingsConfigStore.settings.chatModels.providers[providerKey].models.findIndex 找索引，避免父组件维护 index
    - 切换"设为默认值"勾选框时直接更新 store.defaultModel（保存时一并提交）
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
  NTag,
  NIcon,
  NCheckbox,
  NSelect,
  useMessage
} from 'naive-ui'
import { CreateOutline, CheckmarkCircleOutline, CloseCircleOutline } from '@vicons/ionicons5'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import { useStorageStore } from '@renderer/stores/storage'
import { DELIVERY_OPTIONS, DEFAULT_DELIVERY, DEFAULT_MAX_TOKENS, DEFAULT_INPUT_MAX_TOKENS } from '@renderer/types/session'
import type { ChatSettingsModel } from '@renderer/types/api'

/** 父组件传入的编辑目标 */
interface EditModelTarget {
  providerKey: string
  model: ChatSettingsModel
}

const props = defineProps<{
  show: boolean
  target: EditModelTarget | null
}>()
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

/** 表单状态 */
const form = ref({
  model: '',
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
  // extraBody JSON 字符串（提交时解析为对象，空串表示清除）
  extraBodyText: '',
  setDefault: false
})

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

/** 弹窗显示/隐藏双向绑定 */
const dialogShow = computed({
  get: () => props.show,
  set: (v: boolean) => emit('update:show', v)
})

/**
 * 弹窗打开时回填表单：
 * - model/displayName/temperature 直接从 target.model 复制
 * - setDefault：根据当前 store.defaultModel 判断
 */
watch(
  () => props.show,
  (show) => {
    if (show && props.target) {
      const dm = settingsConfigStore.settings.chatModels?.defaultModel
      const extra = props.target.model.extraBody
      form.value = {
        model: props.target.model.model,
        displayName: props.target.model.displayName,
        temperature: props.target.model.temperature,
        multimodal: props.target.model.multimodal ?? false,
        deliveryMode: (props.target.model.delivery?.mode as 'url' | 'base64') || DEFAULT_DELIVERY.mode,
        deliveryProvider: props.target.model.delivery?.provider ?? '',
        maxTokens: props.target.model.maxTokens ?? null,
        inputMaxTokens: props.target.model.inputMaxTokens ?? null,
        reasoningEffort: props.target.model.reasoningEffort ?? '',
        pushReasoning: String(props.target.model.pushReasoningToLlm ?? false),
        extraBodyText: extra ? JSON.stringify(extra, null, 2) : '',
        setDefault: dm?.provider === props.target.providerKey && dm.model === props.target.model.model
      }
      extraBodyRawText.value = form.value.extraBodyText
      // 刷新对象存储 provider（供存储 Provider 下拉）
      void storageStore.fetchConfig()
    }
  }
)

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
  if (!form.value.model.trim()) return '模型 ID 不能为空'
  if (form.value.maxTokens !== null && form.value.maxTokens < 4096) {
    return 'maxTokens 不能小于 4096'
  }
  return null
}

/** 解析 extraBody 文本为对象，空串返回 null（表示清除） */
function parseExtraBody(): Record<string, unknown> | null {
  const text = extraBodyRawText.value.trim()
  if (!text) return null
  return JSON.parse(text)
}

/** 提交：查找索引 → updateModel → 可选 setDefaultModel → saveSettings */
async function handleSubmit(): Promise<void> {
  if (!props.target) {
    message.error('目标模型丢失，请重新打开')
    return
  }
  const err = validate()
  if (err) {
    message.warning(err)
    return
  }

  const { providerKey, model: original } = props.target
  const cm = settingsConfigStore.settings.chatModels
  if (!cm) {
    message.error('ChatModels 配置未加载，请刷新页面')
    return
  }
  const def = cm.providers[providerKey]
  if (!def) {
    message.error('Provider 已不存在，请刷新页面')
    return
  }
  const idx = def.models.findIndex((m) => m.model === original.model)
  if (idx < 0) {
    message.error('未找到原模型，可能已被修改，请刷新页面')
    return
  }

  const newModelId = form.value.model.trim()
  const newDisplayName = form.value.displayName.trim() || newModelId

  settingsConfigStore.updateModel(providerKey, idx, {
    model: newModelId,
    displayName: newDisplayName,
    temperature: form.value.temperature,
    multimodal: form.value.multimodal,
    delivery: form.value.multimodal
      ? { mode: form.value.deliveryMode, provider: form.value.deliveryProvider || null }
      : null,
    maxTokens: form.value.maxTokens ?? DEFAULT_MAX_TOKENS,
    inputMaxTokens: form.value.inputMaxTokens ?? DEFAULT_INPUT_MAX_TOKENS,
    reasoningEffort: form.value.reasoningEffort === '' ? null : form.value.reasoningEffort,
    pushReasoningToLlm: form.value.pushReasoning === 'true',
    extraBody: parseExtraBody()
  })

  // 处理默认模型勾选：
  // - 勾选 → 设为默认（覆盖原 defaultModel）
  // - 取消勾选且原本是默认 → 清空 defaultModel
  // - 原本是默认 + model id 变更 → 同步更新 defaultModel 引用
  const dm = settingsConfigStore.settings.chatModels?.defaultModel
  const wasDefault = dm?.provider === providerKey && dm.model === original.model
  if (form.value.setDefault && !wasDefault) {
    settingsConfigStore.setDefaultModel(providerKey, newModelId)
  } else if (!form.value.setDefault && wasDefault) {
    settingsConfigStore.setDefaultModel(null, null)
  } else if (form.value.setDefault && wasDefault && original.model !== newModelId) {
    settingsConfigStore.setDefaultModel(providerKey, newModelId)
  }

  const ok = await settingsConfigStore.saveSettings()
  if (ok) {
    message.success('模型保存成功')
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
    style="width: 520px; max-width: 90vw; max-height: 85vh; overflow: auto;"
    :bordered="false"
  >
    <template #header>
      <div class="dialog-header">
        <NIcon size="18" class="header-icon">
          <CreateOutline />
        </NIcon>
        <span>编辑模型</span>
        <NTag v-if="target" size="small" :bordered="false">{{ target.providerKey }}</NTag>
      </div>
    </template>

    <NForm v-if="target" label-placement="top" class="edit-model-form">
      <NFormItem label="模型 ID" required>
        <NInput
          v-model:value="form.model"
          placeholder="如 gpt-4o / qwen2.5:7b / agnes-2.0-flash"
        />
      </NFormItem>
      <NFormItem label="模型别名">
        <NInput
          v-model:value="form.displayName"
          placeholder="留空则使用模型 ID"
        />
      </NFormItem>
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
          placeholder='OpenAI 兼容 provider 扩展参数（JSON），如 {"chat_template_kwargs":{"enable_thinking":true}}，留空清除'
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

.edit-model-form {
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
</style>
