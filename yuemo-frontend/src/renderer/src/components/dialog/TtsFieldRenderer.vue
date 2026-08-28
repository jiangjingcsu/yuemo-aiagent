<!--
  TTS 字段动态渲染组件：根据 TtsFieldSchema 渲染对应的输入框。

  共享给 4 个弹窗复用：
    - AddTtsProviderDialog / EditTtsProviderDialog：渲染 providerFields
    - AddTtsModelDialog / EditTtsModelDialog：渲染 modelFields

  渲染规则（按用户需求）：
    - 必填字段标记 *（通过 NFormItem 的 required 属性自动渲染红色星号）
    - 选填字段若有 defaultValue，在 label 后追加「默认：xxx」灰色提示
    - 字段下方若有 description，作为 NFormItem 的 feedback 显示
    - type=password 用 NInput password 模式（带显示切换）
    - type=number 用 NInputNumber
    - type=select 用 NSelect
    - type=textarea 用 NInput textarea 模式

  ponytail:
    - 通过 v-model:value 双向绑定父组件的 values[key]
    - 不做表单校验，校验由父组件在提交时遍历 schema 必填字段完成
    - select 字段值统一为 string/number，由父组件保存时按 schema 类型决定
-->
<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { NFormItem, NInput, NInputNumber, NSelect } from 'naive-ui'
import { getSystemTtsVoices } from '@renderer/api/settings-config'
import type { TtsFieldSchema } from '@renderer/api/tts-field-schemas'

const props = defineProps<{
  /** 字段 schema */
  field: TtsFieldSchema
  /** 当前字段值（双向绑定） */
  value: unknown
  /**
   * 联动源字段当前值（field.dependsOn 存在时传入，如 DashScope 的当前 model）。
   * 决定该 select 字段联动展示的选项集合。
   */
  linkedValue?: unknown
}>()

const emit = defineEmits<{
  (e: 'update:value', value: unknown): void
}>()

/** 动态选项加载中（optionsSource 声明的字段，如系统音色） */
const loadingOptions = ref(false)

/** 动态选项（从后端接口拉取，key 为 optionsSource 标识） */
const dynamicOptions = ref<Array<{ label: string; value: string | number }>>([])

/** select 选项：优先动态源（systemVoices）→ 联动映射（dependsOn+linkedOptions）→ 静态 options */
const resolvedOptions = computed(() => {
  if (props.field.optionsSource === 'systemVoices') return dynamicOptions.value
  if (props.field.dependsOn && props.field.linkedOptions) {
    const key = props.linkedValue === undefined || props.linkedValue === null ? '' : String(props.linkedValue)
    return props.field.linkedOptions[key] ?? []
  }
  return props.field.options ?? []
})

/** 挂载时按 optionsSource 拉取动态选项（目前仅系统音色） */
onMounted(() => {
  if (props.field.optionsSource !== 'systemVoices') return
  loadingOptions.value = true
  getSystemTtsVoices()
    .then((voices) => {
      dynamicOptions.value = voices.map((v) => ({ label: v, value: v }))
    })
    .catch(() => {
      dynamicOptions.value = []
    })
    .finally(() => {
      loadingOptions.value = false
    })
})

/** 标签：必填项追加 *，选填项若有默认值追加「默认：xxx」 */
const label = computed(() => {
  let text = props.field.label
  if (!props.field.required && props.field.defaultValue !== undefined) {
    text += `（默认：${props.field.defaultValue}）`
  }
  return text
})

/** NInput 值（text/password/textarea 共用） */
const textValue = computed({
  get: () => (props.value === undefined || props.value === null ? '' : String(props.value)),
  set: (v: string) => emit('update:value', v)
})

/** NInputNumber 值 */
const numberValue = computed({
  get: () => (typeof props.value === 'number' ? props.value : null),
  set: (v: number | null) => emit('update:value', v)
})

/** NSelect 值（统一为 string，避免 number/string 类型不一致） */
const selectValue = computed({
  get: () => (props.value === undefined || props.value === null ? null : String(props.value)),
  set: (v: string | null) => emit('update:value', v)
})

function handleTextInput(v: string): void {
  emit('update:value', v)
}
</script>

<template>
  <NFormItem
    :label="label"
    :required="field.required"
    :feedback="field.description ?? undefined"
  >
    <!-- password -->
    <NInput
      v-if="field.type === 'password'"
      v-model:value="textValue"
      type="password"
      show-password-on="click"
      :placeholder="field.placeholder"
    />
    <!-- textarea -->
    <NInput
      v-else-if="field.type === 'textarea'"
      v-model:value="textValue"
      type="textarea"
      :autosize="{ minRows: 2, maxRows: 6 }"
      :placeholder="field.placeholder"
      @update:value="handleTextInput"
    />
    <!-- text -->
    <NInput
      v-else-if="field.type === 'text'"
      v-model:value="textValue"
      :placeholder="field.placeholder"
    />
    <!-- number -->
    <NInputNumber
      v-else-if="field.type === 'number'"
      v-model:value="numberValue"
      :min="field.min"
      :max="field.max"
      :step="field.step ?? 1"
      :placeholder="field.placeholder ?? (field.defaultValue !== undefined ? `默认 ${field.defaultValue}` : '留空使用默认')"
      style="width: 100%"
    />
    <!-- select -->
    <NSelect
      v-else-if="field.type === 'select'"
      v-model:value="selectValue"
      :options="resolvedOptions"
      :loading="loadingOptions"
      :placeholder="field.placeholder ?? '请选择'"
      :filterable="!!field.allowCustom"
      :tag="!!field.allowCustom"
    />
  </NFormItem>
</template>
