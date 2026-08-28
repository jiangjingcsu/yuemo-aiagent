<!--
  编辑 Provider 弹窗：在 Models tab 中点击「编辑 Provider」时弹出。

  交互流程：
    1. props.target 由父组件传入（ProviderGroup | null）
    2. 弹窗打开时根据 target 回填表单
    3. 用户编辑 baseUrl / apiKey / apiFormat
    4. 点击确定 → 调 settingsConfigStore.updateProvider → saveSettings → emit 'saved'
    5. 关闭弹窗 + reset 表单

  ponytail:
    - apiFormat 当前允许切换 openai/ollama（anthropic 后端预留 case，前端 UI 暂不暴露）
    - 不允许修改 providerKey（key 变更涉及级联更新 defaultModel 引用，本次不做）
    - 不允许在此弹窗修改 models 列表（编辑/删除模型由单独入口）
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
  useMessage
} from 'naive-ui'
import { CreateOutline, CheckmarkCircleOutline, CloseCircleOutline } from '@vicons/ionicons5'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'

/** 父组件传入的 ProviderGroup（与 SettingsView 内部结构一致） */
interface ProviderGroup {
  key: string
  baseUrl: string
  apiKey: string | null
  apiFormat: string
  models: { model: string; displayName: string; temperature: number | null }[]
}

const props = defineProps<{
  show: boolean
  target: ProviderGroup | null
}>()
const emit = defineEmits<{
  (e: 'update:show', value: boolean): void
  (e: 'saved'): void
}>()

const settingsConfigStore = useSettingsConfigStore()
const message = useMessage()

/** apiFormat 下拉选项（与后端 ChatModelRegistry 分发一致；anthropic 为后端预留 case，前端 UI 暂不暴露） */
const apiFormatOptions = [
  { label: 'openai', value: 'openai' },
  { label: 'volcano', value: 'volcano' },
  { label: 'ollama', value: 'ollama' }
]

/** 表单状态 */
const form = ref({
  baseUrl: '',
  apiKey: '',
  apiFormat: 'openai'
})

/** 弹窗显示/隐藏双向绑定 */
const dialogShow = computed({
  get: () => props.show,
  set: (v: boolean) => emit('update:show', v)
})

/** 弹窗打开时回填表单 */
watch(
  () => props.show,
  (show) => {
    if (show && props.target) {
      form.value = {
        baseUrl: props.target.baseUrl ?? '',
        apiKey: props.target.apiKey ?? '',
        apiFormat: props.target.apiFormat ?? 'openai'
      }
    }
  }
)

/** 表单校验：返回错误消息（null 表示通过） */
function validate(): string | null {
  if (!form.value.baseUrl.trim()) return 'baseUrl 不能为空'
  return null
}

/** 提交：调用 store.updateProvider 持久化 */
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

  settingsConfigStore.updateProvider(props.target.key, {
    baseUrl: form.value.baseUrl.trim(),
    apiKey: form.value.apiKey.trim() || null,
    apiFormat: form.value.apiFormat
  })

  const ok = await settingsConfigStore.saveSettings()
  if (ok) {
    message.success('Provider 保存成功')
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
        <span>编辑 Provider</span>
        <NTag v-if="target" size="small" :bordered="false">{{ target.key }}</NTag>
      </div>
    </template>

    <NForm v-if="target" label-placement="top" class="edit-provider-form">
      <NFormItem label="Provider 标识">
        <NInput :value="target.key" disabled />
      </NFormItem>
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
      <NFormItem label="API Key">
        <NInput
          v-model:value="form.apiKey"
          type="password"
          show-password-on="click"
          placeholder="Ollama 可留空"
        />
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

.edit-provider-form {
  display: flex;
  flex-direction: column;
}
</style>
