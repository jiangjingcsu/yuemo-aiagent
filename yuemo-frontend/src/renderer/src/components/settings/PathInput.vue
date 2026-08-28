<!--
  路径输入组件（只读展示 + 系统目录选择对话框）

  职责：
    1. 只读 NInput 展示当前路径（可选中复制，不可键入--杜绝手滑改坏后端路径）
    2. 「浏览」按钮打开 Electron 原生目录选择对话框（preload selectDirectory），
       仅在用户真实选中目录（返回非 null）时 emit 新值；取消不改值
    3. allowClear 时提供「清空」按钮（恢复"未指定"态，如 lark 私聊目录默认空串）
    4. 纯受控组件：不含持久化逻辑，只 emit('update:modelValue')，提交策略由父组件决定

  ponytail: 始终同机部署前提下用本地对话框；将来若支持远端后端或文件选择，
  需换后端目录浏览 API / preload 增加 selectFile（本组件不预留 mode 抽象）。
-->
<script setup lang="ts">
import { computed } from 'vue'
import { NButton, NIcon, NInput } from 'naive-ui'
import { FolderOpenOutline } from '@vicons/ionicons5'

defineProps<{
  /** 当前路径（空串表示未指定） */
  modelValue: string
  /** 空 placeholder */
  placeholder?: string
  /** 是否允许清空（恢复未指定态） */
  allowClear?: boolean
  /** 是否置灰禁用（浏览/清空按钮不可点击） */
  disabled?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: string): void
}>()

/** electronAPI 是否可用（纯浏览器 dev 调试时缺失，浏览按钮置灰） */
const pickerAvailable = computed(() => !!window.electronAPI?.selectDirectory)

/** 「浏览」按钮：打开系统目录选择对话框，取消（返回 null）不改值 */
async function handleBrowse(): Promise<void> {
  if (!window.electronAPI?.selectDirectory) {
    console.error('[PathInput] electronAPI.selectDirectory 不可用')
    return
  }
  try {
    const path = await window.electronAPI.selectDirectory()
    if (path != null) emit('update:modelValue', path)
  } catch (e) {
    console.error('[PathInput] 选择目录失败', e)
  }
}

/** 「清空」按钮：恢复未指定态（仅 allowClear 且当前非空时可见） */
function handleClear(): void {
  emit('update:modelValue', '')
}
</script>

<template>
  <div class="path-input">
    <NInput
      :value="modelValue"
      :placeholder="placeholder ?? '点击右侧「浏览」选择目录'"
      readonly
      class="path-input-field"
    />
    <NButton size="small" :disabled="disabled || !pickerAvailable" @click="handleBrowse">
      <template #icon><NIcon><FolderOpenOutline /></NIcon></template>
      浏览
    </NButton>
    <NButton v-if="allowClear && modelValue" size="small" quaternary :disabled="disabled" @click="handleClear">
      清空
    </NButton>
  </div>
</template>

<style scoped>
.path-input {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 420px;
  max-width: 100%;
}

.path-input-field {
  flex: 1;
  min-width: 0; /* 允许收缩，长路径靠 readonly 输入框内部横向滚动 */
}
</style>
