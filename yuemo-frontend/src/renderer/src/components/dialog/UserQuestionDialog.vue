<!--
  AskUserQuestion 对话框：后端 AskUserQuestion 工具触发后弹出。

  交互流程：
  1. 后端 AskUserQuestionTool 通过 SSE 推送 session.next.user_question.asked 事件
  2. session store.handleEvent 调用 useUserQuestion().enqueueAsk 入队
  3. 本组件读取 currentAsk 渲染单题分页对话框（一次只显示一个问题）
  4. 用户通过"上一题/下一题"切换问题，末题点"提交答案"统一提交所有已答
  5. 调用 useUserQuestion().resolve 提交答案到后端，唤醒阻塞的工具执行线程
  6. 后端唤醒后工具返回格式化答案给 LLM

  UI 设计：套用 BaseDialog 通用模板，variant=info（普通提示语义）
  - 单题分页表单已抽取为 QuestionForm 子组件（subagent 内嵌对话框复用）
  - 队列模式：多个询问依次处理（FIFO）
  - ESC/点遮罩丢弃当前询问（提交空答案，已答全部丢弃）
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useMessage } from 'naive-ui'
import { ChatbubbleEllipsesOutline } from '@vicons/ionicons5'
import { useUserQuestion } from '@renderer/composables/useUserQuestion'
import { useSessionStore } from '@renderer/stores/session'
import BaseDialog from '@renderer/components/dialog/BaseDialog.vue'
import QuestionForm from '@renderer/components/dialog/QuestionForm.vue'

const message = useMessage()
const { currentAsk, hasPending, submitting, resolve, dismiss } = useUserQuestion()
const sessionStore = useSessionStore()

/**
 * 当前会话 id（按 session 维度查询队列；空字符串时 currentAsk 返回 null 不弹窗）。
 * ponytail: 直接读 store.currentSessionId 的 ref，用 computed 包装保证响应式。
 */
const sessionId = computed(() => sessionStore.currentSessionId ?? '')

/** 当前展示的询问（按 session 维度查询） */
const ask = computed(() => currentAsk(sessionId.value))

/** 横幅文案：subagent 场景追加来源标识，让用户区分多 subagent 并行 */
const bannerText = computed(() => {
  const base = 'AI 在执行任务时需要你的输入，请回答以下问题：'
  if (!ask.value?.childSessionId) return base
  const agentName = sessionStore.getSubagentAgentName(ask.value.childSessionId)
  return agentName ? `来自子代理「${agentName}」：${base}` : base
})

/** 当前 session 是否有待处理询问（驱动 showModal 同步） */
const pending = computed(() => hasPending(sessionId.value))

/** 对话框显示状态（双向绑定，ESC/点遮罩时调 dismiss） */
const showModal = ref(false)

watch(pending, (p) => {
  showModal.value = p
}, { immediate: true })

/**
 * QuestionForm emit submit 后调用：传 answers 调 resolve API 唤醒后端。
 * submitting 检查防止重复提交（QuestionForm 按钮无 loading 态，父组件兜底）。
 */
async function handleSubmit(answers: Record<string, string>): Promise<void> {
  if (!ask.value || submitting.value) return
  const ok = await resolve(sessionId.value, answers)
  if (ok) {
    message.success('已提交答案')
  } else {
    message.warning('答案已提交，但后端可能未接收到（询问可能已超时）')
  }
}

/** ESC 或点遮罩关闭 / QuestionForm emit dismiss：丢弃当前询问，提交空答案 */
function handleClose(): void {
  if (!submitting.value) {
    dismiss(sessionId.value)
  }
}
</script>

<template>
  <BaseDialog
    v-model:show="showModal"
    variant="info"
    title="是否回答 AI 的问题？"
    :icon="ChatbubbleEllipsesOutline"
    :banner="bannerText"
    :width="560"
    @close="handleClose"
  >
    <!-- 单题分页表单（抽取为子组件，subagent 内嵌对话框复用） -->
    <template v-if="ask" #info>
      <QuestionForm
        :questions="ask.questions"
        @submit="handleSubmit"
        @dismiss="handleClose"
      />
    </template>
  </BaseDialog>
</template>
