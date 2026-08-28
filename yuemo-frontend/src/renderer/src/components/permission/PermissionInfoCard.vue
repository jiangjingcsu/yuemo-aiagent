<!--
  权限询问信息卡片子组件。
  从 PermissionDialog 抽取，供 PermissionDialog 全局弹框复用。
  渲染：工具名 + 输入参数（JSON 格式化） + 询问时间。
-->
<script setup lang="ts">
import { computed } from 'vue'
import { NTag, NCode } from 'naive-ui'

const props = defineProps<{
  /** 工具名 */
  toolName: string
  /** 输入参数 JSON 原文（自动解析并格式化） */
  inputJson: string
  /** 询问时间（已格式化的字符串） */
  createdAt: string
}>()

/** 格式化输入 JSON：解析失败时回退原文本 */
const formattedInput = computed<string>(() => {
  try {
    return JSON.stringify(JSON.parse(props.inputJson), null, 2)
  } catch {
    return props.inputJson
  }
})
</script>

<template>
  <div class="permission-info">
    <div class="info-row">
      <span class="info-label">工具名称</span>
      <NTag type="warning" size="small" :bordered="false">
        {{ toolName }}
      </NTag>
    </div>

    <div class="info-row">
      <span class="info-label">输入参数</span>
    </div>

    <NCode
      :code="formattedInput"
      language="json"
      class="input-code"
    />

    <div class="info-row">
      <span class="info-label">询问时间</span>
      <span class="info-value">{{ createdAt }}</span>
    </div>
  </div>
</template>

<style scoped>
.permission-info {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
}

.info-row {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
}

.info-label {
  color: var(--text-secondary);
  font-size: var(--font-size-sm);
  min-width: 70px;
}

.info-value {
  color: var(--text-tertiary);
  font-size: var(--font-size-sm);
}

.input-code {
  max-height: 200px;
  overflow: auto;
  font-size: var(--font-size-sm);
}
</style>
