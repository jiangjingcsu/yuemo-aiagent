<!--
  宽输入框字段渲染器（WebSettingsPanel 专用）

  与通用 ConfigFieldRenderer 的区别：
    - 输入框宽度足够容纳 URL / API Key 等长参数（字符串/密码占满可用宽度，数字 160px）
    - label 自包含且简短，description 显示在输入框下方（而非右侧），补充无法用标签表达的信息
    - 支持 password（apiKey 等敏感字段）与 select

  职责：
    1. 根据 field.type 渲染对应 Naive UI 控件（number/string/password/select）
    2. 数值约束（min/max/step/unit）、select 选项取自后端 metadata（FieldMeta）
    3. 不负责持久化——只 emit('update:modelValue', newValue)，由父组件 WebSettingsPanel 统一提交
-->
<script setup lang="ts">
import { computed } from 'vue'
import { NFormItem, NInputNumber, NSelect, NInput, NText } from 'naive-ui'
import type { FieldMeta } from '@renderer/types/api'
import type { WebFieldSchema } from '@renderer/api/web-field-schemas'

const props = defineProps<{
  /** 字段 schema（label/type/placeholder/description） */
  field: WebFieldSchema
  /** 后端 metadata（提供 min/max/step/unit、enum 选项），可能为 null */
  meta: FieldMeta | null
  /** 当前值 */
  modelValue: unknown
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: unknown): void
}>()

/** NUMBER 当前数值（null/undefined/空串 → null 让 NInputNumber 显示占位符） */
const numberValue = computed<number | null>(() => {
  const v = props.modelValue
  if (v == null || v === '') return null
  const n = Number(v)
  return Number.isFinite(n) ? n : null
})

/** STRING / PASSWORD 当前值（null → 空串） */
const stringValue = computed<string>(() => {
  const v = props.modelValue
  return v == null ? '' : String(v)
})

/** SELECT 选项（从 metadata enumValues 派生） */
const selectOptions = computed<Array<{ label: string; value: string }>>(() =>
  (props.meta?.enumValues ?? []).map((v) => ({ label: v, value: v }))
)

/** 是否密码类型 */
const isPassword = computed(() => props.field.type === 'password')

/** 是否数字类型 */
const isNumber = computed(() => props.field.type === 'number')

/** 是否下拉类型 */
const isSelect = computed(() => props.field.type === 'select')

/** 是否长输入框（URL / API Key / 路径等长内容字段，由 schema.long 标记） */
const isLong = computed(() => props.field.long === true)
</script>

<template>
  <NFormItem :label="field.label" label-placement="left" class="web-field-item">
    <div class="web-field-body" :class="{ 'is-long': isLong }">
      <!-- 输入控件区：长字段占满宽度，短字段固定宽度 -->
      <div class="web-field-control">
        <!-- NUMBER -->
        <NInputNumber
          v-if="isNumber"
          :value="numberValue"
          :min="meta?.min ?? undefined"
          :max="meta?.max ?? undefined"
          :step="meta?.step ?? 1"
          class="web-input-number"
          @update:value="emit('update:modelValue', $event)"
        >
          <template v-if="meta?.unit" #suffix>{{ meta.unit }}</template>
        </NInputNumber>

        <!-- SELECT -->
        <NSelect
          v-else-if="isSelect"
          :value="(modelValue as string | null)"
          :options="selectOptions"
          class="web-input"
          @update:value="emit('update:modelValue', $event)"
        />

        <!-- STRING / PASSWORD -->
        <NInput
          v-else
          :type="isPassword ? 'password' : 'text'"
          :value="stringValue"
          :placeholder="field.placeholder"
          show-password-on="click"
          class="web-input"
          @update:value="emit('update:modelValue', $event)"
        />
      </div>

      <!-- 说明：长字段放输入框下方；短字段放输入框右侧 -->
      <NText
        v-if="field.description || meta?.desc"
        depth="3"
        class="web-field-desc"
        :class="{ 'desc-inline': !isLong }"
      >
        {{ field.description ?? meta?.desc }}
      </NText>
    </div>
  </NFormItem>
</template>

<style scoped>
.web-field-item {
  align-items: flex-start;
}

.web-field-body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  flex: 1;
  min-width: 0;
}

/* 短字段：输入框与说明同一行，输入框固定宽度，说明立即跟在右侧 */
.web-field-body:not(.is-long) {
  flex-direction: row;
  align-items: center;
  gap: 12px;
}
.web-field-body:not(.is-long) .web-field-control {
  width: 220px;
  flex: none;
}

/* 长字段（URL / API Key / 路径等）：输入控件占满剩余宽度 */
.web-field-body.is-long .web-field-control {
  flex: 1;
}

/* 字符串 / 密码 / 下拉：占满所属容器宽度 */
.web-input {
  width: 100%;
}

/* 数字：固定适中宽度，避免过长 */
.web-input-number {
  width: 160px;
}

/* 说明：长字段在输入框下方，短字段在右侧（desc-inline 由 not(.is-long) 控制） */
.web-field-desc {
  font-size: 12px;
  line-height: 1.4;
  margin-top: 2px;
}
.web-field-body.is-long .web-field-desc {
  width: 100%;
}
.web-field-body:not(.is-long) .web-field-desc {
  margin-top: 0;
  flex: 1;
}
</style>