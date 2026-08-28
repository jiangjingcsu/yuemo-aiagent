<!--
  配置分组卡片：包裹单个子分组（subGroup）的字段集合，以卡片形式突出展示分组归属。

  职责：
    1. 卡片标题显示分组中文名（如 "Bash/PowerShell"、"上下文压缩"）
    2. 标题右侧显示字段数量（如 "5 项"）
    3. 卡片内容区为 slot，由父组件填充 ConfigFieldRenderer 列表

  视觉策略：
    - 左侧 3px 强调色边条 + 圆角卡片背景，与平铺字段形成层级对比，让分组归属一眼可辨
    - 标题字号 14px 加粗，比字段 label 更重，建立视觉层级
    - ponytail: 无 title 或 title 为空时退化为无标题卡片（仅内容区），保持向后兼容
-->
<script setup lang="ts">
defineProps<{
  /** 分组标题（中文展示名，空字符串时不显示标题栏） */
  title?: string
  /** 字段数量（显示在标题右侧，0 或未传时不显示） */
  count?: number
}>()
</script>

<template>
  <div class="group-card">
    <div v-if="title" class="group-card-header">
      <span class="group-card-title">{{ title }}</span>
      <span v-if="count && count > 0" class="group-card-count">{{ count }} 项</span>
    </div>
    <div class="group-card-body">
      <slot />
    </div>
  </div>
</template>

<style scoped>
.group-card {
  border-left: 3px solid var(--primary-color, #18a058);
  border-radius: 4px;
  background: var(--card-color, rgba(255, 255, 255, 0.03));
  padding: 12px 16px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.group-card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.group-card-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary);
}

.group-card-count {
  font-size: 12px;
  color: var(--text-tertiary, #999);
}

.group-card-body {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
</style>
