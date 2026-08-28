<!--
  添加 Chat Provider 弹窗：在 Settings → Models tab 点击「添加 Provider」时弹出。

  交互流程：
    1. 输入 Provider 标识（key）
    2. 选择 API 格式（openai / volcano / ollama）
    3. 输入 baseUrl、apiKey
    4. 点击确定 → 调 settingsConfigStore.addProvider → saveSettings → emit 'saved'
    5. 关闭弹窗 + reset 表单
    6. 模型留待在各 Provider 卡片头「添加模型」弹窗继续添加

  ponytail:
    - 字段与 AddModelDialog 的「新建 Provider」分支保持一致（openai/volcano/ollama）
    - 新建 Provider 由 store 内部 uniqueProviderKey 自动避免 key 冲突
    - 表单校验通过 required + 简单 if 判断，避免引入重型校验库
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

const props = defineProps<{ show: boolean }>()
const emit = defineEmits<{
  (e: 'update:show', value: boolean): void
  (e: 'saved'): void
}>()

const settingsConfigStore = useSettingsConfigStore()
const message = useMessage()

/** apiFormat 下拉选项（与 AddModelDialog/EditProviderDialog 保持一致） */
const apiFormatOptions = [
  { label: 'openai', value: 'openai' },
  { label: 'volcano', value: 'volcano' },
  { label: 'ollama', value: 'ollama' }
]

const form = ref({
  key: '',
  apiFormat: 'openai',
  baseUrl: '',
  apiKey: ''
})

/** 弹窗显示/隐藏双向绑定 */
const dialogShow = computed({
  get: () => props.show,
  set: (v: boolean) => emit('update:show', v)
})

/** 重置表单到初始状态（每次打开时调用） */
function resetForm(): void {
  form.value = { key: '', apiFormat: 'openai', baseUrl: '', apiKey: '' }
}

// 弹窗打开时初始化表单
watch(
  () => props.show,
  (show) => {
    if (show) resetForm()
  }
)

/** 表单校验：返回错误消息（null 表示通过） */
function validate(): string | null {
  if (!form.value.key.trim()) return '请输入 Provider 标识'
  if (!form.value.baseUrl.trim()) return '请输入 baseUrl'
  return null
}

/** 提交：构造 provider 数据并保存 */
async function handleSubmit(): Promise<void> {
  const err = validate()
  if (err) {
    message.warning(err)
    return
  }

  settingsConfigStore.addProvider(form.value.key.trim(), {
    baseUrl: form.value.baseUrl.trim(),
    apiKey: form.value.apiKey.trim() || undefined,
    apiFormat: form.value.apiFormat
  })

  const ok = await settingsConfigStore.saveSettings()
  if (ok) {
    message.success('Provider 添加成功，请在各 Provider 卡片头继续添加模型')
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
        <span>添加 Provider</span>
      </div>
    </template>

    <NForm label-placement="top" class="add-provider-form">
      <NFormItem label="Provider 标识" required>
        <NInput
          v-model:value="form.key"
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

.add-provider-form {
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