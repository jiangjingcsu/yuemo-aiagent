<!--
  添加 TTS 模型弹窗：在 TTS tab 的 provider 卡片内点击「添加模型」时弹出。

  交互流程：
    1. props.providerKey 由父组件传入（标识在哪个 provider 下添加模型）
    2. 输入模型 key（如 cozyvoice-v1 / 百度度小美）+ 显示名（displayName）
    3. 根据 provider.type 动态渲染 model 级字段（model/voice/format/sampleRate 或 per/spd/pit/vol/...）
    4. 勾选「设为默认模型」（可选）
    5. 点击确定 → 在 provider.models[key] 追加 → saveTts → emit 'saved'
    6. 关闭弹窗 + reset 表单

  ponytail:
    - 复用 TtsFieldRenderer 渲染 model 级字段
    - 必填校验：遍历 schema.modelFields.required 字段
    - key 自动避免冲突（同 provider 下同名时追加 -2/-3 后缀）
    - 若添加模型时 provider 已是 defaultModel.provider 但 defaultModel.model 为空，
      新增的模型自动回填为默认模型
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  NModal,
  NForm,
  NFormItem,
  NInput,
  NButton,
  NSpace,
  NTag,
  NIcon,
  useMessage
} from 'naive-ui'
import { AddOutline, CheckmarkCircleOutline, CloseCircleOutline } from '@vicons/ionicons5'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import {
  applyLinkedReset,
  buildModelFields,
  getTtsProviderSchema
} from '@renderer/api/tts-field-schemas'
import type { TtsFieldSchema, TtsProviderTypeSchema } from '@renderer/api/tts-field-schemas'
import type { TtsModelDefinition, TtsProviderDefinition } from '@renderer/types/api'
import TtsFieldRenderer from './TtsFieldRenderer.vue'

const props = defineProps<{
  show: boolean
  /** 目标 provider key（标识在哪个 provider 下添加模型） */
  providerKey: string | null
}>()
const emit = defineEmits<{
  (e: 'update:show', value: boolean): void
  (e: 'saved'): void
}>()

const settingsConfigStore = useSettingsConfigStore()
const message = useMessage()

/** 当前 provider 定义（从 store 派生，找不到时为 null） */
const provider = computed<TtsProviderDefinition | null>(() => {
  if (!props.providerKey) return null
  return settingsConfigStore.settings.ttsModels?.providers[props.providerKey] ?? null
})

/** 当前 provider 的 schema */
const schema = computed<TtsProviderTypeSchema | null>(() => {
  return provider.value ? getTtsProviderSchema(provider.value.type) : null
})

/** 表单状态 */
const form = ref({
  key: '',
  displayName: ''
})

/** model 级字段值映射（key → value） */
const modelValues = ref<Record<string, unknown>>({})

/** 弹窗显示/隐藏双向绑定 */
const dialogShow = computed({
  get: () => props.show,
  set: (v: boolean) => emit('update:show', v)
})

/**
 * 初始化 modelValues：
 * - select 字段预填默认值
 * - 其他字段保持空（默认值作为 label 说明）
 */
function initModelValues(s: TtsProviderTypeSchema | null): void {
  const next: Record<string, unknown> = {}
  if (s) {
    for (const field of s.modelFields) {
      if (field.type === 'select' && field.defaultValue !== undefined) {
        next[field.key] = field.defaultValue
      } else {
        next[field.key] = ''
      }
    }
  }
  modelValues.value = next
}

/** 重置表单到初始状态（每次打开时调用） */
function resetForm(): void {
  form.value = { key: '', displayName: '' }
  initModelValues(schema.value)
}

// 弹窗打开时初始化表单
watch(
  () => props.show,
  (show) => {
    if (show) resetForm()
  }
)

/**
 * 生成不冲突的 model key（同 provider 下同名时追加数字后缀）。
 */
function uniqueModelKey(base: string): string {
  if (!provider.value) return base
  if (!provider.value.models[base]) return base
  let i = 2
  while (provider.value.models[`${base}-${i}`]) i++
  return `${base}-${i}`
}

/** 表单校验：返回错误消息（null 表示通过） */
function validate(): string | null {
  if (!props.providerKey) return '目标 Provider 丢失'
  if (!form.value.key.trim()) return '请输入模型标识'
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

/** 提交：构造 model 数据并保存 */
async function handleSubmit(): Promise<void> {
  const err = validate()
  if (err) {
    message.warning(err)
    return
  }

  const tts = settingsConfigStore.settings.ttsModels
  if (!tts || !provider.value) {
    message.error('TTS 配置未加载')
    return
  }

  const modelKey = uniqueModelKey(form.value.key.trim())
  const s = schema.value!
  const params = buildModelFields(s, modelValues.value)

  const model: TtsModelDefinition = {
    // 显示名可留空：未填写时使用模型标识作为展示名（与 chat 模型添加弹窗一致）
    displayName: form.value.displayName.trim() || modelKey,
    params
  }

  // 更新 provider.models（保留原 models + 新增）
  const newModels = { ...provider.value.models, [modelKey]: model }
  tts.providers = {
    ...tts.providers,
    [props.providerKey!]: { ...provider.value, models: newModels }
  }

  // 若当前是全局唯一模型，自动设为默认
  // 若 provider 已是 defaultModel.provider 但 model 为空（首次添加 model 时回填），也自动设为默认
  const totalModels = Object.values(tts.providers).reduce((sum, p) => sum + Object.keys(p.models ?? {}).length, 0)
  if (totalModels === 1) {
    tts.defaultModel = { provider: props.providerKey!, model: modelKey }
  } else if (tts.defaultModel?.provider === props.providerKey && !tts.defaultModel.model) {
    tts.defaultModel = { provider: props.providerKey!, model: modelKey }
  }

  const ok = await settingsConfigStore.saveTts()
  if (ok) {
    message.success('TTS 模型添加成功')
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

/** 字段值更新回调：联动源变化时重置依赖字段（如 model 变化重置 voice） */
function handleFieldUpdate(field: TtsFieldSchema, value: unknown): void {
  const s = schema.value
  modelValues.value = s ? applyLinkedReset(s.modelFields, modelValues.value, field.key, value) : { ...modelValues.value, [field.key]: value }
}

/** 取字段的联动源值（若字段 dependsOn 某字段，返回该字段当前值，供音色联动展示） */
function linkedValueOf(field: TtsFieldSchema): unknown {
  if (!field.dependsOn) return undefined
  return modelValues.value[field.dependsOn] ?? ''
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
        <span>添加 TTS 模型</span>
        <NTag v-if="providerKey" size="small" :bordered="false">{{ providerKey }}</NTag>
      </div>
    </template>

    <NForm v-if="provider" label-placement="top" class="add-tts-model-form">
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

      <div class="form-row">
        <NFormItem label="模型标识" required>
          <NInput
            v-model:value="form.key"
            placeholder="模型在配置中的唯一标识 key，如 cosyvoice-v1"
          />
        </NFormItem>
        <NFormItem label="显示名">
          <NInput
            v-model:value="form.displayName"
            placeholder="留空则使用模型标识，如「龙安欢（女声）」"
          />
        </NFormItem>
      </div>

      <!-- 根据 schema 动态渲染 model 级字段 -->
      <TtsFieldRenderer
        v-for="field in schema?.modelFields ?? []"
        :key="field.key"
        :field="field"
        :value="modelValues[field.key] ?? ''"
        :linked-value="linkedValueOf(field)"
        @update:value="(v) => handleFieldUpdate(field, v)"
      />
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

.add-tts-model-form {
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
