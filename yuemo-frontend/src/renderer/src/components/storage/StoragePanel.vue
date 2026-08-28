<!--
  对象存储配置面板：在 Settings → Storage tab 中展示。

  交互流程：
    1. onMounted 拉取 GET /api/config/storage 加载完整配置
    2. provider 列表在下方展示，选中 provider 的字段在表单中编辑（type/endpoint/accessKey/secretKey/buckets/publicBaseUrl/timeoutMs/maxBytes）
    3. 点击保存 → PATCH { providers: {...} } 整体提交
    4. 添加 provider：输入 key → 本地新建空定义 → 编辑字段 → 保存
    5. 删除 provider：确认后 PATCH
    6. 无"启用中"概念——启用的 provider 由各模型通过 delivery.provider 指定（与 chatModels 的 provider 一致）

  ponytail:
    - 对象存储 provider 结构扁平（无嵌套 models），用内联表单编辑而非独立弹窗，避免多增 2 个 dialog 文件
    - secretKey 用 password 类型输入框，避免明文泄露
-->
<script setup lang="ts">
import { ref, computed, watch, onMounted } from 'vue'
import {
  NForm,
  NFormItem,
  NInput,
  NInputNumber,
  NButton,
  NSpace,
  NTag,
  NIcon,
  NSelect,
  NEmpty,
  useMessage,
  useDialog
} from 'naive-ui'
import { AddOutline, SaveOutline, TrashOutline, CloudUploadOutline } from '@vicons/ionicons5'
import { useStorageStore } from '@renderer/stores/storage'
import type { StorageProviderDefinition } from '@renderer/types/api'

const storageStore = useStorageStore()
const message = useMessage()
const dialog = useDialog()

/** provider 类型下拉选项（与后端 StorageProviderFactory 的 case 对齐） */
const PROVIDER_TYPE_OPTIONS = [
  { label: 'minio', value: 'minio' },
  { label: 'oss（阿里云 OSS）', value: 'oss' }
]

/** 新建 provider key 输入值 */
const newProviderKey = ref('')
/** 是否展示新建 provider 表单 */
const showAddForm = ref(false)

/**
 * 当前正在编辑的 provider key。
 * 初始值为第一个 provider；切换编辑目标下拉时同步。
 */
const editingKey = ref<string>('')

/** 编辑表单本地草稿（与 store.config 解耦，保存时才提交） */
const form = ref<StorageProviderDefinition>(emptyProviderDef())

/** 创建空 provider 定义（前端编辑初始值） */
function emptyProviderDef(): StorageProviderDefinition {
  return {
    type: 'minio',
    endpoint: '',
    accessKey: '',
    secretKey: '',
    buckets: { image: '', audio: '' },
    publicBaseUrl: '',
    timeoutMs: 30000,
    maxBytes: 10 * 1024 * 1024
  }
}

/** provider 下拉选项（从 providerList 派生） */
const providerOptions = computed(() =>
  storageStore.providerList.map((item) => ({
    label: item.key,
    value: item.key
  }))
)

/**
 * 深拷贝纯数据对象（provider 定义仅含字符串/数字/嵌套对象，无函数/Date，JSON 安全）。
 *
 * ponytail: 不用 structuredClone —— store 中的 def 是 Pinia 响应式 Proxy，
 * structuredClone 无法克隆 Proxy 会抛 DataCloneError 导致 watch 中断、panel 不渲染。
 */
function deepClone<T>(value: T): T {
  return JSON.parse(JSON.stringify(value))
}

/**
 * 切换编辑目标 provider：把 store 中的 provider 定义复制到本地草稿。
 * 不存在的 key（新建中）保持空草稿。
 */
function selectProvider(key: string): void {
  editingKey.value = key
  const def = storageStore.config.providers[key]
  form.value = def ? deepClone(def) : emptyProviderDef()
}

/** 表单校验：返回错误消息（null 表示通过） */
function validate(): string | null {
  if (!editingKey.value.trim()) return 'Provider 标识不能为空'
  if (!form.value.endpoint.trim()) return '端点地址不能为空'
  if (!form.value.accessKey.trim()) return 'Access Key 不能为空'
  if (!form.value.buckets.image.trim()) return '图片 bucket 不能为空'
  if (!form.value.buckets.audio.trim()) return '音频 bucket 不能为空'
  return null
}

