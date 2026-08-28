<!--
  编辑 ASR Provider 弹窗：在 ASR tab 中点击 provider 卡片的「编辑」按钮时弹出。

  交互流程：
    1. props.target 由父组件传入（{ key, provider } | null）
    2. 弹窗打开时根据 target 回填表单：type + provider 级字段（从 apiKey/baseUrl/extra 读取）
    3. 用户编辑字段（不允许修改 key，避免 defaultModel 引用断裂）
    4. 勾选/取消「设为默认 Provider」
    5. 点击确定 → 在 store 中更新 providers[key] → saveAsr → emit 'saved'
    6. 关闭弹窗 + reset 表单

  ponytail:
    - 不允许修改 key（key 变更涉及级联更新 defaultModel 引用，本次不做）
    - type 切换会清空旧字段值（与 Add 弹窗一致），仅在用户主动切换时触发；
      打开弹窗回填时静默初始化（不触发 watch）
    - 字段渲染委托 TtsFieldRenderer，必填校验同 Add 弹窗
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
  NSelect,
  NTag,
  NIcon,
  NCheckbox,
  useMessage
} from 'naive-ui'
import { CreateOutline, CheckmarkCircleOutline, CloseCircleOutline } from '@vicons/ionicons5'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import {
  ASR_PROVIDER_TYPE_OPTIONS,
  buildAsrProviderFields,
  getAsrProviderSchema,
  readAsrProviderField
} from '@renderer/api/asr-field-schemas'
import type { AsrFieldSchema, AsrProviderTypeSchema } from '@renderer/api/asr-field-schemas'
import type { AsrProviderDefinition } from '@renderer/types/api'
import TtsFieldRenderer from './TtsFieldRenderer.vue'

/** 父组件传入的编辑目标 */
interface EditAsrProviderTarget {
  key: string
  provider: AsrProviderDefinition
}

const props = defineProps<{
  show: boolean
  target: EditAsrProviderTarget | null
}>()
const emit = defineEmits<{
  (e: 'update:show', value: boolean): void
  (e: 'saved'): void
}>()

const settingsConfigStore = useSettingsConfigStore()
const message = useMessage()

/** 表单状态 */
const form = ref({
  type: 'dashscope',
  setDefault: false
})

/** provider 级字段值映射（key → value） */
const providerValues = ref<Record<string, unknown>>({})

/** 标记回填进行中，避免 type 切换 watch 清空字段 */
const restoring = ref(false)

/** 弹窗显示/隐藏双向绑定 */
const dialogShow = computed({
  get: () => props.show,
  set: (v: boolean) => emit('update:show', v)
})

/** 当前 type 对应的 schema */
const schema = computed<AsrProviderTypeSchema | null>(() => getAsrProviderSchema(form.value.type))

/**
 * type 切换时重建 providerValues：
 * - 清空旧字段值
 * - 新 schema 中 select 字段预填默认值
 * - 其他字段保持空
 *
 * ponytail: 回填场景下 restoring=true 时不触发，避免覆盖从 provider 读取的真实值。
 */
function resetProviderValues(newSchema: AsrProviderTypeSchema | null): void {
  if (restoring.value) return
  const next: Record<string, unknown> = {}
  if (newSchema) {
    for (const field of newSchema.providerFields) {
      if (field.type === 'select' && field.defaultValue !== undefined) {
        next[field.key] = field.defaultValue
      } else {
        next[field.key] = ''
      }
    }
  }
  providerValues.value = next
}

watch(
  () => form.value.type,
  (newType) => resetProviderValues(getAsrProviderSchema(newType))
)

/**
 * 弹窗打开时回填表单：
 * - type 从 target.provider.type 复制
 * - provider 级字段从 apiKey/baseUrl/extra 读取
 * - setDefault：根据当前 store.asr.defaultModel.provider 判断
 *
 * ponytail: restoring 标记防止回填时 watch 清空字段。
 */
watch(
  () => props.show,
  (show) => {
    if (show && props.target) {
      restoring.value = true
      const asr = settingsConfigStore.settings.asrModels
      const s = getAsrProviderSchema(props.target.provider.type)
      const next: Record<string, unknown> = {}
      if (s) {
        for (const field of s.providerFields) {
          const v = readAsrProviderField(props.target.provider, field.key)
          // select 字段空值时预填默认值，与 Add 弹窗行为一致
          if (field.type === 'select' && (v === '' || v === undefined || v === null) && field.defaultValue !== undefined) {
            next[field.key] = field.defaultValue
          } else {
            next[field.key] = v ?? ''
          }
        }
      }
      providerValues.value = next
      form.value = {
        type: props.target.provider.type,
        setDefault: asr?.defaultModel?.provider === props.target.key
      }
      // 下一个 microtask 再放开 restoring，确保 watch type 不触发
      Promise.resolve().then(() => { restoring.value = false })
    }
  }
)

