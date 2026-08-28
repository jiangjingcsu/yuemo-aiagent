<!--
  添加 Embedding Provider 弹窗：在 Settings → Embedding tab 点击「添加 Provider」时弹出。

  交互流程：
    1. 输入 Provider 标识（key，如 dashscope / volcengine / ollama 本地名）
    2. 选择类型（openai / ollama）
    3. 根据 schema 动态渲染 provider 级别字段（apiKey/baseUrl/timeoutSeconds）
    4. 点击确定 → 构造 EmbeddingProviderDefinition → saveEmbedding → emit 'saved'
    5. 关闭弹窗 + reset 表单

  ponytail:
    - 字段渲染委托 TtsFieldRenderer（按 schema.type 选择 NInput/NInputNumber/NSelect）
    - 必填校验：遍历 schema.providerFields.required 字段，空串/null 报错
    - 字段存储：apiKey/baseUrl/timeoutSeconds 写顶层，其他字段（未来扩展）写 extra
    - 新增 provider 不自动设默认（defaultModel 留待添加首个模型或点「设为默认」时确定，
      避免空 model 触发后端 reloadAndProbe 探活告警）；保存后用户可在 model 列表里设为默认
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
  NIcon,
  useMessage
} from 'naive-ui'
import { AddOutline, CheckmarkCircleOutline, CloseCircleOutline } from '@vicons/ionicons5'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import {
  EMBEDDING_PROVIDER_TYPE_OPTIONS,
  buildEmbeddingProviderFields,
  getEmbeddingProviderSchema
} from '@renderer/api/embedding-field-schemas'
import type { EmbeddingFieldSchema, EmbeddingProviderTypeSchema } from '@renderer/api/embedding-field-schemas'
import type { EmbeddingProviderDefinition } from '@renderer/types/api'
import TtsFieldRenderer from './TtsFieldRenderer.vue'

const props = defineProps<{ show: boolean }>()
const emit = defineEmits<{
  (e: 'update:show', value: boolean): void
  (e: 'saved'): void
}>()

const settingsConfigStore = useSettingsConfigStore()
const message = useMessage()

/** 表单状态 */
const form = ref({
  key: '',
  type: 'openai'
})

/** provider 级字段值映射（key → value），随 type 切换重建 */
const providerValues = ref<Record<string, unknown>>({})

/** 弹窗显示/隐藏双向绑定 */
const dialogShow = computed({
  get: () => props.show,
  set: (v: boolean) => emit('update:show', v)
})

/** 当前 type 对应的 schema */
const schema = computed<EmbeddingProviderTypeSchema | null>(() => getEmbeddingProviderSchema(form.value.type))

/**
 * type 切换时重建 providerValues：
 * - 清空旧字段值
 * - 新 schema 中 select 字段预填默认值（避免空值显示空白）
 * - 其他字段保持空（用户主动填写，默认值作为说明显示在 label）
 */
function resetProviderValues(newSchema: EmbeddingProviderTypeSchema | null): void {
  const next: Record<string, unknown> = {}
  if (newSchema) {
    for (const field of newSchema.providerFields) {
      // select 字段预填默认值，便于用户直接确定；其他字段留空（默认值作为 label 说明）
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
  (newType) => resetProviderValues(getEmbeddingProviderSchema(newType))
)

/** 重置表单到初始状态（每次打开时调用） */
function resetForm(): void {
  form.value = { key: '', type: 'openai' }
  resetProviderValues(getEmbeddingProviderSchema('openai'))
}

// 弹窗打开时初始化表单
watch(
  () => props.show,
  (show) => {
    if (show) resetForm()
  }
)

/**
 * 生成不冲突的 provider key（同名时追加数字后缀）。
 */
function uniqueEmbeddingProviderKey(base: string): string {
  const embedding = settingsConfigStore.settings.embeddingModels
  if (!embedding) return base
  if (!embedding.providers[base]) return base
  let i = 2
  while (embedding.providers[`${base}-${i}`]) i++
  return `${base}-${i}`
}

/** 表单校验：返回错误消息（null 表示通过） */
function validate(): string | null {
  if (!form.value.key.trim()) return '请输入 Provider 标识'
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

/** 提交：构造 provider 数据并保存 */
async function handleSubmit(): Promise<void> {
  const err = validate()
  if (err) {
    message.warning(err)
    return
  }

  const embedding = settingsConfigStore.settings.embeddingModels
  if (!embedding) {
    message.error('Embedding 配置未加载')
    return
  }

  const key = uniqueEmbeddingProviderKey(form.value.key.trim())
  const s = schema.value!
  const built = buildEmbeddingProviderFields(s, providerValues.value)

  // 新增 provider 不强制添加 model，但 EmbeddingProviderDefinition.models 必须为 Record（空对象允许）
  const provider: EmbeddingProviderDefinition = {
    type: form.value.type,
    apiKey: built.apiKey,
    baseUrl: built.baseUrl,
    timeoutSeconds: built.timeoutSeconds,
    extra: Object.keys(built.extra).length > 0 ? built.extra : null,
    models: {}
  }

  embedding.providers = { ...embedding.providers, [key]: provider }

  const ok = await settingsConfigStore.saveEmbedding()
  if (ok) {
    message.success('Embedding Provider 添加成功，请继续添加模型')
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

/** 字段值更新回调（子组件 emit 'update:value' 时触发） */
function handleFieldUpdate(field: EmbeddingFieldSchema, value: unknown): void {
  providerValues.value = { ...providerValues.value, [field.key]: value }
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
        <span>添加 Embedding Provider</span>
      </div>
    </template>

    <NForm label-placement="top" class="add-embedding-form">
      <div class="form-row">
        <NFormItem label="Provider 标识" required>
          <NInput
            v-model:value="form.key"
            placeholder="如 dashscope / volcengine / ollama 本地名"
          />
        </NFormItem>
        <NFormItem label="类型" required>
          <NSelect
            v-model:value="form.type"
            :options="EMBEDDING_PROVIDER_TYPE_OPTIONS"
          />
        </NFormItem>
      </div>

      <!-- 根据 schema 动态渲染 provider 级字段（apiKey/baseUrl/timeoutSeconds 等） -->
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

.add-embedding-form {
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
