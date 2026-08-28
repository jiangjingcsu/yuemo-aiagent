<!--
  通用弹框模板 BaseDialog
  - 统一三个弹框场景（信任目录 / 权限询问 / 问用户问题）的视觉骨架
  - 语义类型 variant 决定横幅色和图标色：warning=黄(警告) / info=蓝(普通提示) / error=红(出错)
  - 区块结构：标题(图标+疑问句) → 横幅(左竖条+浅色背景) → 信息卡片(浅灰背景) → 自由内容 → 底部按钮
  - 按钮排布由调用方在 #footer 插槽自行排列，约定：主操作(蓝)在最右，按轻→重从左到右
-->
<script setup lang="ts">
import { computed } from 'vue'
import { NModal, NIcon } from 'naive-ui'
import type { Component } from 'vue'

/** 语义类型：决定横幅色、图标色 */
type DialogVariant = 'warning' | 'info' | 'error'

interface Props {
  /** 显示状态（v-model:show） */
  show: boolean
  /** 语义类型：warning=警告(黄) / info=普通提示(蓝) / error=出错(红) */
  variant?: DialogVariant
  /** 标题文本（建议疑问句，如「是否信任此文件夹？」） */
  title: string
  /** 标题左侧图标组件 */
  icon?: Component
  /** 横幅文本（不传则不显示横幅） */
  banner?: string
  /** 横幅左侧图标（不传则回退到 title 图标） */
  bannerIcon?: Component
  /** 弹框宽度（px），默认 520 */
  width?: number
  /** 是否允许点击遮罩关闭，默认 false（重要决断不让误关） */
  maskClosable?: boolean
  /** 是否允许 ESC 关闭，默认 true */
  closeOnEsc?: boolean
  /** 是否显示右上角关闭按钮，默认 true */
  closable?: boolean
}

const props = withDefaults(defineProps<Props>(), {
  variant: 'info',
  width: 520,
  maskClosable: false,
  closeOnEsc: true,
  closable: true
})

const emit = defineEmits<{
  'update:show': [value: boolean]
  /** 弹框关闭时触发（含 ESC、点遮罩、点关闭按钮、调用方置 show=false） */
  close: []
}>()

/** variant → 颜色变量映射（横幅竖条色、横幅背景色、图标色） */
const variantColor = computed(() => {
  const map: Record<DialogVariant, { bar: string; bg: string; icon: string }> = {
    warning: {
      bar: 'var(--color-warning)',
      bg: 'var(--color-warning-bg)',
      icon: 'var(--color-warning)'
    },
    info: {
      bar: 'var(--color-primary)',
      bg: 'var(--color-primary-bg)',
      icon: 'var(--color-primary)'
    },
    error: {
      bar: 'var(--color-error)',
      bg: 'var(--color-error-bg)',
      icon: 'var(--color-error)'
    }
  }
  return map[props.variant]
})

/** 横幅实际使用的图标：优先 bannerIcon，回退到 title 的 icon */
const resolvedBannerIcon = computed<Component | undefined>(() => props.bannerIcon ?? props.icon)

/**
 * NModal preset="card" 时，:style 通过 $attrs 透传给 NCard 作为内联 style。
 * 必须用内联方式设置背景色：NModal 会 teleport 到 body，scoped 的 :deep(.n-card)
 * 编译成 [data-v-xxx] .n-card，teleport 后祖先无 data-v-xxx 属性，选择器失效。
 */
const cardStyle = computed(() => ({
  width: `${props.width}px`,
  maxWidth: '90vw',
  backgroundColor: 'var(--bg-sidebar)',
  border: '1px solid rgba(255, 255, 255, 0.1)',
  borderRadius: 'var(--radius-xl)',
  boxShadow: 'var(--shadow-lg)'
}))

function handleUpdateShow(v: boolean): void {
  emit('update:show', v)
  if (!v) emit('close')
}
</script>

<template>
  <NModal
    :show="show"
    @update:show="handleUpdateShow"
    preset="card"
    :style="cardStyle"
    :mask-closable="maskClosable"
    :close-on-esc="closeOnEsc"
    :closable="closable"
    :bordered="false"
    class="base-dialog"
  >
    <!-- 标题区：图标 + 疑问句 -->
    <template #header>
      <div class="base-dialog__header">
        <NIcon
          v-if="icon"
          :size="18"
          class="base-dialog__title-icon"
          :style="{ color: variantColor.icon }"
        >
          <component :is="icon" />
        </NIcon>
        <span class="base-dialog__title">{{ title }}</span>
      </div>
    </template>

    <!-- 正文区：横幅 + 信息卡片 + 自由内容 -->
    <div class="base-dialog__body">
      <!-- 横幅：左竖条 + 浅色背景，颜色按 variant -->
      <div
        v-if="banner"
        class="base-dialog__banner"
        :style="{
          borderLeftColor: variantColor.bar,
          backgroundColor: variantColor.bg
        }"
      >
        <NIcon
          v-if="resolvedBannerIcon"
          :size="14"
          class="base-dialog__banner-icon"
          :style="{ color: variantColor.icon }"
        >
          <component :is="resolvedBannerIcon" />
        </NIcon>
        <span>{{ banner }}</span>
      </div>

      <!-- 信息卡片区：浅灰背景 + 圆角 + 边框，包重要信息（路径/代码/选项） -->
      <div v-if="$slots.info" class="base-dialog__info-card">
        <slot name="info" />
      </div>

      <!-- 自由内容区：补充说明、提示文字等 -->
      <div v-if="$slots.default" class="base-dialog__content">
        <slot />
      </div>
    </div>

    <!-- 底部按钮区：调用方自行排布，约定主操作蓝在最右 -->
    <template #footer>
      <div class="base-dialog__footer">
        <slot name="footer" />
      </div>
    </template>
  </NModal>
</template>

<style scoped>
:deep(.n-modal__close) {
  color: var(--text-secondary);
  font-size: 18px;
}

:deep(.n-modal__close:hover) {
  color: var(--text-primary);
  background-color: var(--bg-hover);
}

.base-dialog__header {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
}

.base-dialog__title-icon {
  flex-shrink: 0;
}

.base-dialog__title {
  font-size: var(--font-size-lg);
  font-weight: 600;
  color: var(--text-primary);
  line-height: var(--line-height-tight);
}

.base-dialog__body {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
}

.base-dialog__banner {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  padding: var(--spacing-sm) var(--spacing-md);
  border-left: 3px solid;
  border-radius: var(--radius-sm);
  color: var(--text-primary);
  font-size: var(--font-size-sm);
  line-height: var(--line-height-normal);
}

.base-dialog__banner-icon {
  flex-shrink: 0;
}

.base-dialog__info-card {
  padding: var(--spacing-md);
  background-color: var(--bg-surface);
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
}

.base-dialog__content {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
  font-size: var(--font-size-sm);
  color: var(--text-tertiary);
  line-height: var(--line-height-normal);
}

.base-dialog__footer {
  display: flex;
  justify-content: flex-end;
  gap: var(--spacing-sm);
}
</style>