/** 表单校验：返回错误消息（null 表示通过） */
function validate(): string | null {
  if (!form.value.type) return '请选择类型'
  const s = schema.value
  if (s) {
    for (const field of s.providerFields) {
      if (field.required) {
        const v = providerValues.value[field.key]
        if (v === undefined || v === null || v === '') {
          return `请填写「${field.label}」`
        }
      }
    }
  }
  return null
}

/** 提交：更新 providers[key] → 可选更新 defaultModel → saveAsr */
async function handleSubmit(): Promise<void> {
  if (!props.target) {
    message.error('目标 Provider 丢失，请重新打开')
    return
  }

  const err = validate()
  if (err) {
    message.warning(err)
    return
  }

  const asr = settingsConfigStore.settings.asrModels
  if (!asr) {
    message.error('ASR 配置未加载')
    return
  }

  const key = props.target.key
  const s = schema.value!
  const built = buildAsrProviderFields(s, providerValues.value)

  // 保留原有 models（编辑 provider 不修改 model 列表，model 由 Add/Edit Model 弹窗管理）
  const newProvider: AsrProviderDefinition = {
    type: form.value.type,
    apiKey: built.apiKey,
    baseUrl: built.baseUrl,
    extra: Object.keys(built.extra).length > 0 ? built.extra : null,
    models: { ...props.target.provider.models }
  }

  asr.providers = { ...asr.providers, [key]: newProvider }

  // 处理默认 Provider 勾选：
  // - 勾选 → 设为默认 provider 维度（model 维度不变，若原本无 defaultModel 则 model 留空）
  // - 取消勾选且原本是默认 → 清空 defaultModel
  const wasDefault = asr.defaultModel?.provider === key
  if (form.value.setDefault && !wasDefault) {
    asr.defaultModel = { provider: key, model: asr.defaultModel?.model ?? '' }
  } else if (!form.value.setDefault && wasDefault) {
    asr.defaultModel = null
  }

  const ok = await settingsConfigStore.saveAsr()
  if (ok) {
    message.success('ASR Provider 保存成功')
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
  providerValues.value = { ...providerValues.value, [field.key]: value }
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
        <span>编辑 ASR Provider</span>
        <NTag v-if="target" size="small" :bordered="false">{{ target.key }}</NTag>
      </div>
    </template>

    <NForm v-if="target" label-placement="top" class="edit-asr-form">
      <NFormItem label="Provider 标识">
        <NInput :value="target.key" disabled />
      </NFormItem>
      <NFormItem label="类型" required>
        <NSelect
          v-model:value="form.type"
          :options="ASR_PROVIDER_TYPE_OPTIONS"
        />
      </NFormItem>

      <!-- 根据 schema 动态渲染 provider 级字段 -->
      <template v-for="field in schema?.providerFields ?? []" :key="field.key">
        <TtsFieldRenderer
          :field="field"
          :value="providerValues[field.key] ?? ''"
          @update:value="(v) => handleFieldUpdate(field, v)"
        />
        <!-- 获取 API Key 链接：apiKey 字段下方展示，跳转该 provider 控制台（与设置页「查看额度」同一链接） -->
        <div v-if="field.key === 'apiKey' && schema?.quotaUrl" class="api-key-hint">
          <a :href="schema.quotaUrl" target="_blank" rel="noopener noreferrer">获取 API Key →</a>
        </div>
      </template>

      <NFormItem label="设为默认">
        <NCheckbox v-model:checked="form.setDefault">
          设为默认 ASR Provider（模型维度请在模型列表中指定）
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

.edit-asr-form {
  display: flex;
  flex-direction: column;
}

/* apiKey 字段下方「获取 API Key」链接 */
.api-key-hint {
  display: flex;
  justify-content: flex-end;
  margin: -4px 0 12px;
}

.api-key-hint a {
  color: var(--color-primary);
  font-size: 13px;
  text-decoration: none;
}

.api-key-hint a:hover {
  text-decoration: underline;
}
</style>