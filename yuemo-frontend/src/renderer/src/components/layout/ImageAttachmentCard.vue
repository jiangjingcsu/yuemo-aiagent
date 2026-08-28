<!--
  图片附件卡片：
  - 左侧：缩略图（40x40）
  - 右侧：文件名 + 格式·大小 + 上传状态
  - 右上角：删除按钮
  - 上传中：缩略图上叠加 spinner
  - 上传失败：缩略图上叠加错误图标 + 错误提示
-->
<script setup lang="ts">
import { computed } from 'vue'
import { NIcon } from 'naive-ui'
import { CloseOutline, CloudUploadOutline, AlertCircleOutline } from '@vicons/ionicons5'
import { formatFileSize } from '@renderer/utils/format'

/** 图片附件上传状态 */
export type ImageAttachmentStatus = 'uploading' | 'uploaded' | 'error'

export interface ImageAttachment {
  id: string
  file: File
  /** 本地预览 URL（URL.createObjectURL 生成，删除时需 revoke） */
  thumbnailUrl: string
  name: string
  format: string
  size: number
  /** 上传状态：uploading=上传中，uploaded=已上传成功，error=上传失败 */
  status: ImageAttachmentStatus
  /** 上传成功后的公网直链 URL（status=uploaded 时非空） */
  remoteUrl?: string
  /** base64 编码的图片数据（data URL 格式），仅 delivery=base64 时设置；
   *  此时 remoteUrl 同步填充 data URL 供乐观预览 */
  base64Data?: string
  /** 上传失败时的错误信息（status=error 时非空） */
  error?: string
}

const props = defineProps<{
  attachment: ImageAttachment
}>()

const emit = defineEmits<{
  remove: [id: string]
}>()

/** 状态文本（显示在 meta 行） */
const statusText = computed(() => {
  switch (props.attachment.status) {
    case 'uploading':
      return '上传中...'
    case 'error':
      return props.attachment.error ?? '上传失败'
    default:
      return `${props.attachment.format.toUpperCase()} · ${formatFileSize(props.attachment.size)}`
  }
})

function handleRemove(id: string): void {
  emit('remove', id)
}
</script>

<template>
  <div class="image-attachment-card" :class="`status-${attachment.status}`">
    <div class="thumbnail-wrapper">
      <img class="attachment-thumbnail" :src="attachment.thumbnailUrl" :alt="attachment.name" />
      <!-- 上传中遮罩 + spinner -->
      <div v-if="attachment.status === 'uploading'" class="thumbnail-overlay">
        <NIcon :size="18" class="spin-icon"><CloudUploadOutline /></NIcon>
      </div>
      <!-- 上传失败遮罩 + 错误图标 -->
      <div v-else-if="attachment.status === 'error'" class="thumbnail-overlay error-overlay">
        <NIcon :size="18"><AlertCircleOutline /></NIcon>
      </div>
    </div>
    <div class="attachment-info">
      <div class="attachment-name" :title="attachment.name">{{ attachment.name }}</div>
      <div class="attachment-meta" :class="{ 'meta-error': attachment.status === 'error' }">
        {{ statusText }}
      </div>
    </div>
    <button class="attachment-remove" @click="handleRemove(attachment.id)" aria-label="移除图片">
      <NIcon :size="14"><CloseOutline /></NIcon>
    </button>
  </div>
</template>

<style scoped>
.image-attachment-card {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px 8px 8px;
  background-color: rgba(255, 255, 255, 0.06);
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 12px;
  position: relative;
  width: 200px;
  transition: all 0.15s ease;
}

[data-theme='light'] .image-attachment-card {
  background-color: rgba(0, 0, 0, 0.04);
  border-color: rgba(0, 0, 0, 0.08);
}

.image-attachment-card:hover {
  background-color: rgba(255, 255, 255, 0.1);
}

[data-theme='light'] .image-attachment-card:hover {
  background-color: rgba(0, 0, 0, 0.06);
}

/* 上传失败态：红色边框提示 */
.image-attachment-card.status-error {
  border-color: rgba(239, 68, 68, 0.5);
}

.thumbnail-wrapper {
  position: relative;
  width: 40px;
  height: 40px;
  flex-shrink: 0;
}

.attachment-thumbnail {
  width: 40px;
  height: 40px;
  object-fit: cover;
  border-radius: 8px;
  background-color: rgba(0, 0, 0, 0.2);
}

[data-theme='light'] .attachment-thumbnail {
  background-color: rgba(0, 0, 0, 0.06);
}

/* 缩略图遮罩（上传中/失败时显示） */
.thumbnail-overlay {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 8px;
  background-color: rgba(0, 0, 0, 0.55);
  color: rgba(255, 255, 255, 0.9);
}

.thumbnail-overlay.error-overlay {
  background-color: rgba(239, 68, 68, 0.65);
  color: white;
}

/* 上传中图标旋转动画 */
.spin-icon {
  animation: spin 1.1s linear infinite;
}

@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.attachment-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  flex: 1;
}

.attachment-name {
  font-size: 14px;
  font-weight: 500;
  color: #e5e5e5;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  line-height: 1.3;
}

[data-theme='light'] .attachment-name {
  color: #171717;
}

.attachment-meta {
  font-size: 12px;
  color: #737373;
  line-height: 1.3;
}

[data-theme='light'] .attachment-meta {
  color: #737373;
}

/* 上传失败时 meta 文本变红 */
.attachment-meta.meta-error {
  color: #ef4444;
}

.attachment-remove {
  position: absolute;
  top: 4px;
  right: 4px;
  width: 20px;
  height: 20px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  border: none;
  background-color: rgba(0, 0, 0, 0.5);
  color: rgba(255, 255, 255, 0.9);
  cursor: pointer;
  opacity: 0;
  transition: all 0.15s ease;
  padding: 0;
}

.image-attachment-card:hover .attachment-remove {
  opacity: 1;
}

.attachment-remove:hover {
  background-color: rgba(239, 68, 68, 0.9);
  color: white;
}
</style>