/** 保存当前编辑的 provider（PATCH { providers: {...} }） */
async function handleSave(): Promise<void> {
  const err = validate()
  if (err) {
    message.warning(err)
    return
  }
  const key = editingKey.value.trim()
  const ok = await storageStore.saveProvider(key, deepClone(form.value))
  if (ok) {
    message.success(`已保存 provider：${key}`)
    showAddForm.value = false
    newProviderKey.value = ''
    // 保存后保持编辑目标为该 key（store 已合并返回值，selectProvider 刷新草稿）
    selectProvider(key)
  } else {
    message.error(storageStore.error ?? '保存失败')
  }
}

/** 删除当前编辑的 provider */
function handleDelete(): void {
  const key = editingKey.value
  if (!key) return
  dialog.warning({
    title: '删除 Provider',
    content: `确定删除对象存储 provider「${key}」？此操作不可撤销。`,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      const ok = await storageStore.removeProvider(key)
      if (ok) {
        message.success(`已删除 provider：${key}`)
        // 切换到剩余的第一个 provider（无则空草稿）
        const remaining = storageStore.providerList
        if (remaining.length > 0) {
          selectProvider(remaining[0]!.key)
        } else {
          editingKey.value = ''
          form.value = emptyProviderDef()
        }
      } else {
        message.error(storageStore.error ?? '删除失败')
      }
    }
  })
}

/** 展开新建 provider 表单 */
function handleShowAdd(): void {
  showAddForm.value = true
  newProviderKey.value = ''
}

/** 确认新建：校验 key 不冲突后切到编辑态 */
function handleConfirmNew(): void {
  const key = newProviderKey.value.trim()
  if (!key) {
    message.warning('请输入 Provider 标识')
    return
  }
  if (storageStore.config.providers[key]) {
    message.warning(`Provider「${key}」已存在`)
    return
  }
  // 本地新建空草稿，编辑目标切到新 key（尚未持久化，保存时才提交）
  editingKey.value = key
  form.value = emptyProviderDef()
  showAddForm.value = false
  message.info(`已创建 provider「${key}」草稿，编辑字段后点击保存`)
}

onMounted(() => {
  void storageStore.fetchConfig().then((ok) => {
    if (ok && storageStore.providerList.length > 0) {
      selectProvider(storageStore.providerList[0]!.key)
    }
  })
})

// store 加载完成后若 editingKey 为空，自动选中第一个 provider
watch(
  () => storageStore.loaded,
  (loaded) => {
    if (loaded && !editingKey.value) {
      const key = storageStore.providerList[0]?.key
      if (key) selectProvider(key)
    }
  }
)
</script>

