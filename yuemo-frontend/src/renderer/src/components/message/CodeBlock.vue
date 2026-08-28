<!--
  代码块组件：显示语言标签 + 代码内容 + 复制按钮
  使用 Shiki 进行语法高亮（VSCode TextMate 语法，github-dark 主题）
-->
<script setup lang="ts">
import { ref, watch, onMounted, onUnmounted } from 'vue'
import { NButton, NIcon, NTooltip } from 'naive-ui'
import { CopyOutline, CheckmarkOutline } from '@vicons/ionicons5'
import { highlightCode } from '@renderer/utils/shiki-highlighter'
import { useCopy } from '@renderer/composables/useCopy'

const props = defineProps<{
  code: string
  language?: string
}>()

/** 复制状态（由 useCopy 统一管理） */
const { copiedKey, copy } = useCopy()

/** 高亮后的 HTML（Worker 异步返回前显示纯文本兜底，返回后替换） */
const highlightedHtml = ref<string>('')
/** 请求序号：防止乱序覆盖（代码快速变化时旧响应覆盖新代码） */
let requestSeq = 0

/** 触发一次异步高亮：先显示纯文本兜底，Worker 返回后替换 */
async function doHighlight(): Promise<void> {
  const seq = ++requestSeq
  const code = props.code
  const lang = props.language || 'plaintext'
  // 先显示纯文本兜底，避免旧高亮闪烁/错位
  highlightedHtml.value = `<pre class="shiki"><code>${escapeHtml(code)}</code></pre>`
  try {
    const html = await highlightCode(code, lang)
    // 仅当仍是本次最新的请求时才写入，丢弃过期响应
    if (seq === requestSeq) {
      highlightedHtml.value = html
    }
  } catch {
    // 高亮失败：保留纯文本兜底
  }
}

watch(
  () => [props.code, props.language],
  () => {
    void doHighlight()
  },
  { flush: 'post' }
)

onMounted(() => {
  void doHighlight()
})

onUnmounted(() => {
  // 组件卸载后，丢弃尚未完成的响应
  requestSeq++
})

/** 转义 HTML 特殊字符 */
function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

/** 复制代码到剪贴板 */
async function handleCopy(): Promise<void> {
  const ok = await copy('code', props.code)
  if (!ok) console.error('复制失败')
}
</script>

<template>
  <div class="code-block">
    <div class="code-header">
      <span class="code-lang">{{ language || 'text' }}</span>
      <NTooltip>
        <template #trigger>
          <NButton
            text
            size="tiny"
            class="copy-btn"
            @click="handleCopy"
          >
            <template #icon>
              <NIcon>
                <CheckmarkOutline v-if="copiedKey !== null" />
                <CopyOutline v-else />
              </NIcon>
            </template>
            {{ copiedKey !== null ? '已复制' : '复制' }}
          </NButton>
        </template>
        {{ copiedKey !== null ? '已复制到剪贴板' : '复制代码' }}
      </NTooltip>
    </div>
    <div class="code-content" v-html="highlightedHtml"></div>
  </div>
</template>

<style scoped>
.code-block {
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
  overflow: hidden;
  background-color: #1a1a1a;
  margin: 0;
}

.code-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--spacing-xs) var(--spacing-md);
  background-color: #252525;
  border-bottom: 1px solid var(--border-color);
  font-size: var(--font-size-sm);
}

.code-lang {
  color: var(--text-tertiary);
  text-transform: lowercase;
  font-family: 'JetBrains Mono', monospace;
}

.copy-btn {
  color: var(--text-secondary);
}

.copy-btn:hover {
  color: var(--color-primary);
}

.code-content {
  margin: 0;
  padding: var(--spacing-md);
  overflow-x: auto;
  font-family: 'JetBrains Mono', 'Fira Code', 'Consolas', monospace;
  font-size: var(--font-size-sm);
  line-height: 1.6;
}

/* Shiki 输出的 <pre> 背景透明，由 .code-block 提供统一背景色 */
.code-content :deep(.shiki) {
  background: transparent !important;
  margin: 0;
  padding: 0;
  font-family: inherit;
  font-size: inherit;
  line-height: inherit;
}

.code-content :deep(.shiki code) {
  font-family: inherit;
  font-size: inherit;
}
</style>
