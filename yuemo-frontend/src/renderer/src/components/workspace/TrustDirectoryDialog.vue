<!--
  信任目录确认弹框
  - 用户选择新目录时弹出，询问是否信任该目录
  - 信任后该目录下的文件可被 AI 工具读写
  - 居中布局：标题 + 路径高亮（稍大加粗）+ 说明文字 + 垂直按钮
-->
<script setup lang="ts">
import { computed } from 'vue'
import { NModal, NButton } from 'naive-ui'
import { useWorkspaceStore } from '@renderer/stores/workspace'

const workspaceStore = useWorkspaceStore()

const show = computed({
  get: () => workspaceStore.pendingTrustCwd !== null,
  set: (val: boolean) => {
    if (!val) workspaceStore.cancelTrust()
  }
})

const pendingPath = computed(() => workspaceStore.pendingTrustCwd || '')

/**
 * NModal preset="card" 时，:style 通过 $attrs 透传给 NCard 作为内联 style。
 * 必须用内联方式设置背景色：NModal 会 teleport 到 body，scoped 的 :deep(.n-card)
 * 编译成 [data-v-xxx] .n-card，teleport 后祖先无 data-v-xxx 属性，选择器失效。
 */
const cardStyle = {
  width: '520px',
  maxWidth: '90vw',
  backgroundColor: 'var(--bg-sidebar)',
  border: '1px solid rgba(255, 255, 255, 0.1)',
  borderRadius: 'var(--radius-xl)',
  boxShadow: 'var(--shadow-lg)'
}

function handleConfirm(): void {
  workspaceStore.confirmTrust()
}

function handleCancel(): void {
  workspaceStore.cancelTrust()
}
</script>

<template>
  <NModal
    :show="show"
    @update:show="(val: boolean) => { if (!val) handleCancel() }"
    :mask-closable="false"
    :close-on-esc="true"
    :closable="true"
    :bordered="false"
    preset="card"
    class="trust-dialog"
    :style="cardStyle"
  >
    <div class="trust-dialog__content">
      <h2 class="trust-dialog__title">
        允许 AI 修改<br />
        <span class="trust-dialog__path">"{{ pendingPath }}"</span>中的<br />
        文件吗？
      </h2>

      <p class="trust-dialog__desc">
        这将包括所有文件和子文件夹。AI 可以执行、读取、编辑和永久删除文件，并可能与其连接的第三方工具共享文件内容。请注意敏感信息的安全。
      </p>
    </div>

    <template #footer>
      <div class="trust-dialog__footer">
        <NButton class="trust-btn trust-btn--primary" type="primary" :bordered="false" @click="handleConfirm">
          允许
        </NButton>
        <NButton class="trust-btn trust-btn--ghost" :bordered="false" @click="handleCancel">
          取消
        </NButton>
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

.trust-dialog__content {
  text-align: center;
  padding: var(--spacing-md) 0;
}

.trust-dialog__title {
  margin: 0 0 var(--spacing-md);
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
  line-height: var(--line-height-normal);
}

.trust-dialog__path {
  font-size: var(--font-size-lg);
  font-weight: 600;
  color: var(--text-primary);
  word-break: break-all;
}

.trust-dialog__desc {
  margin: 0;
  font-size: var(--font-size-sm);
  color: var(--text-tertiary);
  line-height: var(--line-height-normal);
}

.trust-dialog__footer {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-sm);
}

:deep(.trust-btn.n-button) {
  width: 100%;
  font-size: var(--font-size-sm);
  border-radius: var(--radius-md);
  transition: all var(--transition-fast);
}

:deep(.trust-btn--ghost.n-button) {
  background-color: rgba(255, 255, 255, 0.06) !important;
  color: var(--text-secondary) !important;
}

:deep(.trust-btn--ghost.n-button:hover) {
  background-color: rgba(255, 255, 255, 0.1) !important;
  color: var(--text-primary) !important;
}

:deep(.trust-btn--ghost.n-button .n-button__content) {
  color: inherit;
}
</style>