<template>
  <div class="storage-panel">
    <!-- 加载中 / 错误提示 -->
    <NEmpty v-if="storageStore.loading && !storageStore.loaded" description="正在加载对象存储配置..." />

    <div v-else class="storage-section">
      <!-- 顶部：provider 选择 + 添加按钮 -->
      <div class="section-header">
        <h2 class="section-title">
          Providers
          <span class="section-count">{{ storageStore.providerList.length }}</span>
        </h2>
        <NSpace :size="8">
          <NButton size="small" :loading="storageStore.loading" @click="storageStore.fetchConfig(true)">
            <template #icon><NIcon><CloudUploadOutline /></NIcon></template>
            刷新
          </NButton>
          <NButton size="small" type="primary" @click="handleShowAdd">
            <template #icon><NIcon><AddOutline /></NIcon></template>
            添加 Provider
          </NButton>
        </NSpace>
      </div>

      <!-- 新建 provider 输入区 -->
      <div v-if="showAddForm" class="add-provider-form">
        <NInput
          v-model:value="newProviderKey"
          placeholder="输入 Provider 标识（如 minio）"
          style="width: 240px"
          @keydown.enter="handleConfirmNew"
        />
        <NButton size="small" type="primary" @click="handleConfirmNew">确定</NButton>
        <NButton size="small" @click="showAddForm = false">取消</NButton>
      </div>

      <NEmpty
        v-if="!storageStore.loading && storageStore.providerList.length === 0 && !editingKey"
        description="暂无对象存储 provider，点击「添加 Provider」开始配置"
      />

      <!-- provider 编辑目标下拉 -->
      <NForm v-if="editingKey || storageStore.providerList.length > 0" label-placement="left" :label-width="140">
        <!-- 编辑目标 provider 下拉（允许编辑任意 provider） -->
        <NFormItem label="编辑目标">
          <NSelect
            :value="editingKey"
            :options="providerOptions"
            placeholder="选择要编辑的 Provider"
            style="width: 280px"
            @update:value="selectProvider"
          />
        </NFormItem>
      </NForm>

      <!-- provider 字段编辑表单 -->
      <NForm v-if="editingKey" label-placement="left" :label-width="140" class="provider-edit-form">
        <NFormItem label="Provider 标识">
          <NTag :bordered="false">{{ editingKey }}</NTag>
        </NFormItem>
        <NFormItem label="类型" required>
          <NSelect
            v-model:value="form.type"
            :options="PROVIDER_TYPE_OPTIONS"
            style="width: 280px"
          />
        </NFormItem>
        <NFormItem label="端点地址" required>
          <NInput
            v-model:value="form.endpoint"
            placeholder="如 http://<minio-endpoint>:9000"
          />
        </NFormItem>
        <NFormItem label="Access Key" required>
          <NInput
            v-model:value="form.accessKey"
            placeholder="访问密钥 ID"
          />
        </NFormItem>
        <NFormItem label="Secret Key" required>
          <NInput
            v-model:value="form.secretKey"
            type="password"
            show-password-on="click"
            placeholder="秘密密钥"
          />
        </NFormItem>
        <div class="form-row">
          <NFormItem label="图片 Bucket" required>
            <NInput
              v-model:value="form.buckets.image"
              placeholder="如 yuemo-mall"
            />
          </NFormItem>
          <NFormItem label="音频 Bucket" required>
            <NInput
              v-model:value="form.buckets.audio"
              placeholder="如 yuemo-audio"
            />
          </NFormItem>
        </div>
        <NFormItem label="公网访问基址">
          <NInput
            v-model:value="form.publicBaseUrl"
            placeholder="如 https://example.com（拼接 object key 生成直链）"
          />
        </NFormItem>
        <NFormItem label=" ">
          <div class="text-secondary text-sm">
            公网基址用于拼接上传文件的直链 URL，LLM 可通过该 URL 拉取图片。留空时使用端点地址。
          </div>
        </NFormItem>
        <div class="form-row">
          <NFormItem label="请求超时">
            <NInputNumber
              v-model:value="form.timeoutMs"
              :min="1000"
              :step="1000"
              style="width: 100%"
            >
              <template #suffix>ms</template>
            </NInputNumber>
          </NFormItem>
          <NFormItem label="单文件上限">
            <NInputNumber
              v-model:value="form.maxBytes"
              :min="1024"
              :step="1024 * 1024"
              style="width: 100%"
            >
              <template #suffix>bytes</template>
            </NInputNumber>
          </NFormItem>
        </div>
        <NFormItem label=" ">
          <NSpace>
            <NButton
              type="primary"
              :loading="storageStore.saving"
              @click="handleSave"
            >
              <template #icon><NIcon><SaveOutline /></NIcon></template>
              保存
            </NButton>
            <NButton
              v-if="storageStore.config.providers[editingKey]"
              type="error"
              ghost
              @click="handleDelete"
            >
              <template #icon><NIcon><TrashOutline /></NIcon></template>
              删除
            </NButton>
          </NSpace>
        </NFormItem>
      </NForm>
    </div>
  </div>
</template>

<style scoped>
.storage-panel {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md, 12px);
}

.storage-section {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md, 12px);
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--spacing-sm, 8px);
}

.section-title {
  font-size: var(--font-size-base, 14px);
  font-weight: 600;
  color: var(--text-primary, #e5e5e5);
  margin: 0;
  display: flex;
  align-items: center;
  gap: var(--spacing-sm, 8px);
}

.section-count {
  font-size: var(--font-size-xs, 12px);
  color: var(--text-tertiary, #737373);
  font-weight: 400;
  background-color: var(--bg-hover, rgba(255, 255, 255, 0.08));
  padding: 2px 8px;
  border-radius: 10px;
}

.add-provider-form {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm, 8px);
}

.provider-edit-form {
  display: flex;
  flex-direction: column;
  border: 1px solid var(--border-color, rgba(255, 255, 255, 0.1));
  border-radius: var(--radius-sm, 6px);
  padding: var(--spacing-md, 12px);
  background-color: var(--bg-elevated, rgba(255, 255, 255, 0.03));
}

.form-row {
  display: flex;
  gap: 12px;
}

.form-row > * {
  flex: 1;
}

.text-secondary {
  color: var(--text-secondary, #a3a3a3);
}

.text-sm {
  font-size: var(--font-size-sm, 12px);
}
</style>
