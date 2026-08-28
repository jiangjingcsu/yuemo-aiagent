<!--
  编辑 ASR 模型弹窗：在 ASR tab 的 provider 卡片内点击模型的「编辑」按钮时弹出。

  交互流程：
    1. props.target 由父组件传入（{ providerKey, modelKey, model } | null）
    2. 弹窗打开时回填表单：displayName + model 级字段（从 model.params 读取）
    3. 用户编辑字段（不允许修改 modelKey，避免 defaultModel 引用断裂）
    4. 勾选/取消「设为默认模型」
    5. 点击确定 → 更新 provider.models[modelKey] → saveAsr → emit 'saved'
    6. 关闭弹窗 + reset 表单

  ponytail:
    - 不允许修改 modelKey（避免 defaultModel 引用断裂）
    - 字段渲染委托 TtsFieldRenderer，必填校验同 Add Model 弹窗
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  NModal,
  NForm,
  NFormItem,
  NInput,
  NSelect,
  NButton,
  NSpace,
  NTag,
  NIcon,
  NCheckbox,
  useMessage
} from 'naive-ui'
import { CreateOutline, CheckmarkCircleOutline, CloseCircleOutline } from '@vicons/ionicons5'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import { DELIVERY_OPTIONS } from '@renderer/types/session'
import {
  buildAsrModelFields,
  getAsrProviderSchema,
  readAsrModelField
} from '@renderer/api/asr-field-schemas'
import type { AsrFieldSchema, AsrProviderTypeSchema } from '@renderer/api/asr-field-schemas'
import type { TtsModelDefinition, AsrProviderDefinition } from '@renderer/types/api'
import TtsFieldRenderer from './TtsFieldRenderer.vue'

/** 父组件传入的编辑目标 */
interface EditAsrModelTarget {
  providerKey: string
  modelKey: string
  model: TtsModelDefinition
}

const props = defineProps<{
  show: boolean
  target: EditAsrModelTarget | null
}>()
const emit = defineEmits<{
  (e: 'update:show', value: boolean): void
  (e: 'saved'): void
}>()

const settingsConfigStore = useSettingsConfigStore()
const message = useMessage()

/** 当前 provider 定义 */
const provider = computed<AsrProviderDefinition | null>(() => {
  if (!props.target) return null
  return settingsConfigStore.settings.asrModels?.providers[props.target.providerKey] ?? null
})

/** 当前 provider 的 schema */
const schema = computed<AsrProviderTypeSchema | null>(() => {
  return provider.value ? getAsrProviderSchema(provider.value.type) : null
})

/** 表单状态 */
const form = ref({
  displayName: '',
  delivery: 'base64' as 'url' | 'base64',
  setDefault: false
})

/** model 级字段值映射 */
const modelValues = ref<Record<string, unknown>>({})

/** 弹窗显示/隐藏双向绑定 */
const dialogShow = computed({
  get: () => props.show,
  set: (v: boolean) => emit('update:show', v)
})

/**
 * 弹窗打开时回填表单：
 * - displayName 从 target.model.displayName 复制
 * - model 级字段从 target.model.params 读取（select 字段空值时预填默认值）
 * - setDefault：根据当前 store.asr.defaultModel 判断（provider + model 都匹配）
 */
watch(
  () => props.show,
  (show) => {
    if (show && props.target) {
      const asr = settingsConfigStore.settings.asrModels
      const s = getAsrProviderSchema(provider.value?.type ?? '')
      const next: Record<string, unknown> = {}
      if (s) {
        for (const field of s.modelFields) {
          const v = readAsrModelField(props.target.model, field.key)
          if (field.type === 'select' && (v === '' || v === undefined || v === null) && field.defaultValue !== undefined) {
            next[field.key] = field.defaultValue
          } else {
            next[field.key] = v ?? ''
          }
        }
      }
      modelValues.value = next
      form.value = {
        displayName: props.target.model.displayName,
        delivery: (props.target.model.delivery as 'url' | 'base64') || 'base64',
        setDefault: asr?.defaultModel?.provider === props.target.providerKey
          && asr?.defaultModel?.model === props.target.modelKey
      }
    }
  }
)

