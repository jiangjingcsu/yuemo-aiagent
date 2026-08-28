<!--
  用户问题询问表单子组件（单题分页 + Other 选项 + 底部操作按钮）。
  从 UserQuestionDialog 抽取，供 UserQuestionDialog 全局弹框复用。

  职责：
  - 维护单题分页索引 currentIndex + 答案状态 answersMap
  - 渲染当前问题（单选 / 多选 / Other 输入）
  - 渲染底部按钮：跳过 / 上一题 / 下一题 / 提交答案
  - 通过 emit submit / dismiss 把决策上交给父组件（父组件负责调 resolve / dismiss API）

  自包含设计：表单 + 按钮一体，便于 UserQuestionDialog 直接内嵌（不依赖 BaseDialog 的 #footer slot）。
-->
<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import {
  NTag,
  NRadioGroup,
  NRadio,
  NCheckboxGroup,
  NCheckbox,
  NInput,
  NButton,
  NIcon,
  NSpace
} from 'naive-ui'
import {
  ChevronBackOutline,
  ChevronForwardOutline,
  CheckmarkCircleOutline,
  CloseCircleOutline
} from '@vicons/ionicons5'
import type { UserQuestionItem } from '@renderer/types/part'

const props = defineProps<{
  /** 当前询问的问题列表（非空，由父组件保证） */
  questions: UserQuestionItem[]
}>()
const emit = defineEmits<{
  /** 提交答案：父组件负责调 resolve API */
  submit: [answers: Record<string, string>]
  /** 丢弃（跳过）：父组件负责调 dismiss API */
  dismiss: []
}>()

/** Other 选项的固定 value（避免与用户选项 label 冲突） */
const OTHER_VALUE = '__other__'

/** 每个问题的本地答案状态：question 文本 → 选中值数组 + Other 文本 */
interface QuestionAnswerState {
  /** 选中的 option label 列表（单选长度≤1，多选可多选） */
  selected: string[]
  /** Other 输入框文本 */
  otherText: string
}

/** 当前问题索引（单题分页） */
const currentIndex = ref(0)

/** 当前对话框的答案状态（key = question 文本） */
const answersMap = ref<Record<string, QuestionAnswerState>>({})

/** 当前展示的单个问题 */
const currentQuestion = computed<UserQuestionItem | null>(
  () => props.questions[currentIndex.value] ?? null
)

/** 问题总数 */
const totalQuestions = computed(() => props.questions.length)

/** questions 变化时重置索引和答案（新询问入队 / 父组件切换 ask） */
watch(
  () => props.questions,
  (qs) => {
    currentIndex.value = 0
    const next: Record<string, QuestionAnswerState> = {}
    for (const q of qs) {
      next[q.question] = { selected: [], otherText: '' }
    }
    answersMap.value = next
  },
  { immediate: true }
)

/** 单选问题的 NRadioGroup 选中值（取第一个选中项） */
function getRadioValue(q: UserQuestionItem | null): string | null {
  if (!q) return null
  return answersMap.value[q.question]?.selected[0] ?? null
}

/** 单选问题切换时同步到 selected 数组 */
function handleRadioChange(q: UserQuestionItem | null, value: string): void {
  if (!q) return
  answersMap.value[q.question] = {
    ...answersMap.value[q.question],
    selected: value ? [value] : []
  }
}

/** 多选问题的 NCheckboxGroup 选中值 */
function getCheckboxValue(q: UserQuestionItem | null): string[] {
  if (!q) return []
  return answersMap.value[q.question]?.selected ?? []
}

/** 多选问题切换时同步到 selected 数组 */
function handleCheckboxChange(q: UserQuestionItem | null, value: string[]): void {
  if (!q) return
  answersMap.value[q.question] = {
    ...answersMap.value[q.question],
    selected: value
  }
}

/** 上一题（非首题可返回修改） */
function goPrev(): void {
  if (currentIndex.value > 0) currentIndex.value--
}

/** 下一题（非末题可前进，允许跳过未答） */
function goNext(): void {
  if (currentIndex.value < totalQuestions.value - 1) currentIndex.value++
}

/** 提交答案：收集所有已答问题的答案，构建 question→label 映射，emit submit */
function handleSubmit(): void {
  const answers: Record<string, string> = {}
  for (const q of props.questions) {
    const state = answersMap.value[q.question]
    // 跳过未作答的题（允许跳过）
    if (!state || state.selected.length === 0) continue
    // 将 OTHER_VALUE 替换为用户输入的文本，并过滤 Other 空文本
    const labels = state.selected
      .map((v) => (v === OTHER_VALUE ? state.otherText.trim() : v))
      .filter((v) => v)
    if (labels.length === 0) continue
    // 单选=单个 label；多选=逗号分隔的 label 列表
    answers[q.question] = labels.join(', ')
  }
  emit('submit', answers)
}

/** 跳过：emit dismiss，父组件负责调 dismiss API */
function handleDismiss(): void {
  emit('dismiss')
}
</script>

