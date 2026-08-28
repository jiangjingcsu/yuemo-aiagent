<script setup lang="ts">
import { ref } from 'vue'
import { NIcon, useDialog, useMessage } from 'naive-ui'
import {
  ThumbsUpOutline,
  ThumbsDownOutline,
  CopyOutline,
  CheckmarkOutline,
  RefreshOutline
} from '@vicons/ionicons5'
import { useSessionStore } from '@renderer/stores/session'
import { useCopy } from '@renderer/composables/useCopy'

const props = defineProps<{
  /** 要复制的文本内容 */
  text: string
  /** 当前 assistant 消息的 turnId */
  turnId: string
}>()

const sessionStore = useSessionStore()
const dialog = useDialog()
const msg = useMessage()

/** 反馈状态：null=未选择，'up'=赞，'down'=踩 */
const feedback = ref<'up' | 'down' | null>(null)
/** 复制状态（由 useCopy 统一管理；resetOnExternalCopy：外部复制时重置，区分外部复制） */
const { copiedKey, copy } = useCopy({ resetOnExternalCopy: true })

/** 复制文本到剪贴板 */
async function handleCopy(): Promise<void> {
  if (copiedKey.value !== null) return
  // 复制失败静默处理
  await copy('feedback', props.text)
}

/** 点赞 */
function handleThumbsUp(): void {
  feedback.value = feedback.value === 'up' ? null : 'up'
}

/** 点踩 */
function handleThumbsDown(): void {
  feedback.value = feedback.value === 'down' ? null : 'down'
}

/** 重试：回退到当前 turn 前 + 重新发送用户消息 */
function handleRetry(): void {
  if (sessionStore.isStreaming) {
    msg.warning('会话正在回复中，请等待完成后再操作')
    return
  }
  const turnId = props.turnId
  const messages = sessionStore.messages
  const userMsg = messages.find(
    (m) => m.type === 'user' && m.turnId === turnId
  )
  if (!userMsg || userMsg.type !== 'user') {
    msg.error('未找到对应的用户消息，无法重试')
    return
  }
  const promptText = userMsg.text
  dialog.warning({
    title: '重新生成',
    content: '将删除当前回复并重新生成，此操作不可撤销。',
    positiveText: '重新生成',
    negativeText: '取消',
    onPositiveClick: async () => {
      try {
        await sessionStore.rollbackToTurn(turnId)
        await sessionStore.sendMessage(promptText)
      } catch (e) {
        msg.error(`重试失败：${e instanceof Error ? e.message : String(e)}`)
      }
    }
  })
}
</script>

<template>
  <div class="feedback-bar">
    <button
      class="feedback-btn"
      :class="{ active: feedback === 'up' }"
      title="赞"
      @click="handleThumbsUp"
    >
      <NIcon :size="15"><ThumbsUpOutline /></NIcon>
    </button>
    <button
      class="feedback-btn"
      :class="{ active: feedback === 'down' }"
      title="踩"
      @click="handleThumbsDown"
    >
      <NIcon :size="15"><ThumbsDownOutline /></NIcon>
    </button>
    <button
      class="feedback-btn"
      :class="{ active: copiedKey !== null }"
      :title="copiedKey !== null ? '已复制' : '复制'"
      @click="handleCopy"
    >
      <NIcon :size="15">
        <CheckmarkOutline v-if="copiedKey !== null" />
        <CopyOutline v-else />
      </NIcon>
    </button>
    <button
      class="feedback-btn"
      title="重新生成"
      :disabled="sessionStore.isStreaming"
      @click="handleRetry"
    >
      <NIcon :size="15"><RefreshOutline /></NIcon>
    </button>
  </div>
</template>

<style scoped>
.feedback-bar {
  display: flex;
  align-items: center;
  gap: 2px;
  margin-top: var(--spacing-sm);
  padding-top: var(--spacing-sm);
}

.feedback-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: var(--radius-sm);
  color: var(--text-tertiary);
  transition: all var(--transition-fast);
}

.feedback-btn:hover:not(:disabled) {
  background: var(--bg-hover);
  color: var(--text-primary);
}

.feedback-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.feedback-btn.active {
  color: var(--color-primary);
}
</style>
