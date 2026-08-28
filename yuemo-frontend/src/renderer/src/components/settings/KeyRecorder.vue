<!--
  快捷键录制组件（统一复用）：进入录制态后监听按键组合，
  即时显示规范化键串；冲突红字提示占用者并禁用保存；Escape 取消录制、Backspace 清空。
-->
<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { NButton, NModal } from 'naive-ui'
import { keycapLabels, normalizeKeyEvent } from '@renderer/shortcuts/normalizer'
import { findConflict, setOverride } from '@renderer/shortcuts/registry'
import { setRecordingActive } from '@renderer/shortcuts/dispatcher'
import type { EffectiveShortcut } from '@renderer/shortcuts/types'

const props = defineProps<{
  /** 待修改的命令（含生效键串） */
  item: EffectiveShortcut
}>()

const emit = defineEmits<{
  /** 录制保存成功后通知父组件关闭弹层 */
  (e: 'saved'): void
  /** 取消录制 */
  (e: 'cancel'): void
}>()

/** 录制中的键串（null=尚未录入合法组合） */
const recordedKeys = ref<string | null>(null)
/** 冲突的占用者命令名（空串=无冲突） */
const conflictTitle = ref('')

/** 键帽展示（未录入时显示提示文案） */
const keycaps = computed(() =>
  recordedKeys.value ? keycapLabels(recordedKeys.value) : []
)

/** 保存按钮可用：已录入合法组合且无冲突 */
const canSave = computed(() => recordedKeys.value !== null && conflictTitle.value === '')

/**
 * 录制态 keydown。
 * 真实抑制机制：挂载时已 setRecordingActive(true) 让集中分发器整体跳过（分发器先注册、
 * stopPropagation 拦不住它）；此处的 preventDefault/stopPropagation 作为兜底，
 * 拦截页面其他监听器，避免录制期间误触输入框换行等页面级快捷键。
 */
function onRecordKeydown(e: KeyboardEvent): void {
  e.preventDefault()
  e.stopPropagation()
  // Escape 取消录制；Backspace 清空已录入组合
  if (e.key === 'Escape') {
    emit('cancel')
    return
  }
  if (e.key === 'Backspace') {
    recordedKeys.value = null
    conflictTitle.value = ''
    return
  }
  const keys = normalizeKeyEvent(e)
  if (!keys) return
  recordedKeys.value = keys
  // 冲突即时报错（排除自身——改回自己的键合法）
  const conflict = findConflict(keys, props.item.commandId)
  conflictTitle.value = conflict ? conflict.title : ''
}

/** 保存：写入覆盖并通知父组件 */
function save(): void {
  if (!canSave.value || !recordedKeys.value) return
  if (!setOverride(props.item.commandId, recordedKeys.value)) return
  emit('saved')
}

onMounted(() => {
  // 进入录制态：通知集中分发器抑制分发（录制期间按下的组合不应触发真实命令）
  setRecordingActive(true)
  window.addEventListener('keydown', onRecordKeydown, true)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onRecordKeydown, true)
  // 退出录制态：恢复分发器分发
  setRecordingActive(false)
})
</script>

<template>
  <NModal
    :show="true"
    :mask-closable="true"
    @update:show="(v: boolean) => !v && emit('cancel')"
  >
    <div class="key-recorder">
      <div class="key-recorder-title">修改快捷键——{{ props.item.title }}</div>
      <div class="key-recorder-display">
        <template v-if="keycaps.length > 0">
          <kbd v-for="k in keycaps" :key="k" class="keycap">{{ k }}</kbd>
        </template>
        <span v-else class="key-recorder-placeholder">请按下新的按键组合…</span>
      </div>
      <div v-if="conflictTitle" class="key-recorder-conflict">
        该按键组合已被「{{ conflictTitle }}」占用，请换一组
      </div>
      <div class="key-recorder-hint">Escape 取消 · Backspace 清空</div>
      <div class="key-recorder-actions">
        <NButton size="small" @click="emit('cancel')">取消</NButton>
        <NButton size="small" type="primary" :disabled="!canSave" @click="save">保存</NButton>
      </div>
    </div>
  </NModal>
</template>

<style scoped>
.key-recorder {
  width: 360px;
  padding: var(--spacing-lg);
  background-color: var(--bg-elevated);
  border-radius: var(--radius-lg, 12px);
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
}

.key-recorder-title {
  font-weight: 600;
}

.key-recorder-display {
  min-height: 48px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--spacing-sm);
  background-color: var(--bg-secondary, #171717);
  border-radius: var(--radius-md, 8px);
  padding: var(--spacing-sm);
}

.keycap {
  padding: 2px 8px;
  border-radius: 4px;
  border: 1px solid var(--border-color, #333);
  background-color: var(--bg-tertiary, #262626);
  font-family: monospace;
  font-size: var(--font-size-sm);
}

.key-recorder-placeholder {
  color: var(--text-tertiary);
  font-size: var(--font-size-sm);
}

.key-recorder-conflict {
  color: var(--color-error, #e5484d);
  font-size: var(--font-size-sm);
}

.key-recorder-hint {
  color: var(--text-tertiary);
  font-size: var(--font-size-sm);
}

.key-recorder-actions {
  display: flex;
  justify-content: flex-end;
  gap: var(--spacing-sm);
}
</style>
