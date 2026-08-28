<!--
  Shell 工具组件（Bash/PowerShell）—— 渲染命令执行的结构化输出。
  通过 ToolShell 容器统一 header，slot 内分区显示 stdout/stderr，保留原折叠状态。

  兜底机制（与其他特化组件一致）：失败路径后端不携带 structured（ToolExecutionResult.failure 短路），
  走 useToolFallback 从 content/error.message 重建文本，确保错误信息（如 workdir 无效、超时、
  bash/pwsh 未安装等）能展开查看；成功但 stdout/stderr 均空时（如 cd/mkdir 等无输出命令），
  content 中后端写入的 "(no output)\n\nCommand exited with code N." 也能展示。
-->
<script lang="ts">
export const toolNames = ['Bash', 'PowerShell']
</script>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { NIcon } from 'naive-ui'
import { ChevronDownOutline } from '@vicons/ionicons5'
import type { ToolPart } from '@renderer/types/part'
import type { ShellOutput } from '@renderer/types/tool-structured'
import ToolShell from './ToolShell.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), {
  compact: false
})

/** 副标题：input.command 截断 80 字符 */
const subtitle = computed(() => {
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const input = (props.tool.input ?? {}) as Record<string, unknown>
  return ((input.command as string) ?? '').slice(0, 80)
})

/** Shell 结构化输出（completed/error/running 态可读，需 kind='shell'） */
const shellOutput = computed<ShellOutput | null>(() => {
  const s = props.tool.state
  if (s.status !== 'completed' && s.status !== 'error' && s.status !== 'running') return null
  const structured = s.structured as ShellOutput | null | undefined
  if (!structured || structured.kind !== 'shell') return null
  return structured
})

/** 退出码 badge：超时显示 TIMEOUT，否则 exit N（非零为错误） */
const exitBadge = computed<{ text: string; isError: boolean } | null>(() => {
  const o = shellOutput.value
  if (!o) return null
  if (o.timedOut) return { text: 'TIMEOUT', isError: true }
  if (o.exitCode === null || o.exitCode === undefined) return null
  return { text: `exit ${o.exitCode}`, isError: o.exitCode !== 0 }
})

/** 是否有可展示内容：structured 非空且 stdout/stderr 非空，或 fallback 文本非空，或有 input */
const hasDetails = computed(() => {
  const o = shellOutput.value
  if (o !== null && (o.stdout.length > 0 || o.stderr.length > 0)) return true
  return hasFallback.value || hasInput.value
})

/** stdout/stderr 折叠状态（默认展开） */
const stdoutCollapsed = ref(false)
const stderrCollapsed = ref(false)
function toggleStdout(): void { stdoutCollapsed.value = !stdoutCollapsed.value }
function toggleStderr(): void { stderrCollapsed.value = !stderrCollapsed.value }

/** 兜底输出：structured=null 时（如 workdir 无效/超时/进程启动失败），从 content/error 重建文本 */
const { fallbackText, hasFallback, hasInput } = useToolFallback(() => props.tool)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :exit-badge="exitBadge" :has-details="hasDetails">
    <!-- stdout/stderr 分区：structured 非空且至少一方有内容时渲染（用 template 包裹避免 v-else-if 串到 stderr 上） -->
    <template v-if="shellOutput && (shellOutput.stdout || shellOutput.stderr)">
      <!-- stdout 分区 -->
      <div v-if="shellOutput.stdout" class="ts-section">
        <div class="ts-section-head" @click="toggleStdout">
          <span class="ts-section-label">stdout</span>
          <span v-if="shellOutput.stdoutTruncated" class="ts-truncated" title="输出超过 1MB 上限被截断">⋯ 已截断</span>
          <NIcon :size="9" class="ts-section-toggle" :class="{ 'is-collapsed': stdoutCollapsed }">
            <ChevronDownOutline />
          </NIcon>
        </div>
        <div v-show="!stdoutCollapsed" class="ts-section-body">
          <pre class="ts-pre">{{ shellOutput.stdout }}</pre>
        </div>
      </div>
      <!-- stderr 分区（红色，默认展开） -->
      <div v-if="shellOutput.stderr" class="ts-section">
        <div class="ts-section-head" @click="toggleStderr">
          <span class="ts-section-label">stderr</span>
          <span v-if="shellOutput.stderrTruncated" class="ts-truncated" title="输出超过 1MB 上限被截断">⋯ 已截断</span>
          <NIcon :size="9" class="ts-section-toggle" :class="{ 'is-collapsed': stderrCollapsed }">
            <ChevronDownOutline />
          </NIcon>
        </div>
        <div v-show="!stderrCollapsed" class="ts-section-body">
          <pre class="ts-pre is-error">{{ shellOutput.stderr }}</pre>
        </div>
      </div>
    </template>
    <!-- 兜底：structured=null 但有错误/输出文本时显示（如 workdir 无效/超时/进程启动失败等后端失败兜底场景） -->
    <div v-else-if="hasFallback" class="ts-section-body">
      <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ fallbackText }}</pre>
    </div>
  </ToolShell>
</template>
