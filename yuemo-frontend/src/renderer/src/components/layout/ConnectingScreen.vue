<!--
  服务器连接等待界面。
  前端启动时，在后端首次连接成功前显示此界面，阻止 AppLayout 初始化。
  支持内联修改后端地址，避免地址错误时用户无法操作。
-->
<script setup lang="ts">
import { ref } from 'vue'
import { NSpin, NInput, NButton, useMessage } from 'naive-ui'
import { useSettingsStore } from '@renderer/stores/settings'

const settingsStore = useSettingsStore()
const message = useMessage()

/** 内联编辑的后端地址输入值 */
const urlInput = ref(settingsStore.backendUrl)
/** 是否展开地址编辑区 */
const editing = ref(false)

/** 提交新地址并触发重连 */
function handleSaveUrl(): void {
  const trimmed = urlInput.value.trim()
  if (!trimmed) {
    message.warning('请输入后端地址')
    return
  }
  settingsStore.setBackendUrl(trimmed)
  editing.value = false
  message.success('地址已更新，正在重新连接...')
}

/** 退出软件：连接页无标题栏窗口控制按钮，需提供退出入口 */
function handleQuit(): void {
  window.electronAPI?.closeWindow?.()
}
</script>

<template>
  <div class="connecting-screen">
    <div class="connecting-content">
      <NSpin size="large" />
      <div class="connecting-text">正在连接服务器...</div>
      <div class="connecting-url">{{ settingsStore.backendUrl }}</div>

      <div v-if="!editing" class="edit-toggle" @click="editing = true">
        修改后端地址
      </div>

      <div v-else class="url-editor">
        <NInput
          v-model:value="urlInput"
          placeholder="http://127.0.0.1:8080"
          size="small"
          @keyup.enter="handleSaveUrl"
        />
        <NButton size="small" type="primary" @click="handleSaveUrl">保存</NButton>
        <NButton size="small" quaternary @click="editing = false">取消</NButton>
      </div>

      <NButton class="quit-btn" size="small" quaternary @click="handleQuit">
        退出软件
      </NButton>
    </div>
  </div>
</template>

<style scoped>
.connecting-screen {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100vh;
  width: 100vw;
  background-color: var(--bg-base);
}

.connecting-content {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 16px;
}

.connecting-text {
  font-size: 15px;
  color: var(--text-primary);
  margin-top: 8px;
}

.connecting-url {
  font-size: 13px;
  color: var(--text-tertiary);
  font-family: 'JetBrains Mono', 'Fira Code', monospace;
}

.edit-toggle {
  font-size: 12px;
  color: var(--color-primary);
  cursor: pointer;
  margin-top: 8px;
  user-select: none;
}

.edit-toggle:hover {
  color: var(--color-primary-hover);
}

.url-editor {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 8px;
}

.quit-btn {
  margin-top: 24px;
  color: var(--text-tertiary);
}
</style>
