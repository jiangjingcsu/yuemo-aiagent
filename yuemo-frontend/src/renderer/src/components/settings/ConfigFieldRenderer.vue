<!--
  配置字段通用渲染器（按 FieldMeta 元数据动态渲染表单控件）

  职责：
    1. 根据 meta.type 渲染对应 Naive UI 控件：
       - NUMBER  → NInputNumber（应用 min/max/step，suffix 显示 unit）
       - BOOLEAN → NSwitch
       - ENUM    → NSelect（options 由 enumValues 派生）
       - LIST    → NInput（逗号分隔字符串数组）
       - STRING  → NInput
       - PATH    -> PathInput（只读输入框 + 目录选择按钮）
    2. 不负责持久化——只 emit('update:modelValue', newValue)，由父组件决定提交策略
    3. 显示 label / desc / unit，与 Naive UI NFormItem 风格对齐

  智能适配（与被配置字段的语义保持一致）：
    - 百分比字段（unit === '%'）：后端存储为浮点数（如 0.70=70%），前端以整数百分比显示
      与输入（如 70），提交时 /100 还原，min/max/step 同步 ×100，确保与后端数据单位一致
    - 宽度自适应：NUMBER 按 max 位数（含千分位逗号）与 unit 长度动态计算；LIST 按最长
      值/默认值字符长度计算，保证内容不被截断
    - 说明换行：desc 较短时与控件同行显示在右侧；超过阈值（45 字符）时自动换行到控件
      下方整行显示，避免挤压控件导致显示问题

  ponytail: 不内嵌 PATCH 逻辑，保持组件纯粹（数据 + 渲染）；持久化由父组件 ConfigSection 统一处理。
  字段路径作为 key 由父组件控制，本组件无路径概念。
-->
<script setup lang="ts">
import { computed } from 'vue'
import { NFormItem, NInputNumber, NSwitch, NSelect, NInput, NText } from 'naive-ui'
import PathInput from '@renderer/components/settings/PathInput.vue'
import type { FieldMeta } from '@renderer/types/api'

const props = defineProps<{
  /** 字段元数据（决定渲染控件类型与约束） */
  meta: FieldMeta
  /** 当前值（由父组件按 path 从 settings 中取出） */
  modelValue: unknown
  /** 是否置灰禁用（不可点击/输入），如父开关关闭时依赖字段置灰。禁用仍可读、不触发改动提交 */
  disabled?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: unknown): void
}>()

/** 字段类型大写归一化（后端 @JsonValue 序列化为小写 "boolean"/"number" 等，前端统一比较大写） */
const fieldType = computed(() => props.meta.type?.toUpperCase() ?? '')

/** 百分比字段：unit 为 "%" 时后端存浮点（0.70=70%），前端按整数百分比展示与输入 */
const isPercent = computed(() => props.meta.unit === '%')

/** 百分比显示/提交换算系数（100 或 1） */
const percentFactor = computed(() => (isPercent.value ? 100 : 1))

/** ENUM 类型转 NSelect options */
const enumOptions = computed(() =>
  (props.meta.enumValues ?? []).map((v) => ({ label: v, value: v }))
)

/** NUMBER 类型当前数值（百分比字段显示为整数百分比，null/undefined 转为 null 让 NInputNumber 显示占位符） */
const numberValue = computed<number | null>(() => {
  const v = props.modelValue
  if (v == null || v === '') return null
  const n = Number(v)
  if (!Number.isFinite(n)) return null
  return isPercent.value ? Math.round(n * percentFactor.value) : n
})

/** NUMBER 控件 min（百分比字段同步 ×100，如 0→0、0.85→85） */
const numberMin = computed(() =>
  props.meta.min != null ? props.meta.min * percentFactor.value : undefined
)

/** NUMBER 控件 max（百分比字段同步 ×100，如 0.99→99） */
const numberMax = computed(() =>
  props.meta.max != null ? props.meta.max * percentFactor.value : undefined
)

/** NUMBER 控件 step（百分比字段同步 ×100，如 0.01→1） */
const numberStep = computed(() =>
  props.meta.step != null ? props.meta.step * percentFactor.value : undefined
)

/**
 * NUMBER 控件宽度：按 max 位数（含千分位逗号）与 unit 长度自适应，保证大数值完整显示。
 *
 * 实测发现 Naive UI NInputNumber 有较大的固定开销（左右 padding + 后缀槽位 + 边框 ≈ 70px），
 * 若控件总宽只按位数估算，小数值字段（如 max=20 单位"个"）会被压到 90px，导致内部输入区塌缩到
 * 3px、数字被截断。因此按「固定开销 + 数字区 + 后缀」三段累加，并设 120px 下限。
 * 例：max=1000000 → "1,000,000" 9 位 × 13.5px + 后缀 token + 开销 ≈ 250px。
 */
const numberWidth = computed(() => {
  const max = numberMax.value
  const digits = max != null ? String(Math.round(max)).length : 5
  const withComma = digits + Math.floor((digits - 1) / 3)
  // 数字区：每字符（含千分位逗号）约 13.5px，实测 6 位 "100000" 需 81px
  const valueW = Math.max(2, withComma) * 13.5
  // 后缀单位宽度（含槽位余量）
  const unitW = props.meta.unit ? props.meta.unit.length * 9 + 16 : 0
  // NInputNumber 固定开销（左右 padding + 后缀槽位 + 边框），实测约 70px
  const chrome = 70
  return Math.round(Math.max(120, valueW + unitW + chrome))
})

/** STRING 类型当前值（null → 空串） */
const stringValue = computed<string>(() => {
  const v = props.modelValue
  return v == null ? '' : String(v)
})

