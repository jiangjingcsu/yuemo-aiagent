<!--
  WebFetch 工具渲染组件 —— 网页抓取结果展示。

  - 副标题显示 url（可点击跳转）。
  - 元信息 badge：format / contentType / length（字符数）。
  - result 文本（completed/error 态）以 .ts-pre 显示，可折叠，分区头「内容」。
  - 仅 completed/error 态有 structured；pending/running 态隐藏详情。
-->
<script lang="ts">
export const toolNames = ['WebFetch']
</script>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { NIcon } from 'naive-ui'
import { ChevronDownOutline } from '@vicons/ionicons5'
import type { ToolPart } from '@renderer/types/part'
import type { WebFetchStructured } from '@renderer/types/tool-structured'
import { toolContentText } from '@renderer/utils/toolContent'
import ToolShell from './ToolShell.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), {
  compact: false
})

/** 结构化输出（仅 completed/error 态有，且 kind 校验通过才返回） */
const structured = computed<WebFetchStructured | null>(() => {
  if (props.tool.tool !== 'WebFetch') return null
  const s = props.tool.state
  if (s.status !== 'completed' && s.status !== 'error') return null
  const st = s.structured as WebFetchStructured | null | undefined
  if (!st || st.kind !== 'webfetch') return null
  return st
})

/** 副标题：优先 structured.url，回退 input.url */
const subtitle = computed(() => {
  if (structured.value?.url) return structured.value.url
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const u = (props.tool.input as Record<string, unknown> | null)?.url
  return typeof u === 'string' ? u : ''
})

/** result 文本（completed/error 态携带，作为抓取到的原始内容展示） */
const resultText = computed(() => {
  const s = props.tool.state
  if (s.status === 'completed') return toolContentText(s.content, s.structured)
  if (s.status === 'error') return s.error.message
  return ''
})

const hasDetails = computed(() => structured.value !== null || hasFallback.value || hasInput.value)

/** 兜底输出：structured=null 时（如抓取失败），从 content/error 重建文本 */
const { fallbackText, hasFallback, hasInput } = useToolFallback(() => props.tool)

/** 内容分区折叠状态：默认展开，避免用户每次都需要点一下 */
const contentCollapsed = ref(false)
function toggleContent(): void {
  contentCollapsed.value = !contentCollapsed.value
}
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="structured" class="ts-section">
      <!-- 元信息 badge 行：filter / format / contentType / length -->
      <div class="ts-section-body">
        <div class="ts-meta">
          <span v-if="structured.filter && structured.filter !== 'none'" class="ts-meta-item is-warn">
            已过滤·{{ structured.filter }}
          </span>
          <span v-if="structured.format" class="ts-meta-item">{{ structured.format }}</span>
          <span v-if="structured.contentType" class="ts-meta-item">{{ structured.contentType }}</span>
          <span v-if="structured.length > 0" class="ts-meta-item">{{ structured.length }} 字符</span>
        </div>
        <!-- 内容分区（可折叠）：仅在有 result 文本时渲染 -->
        <div v-if="resultText" style="margin-top: 6px">
          <div class="ts-section-head" @click="toggleContent">
            <span class="ts-section-label">内容</span>
            <NIcon :size="9" class="ts-section-toggle" :class="{ 'is-collapsed': contentCollapsed }">
              <ChevronDownOutline />
            </NIcon>
          </div>
          <div v-show="!contentCollapsed" class="ts-section-body">
            <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ resultText }}</pre>
          </div>
        </div>
      </div>
    </div>
    <!-- 兜底：structured=null 但有错误/输出文本时显示（如抓取失败等后端错误兜底场景） -->
    <div v-else-if="hasFallback" class="ts-section-body">
      <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ fallbackText }}</pre>
    </div>
  </ToolShell>
</template>
