<!--
  关于视图：项目信息 + 技术栈 + 快捷键
-->
<script setup lang="ts">
import { computed } from 'vue'
import { NCard, NTag, NSpace, NDivider } from 'naive-ui'
import { keycapLabels } from '@renderer/shortcuts/normalizer'
import { effectiveDefinitions } from '@renderer/shortcuts/registry'

/** 技术栈列表 */
const techStack = [
  'Electron 31',
  'Vue 3',
  'TypeScript',
  'Pinia',
  'Vue Router',
  'Naive UI',
  'electron-vite',
  'EventSource (原生 SSE)',
  'markdown-it',
  'highlight.js'
]

/** 快捷键列表（注册表单一真相源，新增命令自动出现；固定行为同样在注册表中以只读展示） */
const shortcuts = computed(() =>
  effectiveDefinitions().map((d) => ({
    key: keycapLabels(d.keys).join(' + '),
    desc: d.title
  }))
)
</script>

<template>
  <div class="about-view">
    <div class="about-container">
      <NCard title="关于" class="about-card">
        <div class="about-header">
          <div class="app-logo">✦</div>
          <div class="app-info">
            <h2 class="app-name">Yuemo AI Agent</h2>
            <p class="app-version">v0.1.0</p>
          </div>
        </div>
        <p class="app-desc">
          AI Coding Agent 桌面客户端，对标 Claude Code 体验。
          对接本地 Spring Boot 后端，支持 6 种 SSE 事件实时流式展示。
        </p>
      </NCard>

      <NCard title="技术栈" class="about-card">
        <NSpace>
          <NTag v-for="tech in techStack" :key="tech" :bordered="false">
            {{ tech }}
          </NTag>
        </NSpace>
      </NCard>

      <NCard title="快捷键" class="about-card">
        <div class="shortcuts-list">
          <div v-for="s in shortcuts" :key="s.key" class="shortcut-item">
            <NTag :bordered="false" type="info">{{ s.key }}</NTag>
            <span class="shortcut-desc">{{ s.desc }}</span>
          </div>
        </div>
      </NCard>

      <NDivider />
      <p class="footer-text text-secondary text-sm">
        后端地址：http://127.0.0.1:8080 · 单进程桌面端
      </p>
    </div>
  </div>
</template>

<style scoped>
.about-view {
  height: 100%;
  overflow-y: auto;
  padding: var(--spacing-lg);
}

.about-container {
  max-width: 600px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: var(--spacing-lg);
}

.about-card {
  background-color: var(--bg-elevated);
}

.about-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-md);
  margin-bottom: var(--spacing-md);
}

.app-logo {
  font-size: 40px;
  color: var(--color-primary);
}

.app-info {
  display: flex;
  flex-direction: column;
}

.app-name {
  margin: 0;
  font-size: var(--font-size-xl);
  font-weight: 600;
}

.app-version {
  margin: 0;
  color: var(--text-tertiary);
  font-size: var(--font-size-sm);
}

.app-desc {
  color: var(--text-secondary);
  line-height: 1.6;
  margin: 0;
}

.shortcuts-list {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-sm);
}

.shortcut-item {
  display: flex;
  align-items: center;
  gap: var(--spacing-md);
}

.shortcut-desc {
  color: var(--text-secondary);
}

.footer-text {
  text-align: center;
}
</style>