/**
 * STRING 控件宽度：按当前值与默认值中较长者的字符长度自适应，避免长 URL/路径被截断。
 * 例：baseUrl "https://api.bochaai.com/v1/web-search"(40 字符) → 40*8+40=360px。
 */
const stringWidth = computed(() => {
  const cur = stringValue.value.length
  const def = props.meta.defaultValue ? String(props.meta.defaultValue).length : 0
  const len = Math.max(cur, def)
  return Math.max(200, Math.min(520, len * 8 + 40))
})

/** LIST 类型当前值（字符串数组 → 逗号分隔字符串，null → 空串） */
const listValue = computed<string>(() => {
  const v = props.modelValue
  if (!Array.isArray(v)) return ''
  return v.join(', ')
})

/**
 * LIST 控件宽度：按当前值与默认值中较长者的字符长度自适应，保证逗号分隔内容完整显示。
 * 默认白名单 9 个工具 join 后约 68 字符，需 ~660px；上限 760 保证长列表不挤压布局。
 */
const listWidth = computed(() => {
  const cur = Array.isArray(props.modelValue) ? props.modelValue.join(', ').length : 0
  const def = Array.isArray(props.meta.defaultValue) ? props.meta.defaultValue.join(', ').length : 0
  const len = Math.max(cur, def)
  return Math.max(320, Math.min(760, len * 9 + 48))
})

/** desc 是否过长（超过阈值则换行到控件下方，避免挤压控件） */
const descLong = computed(() => (props.meta.desc?.length ?? 0) > 45)

/** 百分比额外提示（显示换算后的整数百分比语义） */
const percentHint = computed(() => (isPercent.value ? '（输入整数百分比，如 70 表示 70%）' : ''))

/** NUMBER 控件值变更（百分比字段 /100 还原为后端浮点，NInputNumber 在 clear 时会传 null） */
function handleNumberUpdate(v: number | null): void {
  emit('update:modelValue', isPercent.value ? (v == null ? null : v / percentFactor.value) : v)
}

/** STRING 控件值变更 */
function handleStringUpdate(v: string): void {
  emit('update:modelValue', v)
}

/** LIST 控件值变更：逗号分隔字符串 → 字符串数组（trim + 去空项） */
function handleListUpdate(v: string): void {
  const list = v
    .split(',')
    .map((s) => s.trim())
    .filter((s) => s.length > 0)
  emit('update:modelValue', list)
}

/** BOOLEAN / ENUM 控件值变更 */
function handleGenericUpdate(v: unknown): void {
  emit('update:modelValue', v)
}
</script>

<template>
  <NFormItem :label="meta.label" label-placement="left" :label-width="160">
    <div class="field-control">
      <!-- NUMBER -->
      <NInputNumber
        v-if="fieldType === 'NUMBER'"
        :value="numberValue"
        :min="numberMin"
        :max="numberMax"
        :step="numberStep"
        :disabled="disabled"
        :style="{ width: numberWidth + 'px' }"
        @update:value="handleNumberUpdate"
      >
        <template v-if="meta.unit" #suffix>{{ meta.unit }}</template>
      </NInputNumber>

      <!-- BOOLEAN -->
      <NSwitch
        v-else-if="fieldType === 'BOOLEAN'"
        :value="Boolean(modelValue)"
        :disabled="disabled"
        @update:value="handleGenericUpdate"
      />

      <!-- ENUM -->
      <NSelect
        v-else-if="fieldType === 'ENUM'"
        :value="(modelValue as string | null)"
        :options="enumOptions"
        :disabled="disabled"
        style="width: 160px"
        @update:value="handleGenericUpdate"
      />

      <!-- LIST（字符串数组，逗号分隔输入） -->
      <NInput
        v-else-if="fieldType === 'LIST'"
        :value="listValue"
        :disabled="disabled"
        placeholder="逗号分隔多个值"
        :style="{ width: listWidth + 'px' }"
        @update:value="handleListUpdate"
      />

      <!-- PATH（后端文件路径：只读展示 + 目录选择对话框，杜绝手输坏路径） -->
      <PathInput
        v-else-if="fieldType === 'PATH'"
        :model-value="stringValue"
        :disabled="disabled"
        :style="{ width: stringWidth + 'px' }"
        @update:model-value="handleStringUpdate"
      />

      <!-- STRING -->
      <NInput
        v-else
        :value="stringValue"
        :disabled="disabled"
        :style="{ width: stringWidth + 'px' }"
        @update:value="handleStringUpdate"
      />

      <!-- 短 desc 与控件同行；过长 desc 换行到控件下方（见 .field-desc-block） -->
      <NText v-if="!descLong && meta.desc" depth="3" class="field-desc">
        {{ meta.desc }}{{ percentHint }}
      </NText>
    </div>

    <!-- 过长 desc：整行显示在控件下方，避免挤压控件导致显示问题 -->
    <NText v-if="descLong" depth="3" class="field-desc-block">
      {{ meta.desc }}{{ percentHint }}
    </NText>
  </NFormItem>
</template>

<style scoped>
.field-control {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

/* 防止 flex 容器把 NInputNumber/NSelect/NInput 宽度压缩（flex-shrink 默认 1 会把控件挤压到内容最小宽） */
.field-control > * {
  flex-shrink: 0;
}

.field-desc {
  font-size: 12px;
  line-height: 1.4;
}

.field-desc-block {
  display: block;
  width: 100%;
  font-size: 12px;
  line-height: 1.4;
  margin-top: 4px;
}
</style>