/** 表单校验：返回错误消息（null 表示通过） */
function validate(): string | null {
  if (!props.target) return '目标模型丢失，请重新打开'
  if (!form.value.displayName.trim()) return '请输入模型显示名'
  const s = schema.value
  if (s) {
    for (const field of s.modelFields) {
      if (field.required) {
        const v = modelValues.value[field.key]
        if (v === undefined || v === null || v === '') {
          return `请填写「${field.label}」`
        }
      }
    }
  }
  return null
}

/** 提交：更新 provider.models[modelKey] → 可选更新 defaultModel → saveAsr */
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

  const asr = settingsConfigStore.settings.asrModels
  if (!asr || !provider.value) {
    message.error('ASR 配置未加载')
    return
  }

  const { providerKey, modelKey } = props.target
  const s = schema.value!
  const params = buildAsrModelFields(s, modelValues.value)

  const newModel: TtsModelDefinition = {
    displayName: form.value.displayName.trim(),
    params,
    delivery: form.value.delivery
  }

  // 更新 provider.models[modelKey]（保留其他 model 不变）
  const newModels = { ...provider.value.models, [modelKey]: newModel }
  asr.providers = {
    ...asr.providers,
    [providerKey]: { ...provider.value, models: newModels }
  }

  // 处理默认模型勾选
  const wasDefault = asr.defaultModel?.provider === providerKey && asr.defaultModel?.model === modelKey
  if (form.value.setDefault && !wasDefault) {
    asr.defaultModel = { provider: providerKey, model: modelKey }
  } else if (!form.value.setDefault && wasDefault) {
    asr.defaultModel = null
  }

  const ok = await settingsConfigStore.saveAsr()
  if (ok) {
    message.success('ASR 模型保存成功')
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

/** 字段值更新回调 */
function handleFieldUpdate(field: AsrFieldSchema, value: unknown): void {
  modelValues.value = { ...modelValues.value, [field.key]: value }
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
        <span>编辑 ASR 模型</span>
        <NTag v-if="target" size="small" :bordered="false">{{ target.providerKey }} / {{ target.modelKey }}</NTag>
      </div>
    </template>

    <NForm v-if="target" label-placement="top" class="edit-asr-model-form">
      <!-- API 参考文档链接 -->
      <a
        v-if="schema?.docUrl"
        :href="schema.docUrl"
        target="_blank"
        rel="noopener noreferrer"
        class="doc-link"
      >
        API 参考文档（{{ schema.label }}）
      </a>

      <NFormItem label="模型标识">
        <NInput :value="target.modelKey" disabled />
      </NFormItem>
      <NFormItem label="显示名" required>
        <NInput
          v-model:value="form.displayName"
          placeholder="如「ASR 模型名称」"
        />
      </NFormItem>

      <!-- 音频投递方式：base64 不经对象存储直接编码，url 走对象存储上传 -->
      <NFormItem label="音频投递方式">
        <NSelect
          v-model:value="form.delivery"
          :options="DELIVERY_OPTIONS"
          placeholder="选择音频投递方式"
        />
      </NFormItem>

      <!-- 根据 schema 动态渲染 model 级字段 -->
      <TtsFieldRenderer
        v-for="field in schema?.modelFields ?? []"
        :key="field.key"
        :field="field"
        :value="modelValues[field.key] ?? ''"
        @update:value="(v) => handleFieldUpdate(field, v)"
      />

      <NFormItem label="设为默认">
        <NCheckbox v-model:checked="form.setDefault">
          设为默认 ASR 模型（覆盖当前 defaultModel）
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

.edit-asr-model-form {
  display: flex;
  flex-direction: column;
}
</style>