<template>
  <div class="ask-info">
    <!-- 序号提示（仅多问题时显示） -->
    <div v-if="totalQuestions > 1" class="question-progress">
      <NTag size="small" :bordered="false" type="primary">
        第 {{ currentIndex + 1 }} / {{ totalQuestions }} 题
      </NTag>
    </div>

    <!-- 当前问题 -->
    <div v-if="currentQuestion" class="question-block">
      <!-- 问题标题 -->
      <div class="question-header">
        <NTag size="small" :bordered="false" type="primary">
          {{ currentQuestion.header || `Q${currentIndex + 1}` }}
        </NTag>
        <span class="question-text">{{ currentQuestion.question }}</span>
        <NTag v-if="currentQuestion.multiSelect" size="tiny" :bordered="false">多选</NTag>
      </div>

      <!-- 单选选项 -->
      <NRadioGroup
        v-if="!currentQuestion.multiSelect"
        :value="getRadioValue(currentQuestion)"
        @update:value="(v) => handleRadioChange(currentQuestion, v)"
        class="option-group"
      >
        <div v-for="opt in currentQuestion.options" :key="opt.label" class="option-item">
          <NRadio :value="opt.label">
            <div class="option-label">
              <span class="option-title">{{ opt.label }}</span>
              <span v-if="opt.description" class="option-desc">{{ opt.description }}</span>
            </div>
          </NRadio>
        </div>
        <!-- Other 选项（系统自动附加） -->
        <div class="option-item">
          <NRadio :value="OTHER_VALUE">
            <div class="option-label">
              <span class="option-title">Other</span>
              <span class="option-desc">自定义输入</span>
            </div>
          </NRadio>
        </div>
      </NRadioGroup>

      <!-- 多选选项 -->
      <NCheckboxGroup
        v-else
        :value="getCheckboxValue(currentQuestion)"
        @update:value="(v) => handleCheckboxChange(currentQuestion, v as string[])"
        class="option-group"
      >
        <div v-for="opt in currentQuestion.options" :key="opt.label" class="option-item">
          <NCheckbox :value="opt.label">
            <div class="option-label">
              <span class="option-title">{{ opt.label }}</span>
              <span v-if="opt.description" class="option-desc">{{ opt.description }}</span>
            </div>
          </NCheckbox>
        </div>
        <!-- Other 选项（系统自动附加） -->
        <div class="option-item">
          <NCheckbox :value="OTHER_VALUE">
            <div class="option-label">
              <span class="option-title">Other</span>
              <span class="option-desc">自定义输入</span>
            </div>
          </NCheckbox>
        </div>
      </NCheckboxGroup>

      <!-- Other 输入框（选中 Other 时展开） -->
      <NInput
        v-if="answersMap[currentQuestion.question]?.selected.includes(OTHER_VALUE)"
        v-model:value="answersMap[currentQuestion.question].otherText"
        placeholder="请输入自定义答案..."
        type="textarea"
        :autosize="{ minRows: 1, maxRows: 3 }"
        class="other-input"
      />
    </div>

    <!-- 底部按钮：跳过 → 上一题 → 下一题/提交答案 -->
    <div class="question-footer">
      <NSpace justify="end" :size="8">
        <NButton @click="handleDismiss">
          <template #icon>
            <NIcon><CloseCircleOutline /></NIcon>
          </template>
          跳过
        </NButton>
        <!-- 上一题（非首题显示，可自由返回修改） -->
        <NButton
          v-if="currentIndex > 0"
          @click="goPrev"
        >
          <template #icon>
            <NIcon><ChevronBackOutline /></NIcon>
          </template>
          上一题
        </NButton>
        <!-- 下一题（非末题显示，允许跳过未答） -->
        <NButton
          v-if="currentIndex < totalQuestions - 1"
          type="primary"
          @click="goNext"
        >
          下一题
          <template #icon>
            <NIcon><ChevronForwardOutline /></NIcon>
          </template>
        </NButton>
        <!-- 提交答案（末题显示，允许跳过未答） -->
        <NButton
          v-if="currentIndex >= totalQuestions - 1"
          type="primary"
          @click="handleSubmit"
        >
          <template #icon>
            <NIcon><CheckmarkCircleOutline /></NIcon>
          </template>
          提交答案
        </NButton>
      </NSpace>
    </div>
  </div>
</template>

<style scoped>
.ask-info {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
}

.question-progress {
  display: flex;
  align-items: center;
}

.question-block {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-sm);
  padding-top: var(--spacing-md);
  border-top: 1px solid var(--border-color);
}

.question-block:first-of-type {
  padding-top: 0;
  border-top: none;
}

.question-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  flex-wrap: wrap;
}

.question-text {
  font-size: var(--font-size-md);
  font-weight: 500;
  color: var(--text-primary);
  flex: 1;
  min-width: 0;
}

.option-group {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-xs);
  padding-left: 4px;
}

.option-item {
  padding: var(--spacing-xs) var(--spacing-sm);
  border-radius: var(--radius-sm);
  transition: background-color var(--transition-fast);
}

.option-item:hover {
  background-color: var(--bg-hover);
}

.option-label {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.option-title {
  font-size: var(--font-size-sm);
  font-weight: 500;
  color: var(--text-primary);
}

.option-desc {
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  line-height: 1.4;
}

.other-input {
  margin-top: var(--spacing-xs);
  margin-left: 4px;
}

/* 底部按钮区：与上方表单用分隔线区隔 */
.question-footer {
  padding-top: var(--spacing-md);
  border-top: 1px solid var(--border-color);
  display: flex;
  justify-content: flex-end;
}
</style>
