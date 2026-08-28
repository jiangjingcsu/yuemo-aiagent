<!--
  AskUserQuestion 工具渲染组件 —— 向用户提问（仅展示工具调用记录）。

  Agent 遇到真正需要用户决策的问题时调用此工具。用户交互走独立 SSE 事件
  （UserQuestionDialog.vue 处理），本组件只负责把"问题列表 + 选项"和
  "用户回复结果"以工具调用记录的形式渲染出来。

  input 结构（对齐后端 AskUserQuestionTool.AskUserQuestionInput record）：
    { questions: [{ question, header, options: [{ label, description, preview? }], multiSelect }] }

  result 文本格式（后端 formatAnswers 生成）：
    "用户回复：\n\n- **<question>**\n  → <answer>\n\n..."

  渲染策略：
  - 副标题取 questions[0].header，回退"用户提问"
  - 遍历 questions，每个问题一个 .ts-section（不可折叠，展示 header / question / 选项）
  - completed/error 态额外渲染 result 文本（.ts-pre）
-->
<script lang="ts">
export const toolNames = ['AskUserQuestion']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import { toolContentText } from '@renderer/utils/toolContent'
import ToolShell from './ToolShell.vue'

/** 单个选项（对齐后端 OptionInput record） */
interface OptionInput {
  label: string
  description: string
  /** 可选预览内容（后端接收但当前前端不渲染） */
  preview?: string
}

/** 单个问题（对齐后端 QuestionInput record） */
interface QuestionInput {
  /** 问题文本 */
  question: string
  /** 短标签（最多 12 字符，作为分区头显示） */
  header: string
  /** 选项列表（2-4 个，不含系统自动追加的 "Other"） */
  options: OptionInput[]
  /** 是否允许多选 */
  multiSelect: boolean
}

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), { compact: false })

/** 解析 questions 数组（pending 态 input 为 string，其他态为对象） */
const questions = computed<QuestionInput[]>(() => {
  const s = props.tool.state
  if (s.status === 'pending') return []
  const input = props.tool.input as Record<string, unknown> | null
  const raw = input?.questions
  return Array.isArray(raw) ? (raw as QuestionInput[]) : []
})

/** 副标题：取首个问题的 header，回退固定文案 */
const subtitle = computed(() => questions.value[0]?.header || '用户提问')

/** 完成态提取 result 文本，错误态提取 error.message */
const resultText = computed(() => {
  const s = props.tool.state
  if (s.status === 'completed') return toolContentText(s.content, s.structured)
  if (s.status === 'error') return s.error.message
  return ''
})

/** 有问题或结果时才显示详情 */
const hasDetails = computed(() => questions.value.length > 0 || !!resultText.value)

/** 是否为错误态（控制 result 区 .ts-pre 的 is-error 样式） */
const isError = computed(() => props.tool.state.status === 'error')
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <!-- 问题列表 -->
    <div v-for="(q, i) in questions" :key="i" class="ts-section">
      <div class="ts-section-head is-static">
        <span class="ts-section-label">{{ q.header }}</span>
        <span v-if="q.multiSelect" class="ts-meta-item">多选</span>
      </div>
      <div class="ts-section-body">
        <pre class="ts-pre">{{ q.question }}</pre>
        <div v-if="q.options && q.options.length" class="ts-files">
          <div v-for="(opt, j) in q.options" :key="j" class="ts-file">
            <strong>{{ opt.label }}</strong>
            <span v-if="opt.description"> — {{ opt.description }}</span>
          </div>
        </div>
      </div>
    </div>
    <!-- 用户回复 / 错误 -->
    <div v-if="resultText" class="ts-section">
      <div class="ts-section-head is-static">
        <span class="ts-section-label">{{ isError ? '错误' : '用户回复' }}</span>
      </div>
      <div class="ts-section-body">
        <pre class="ts-pre" :class="{ 'is-error': isError }">{{ resultText }}</pre>
      </div>
    </div>
  </ToolShell>
</template>
