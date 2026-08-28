<!--
  Workflow 工具渲染组件 —— 工作流编排结果 + 后台运行实时进度展示。

  静态部分：后端 WorkflowTool 返回 run_id + scriptPath + name（后台已启动），用 .ts-pre 显示完整
  result 文本，并从文本中解析出 run_id 用 .ts-meta-item badge 高亮。
  实时部分：从 session store 的 workflowRuns（SSE Workflow* 事件驱动）按 runId 读取进度，
  运行中展示 phases/agents 折叠视图，终结后展示状态文案。
  - subtitle：input.title 或 input.name 或 input.description（后端 description/title 已废弃但兼容展示）
-->
<script lang="ts">
export const toolNames = ['Workflow']
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { ToolPart } from '@renderer/types/part'
import { toolContentText } from '@renderer/utils/toolContent'
import { useSessionStore, type WorkflowRunProgress } from '@renderer/stores/session'
import ToolShell from './ToolShell.vue'
import { useToolFallback } from './useToolFallback'

const props = withDefaults(defineProps<{ tool: ToolPart; compact?: boolean }>(), {
  compact: false
})

const sessionStore = useSessionStore()

/**
 * 副标题：按 title → name → description 顺序取首个非空字符串。
 * 后端 description/title 字段虽已废弃（Ignored），但兼容展示以覆盖历史调用。
 */
const subtitle = computed(() => {
  const s = props.tool.state
  if (s.status === 'pending') return ''
  const input = (props.tool.input ?? {}) as Record<string, unknown>
  for (const key of ['title', 'name', 'description'] as const) {
    const v = input[key]
    if (typeof v === 'string' && v.length > 0) return v
  }
  return ''
})

/** 结果文本：completed 取 result；error 取错误信息；running 取流式累积文本 */
const resultText = computed(() => {
  const s = props.tool.state
  if (s.status === 'completed') return toolContentText(s.content, s.structured)
  if (s.status === 'error') return s.error.message
  if (s.status === 'running') {
    return toolContentText(s.content, s.structured)
  }
  return ''
})

/**
 * 从 result 文本解析 run_id（形如 wf_xxxxxxxxxxxx）。
 * 后端输出格式为 "- run_id: {runId}"，用非贪婪正则提取首个匹配。
 */
const taskId = computed<string | null>(() => {
  const text = resultText.value
  if (!text) return null
  const match = /run_id:\s*(wf_[a-z0-9-]+)/.exec(text)
  return match ? match[1] : null
})

/** runId：优先从结构化结果读取（WorkflowOutput.runId），兜底解析文本。 */
const runId = computed<string | null>(() => {
  const s = props.tool.state
  // pending 态无 structured，窄化后安全读取
  const structured = s && 'structured' in s ? (s as { structured?: unknown }).structured : undefined
  if (structured && typeof structured === 'object' && 'runId' in structured) {
    const rid = (structured as { runId?: unknown }).runId
    if (typeof rid === 'string' && rid) return rid
  }
  return taskId.value
})

/** 实时进度（来自 session store 的 workflowRuns，SSE 事件驱动响应式）。 */
const progress = computed<WorkflowRunProgress | null>(() => {
  const id = runId.value
  if (!id) return null
  return sessionStore.currentWorkflowRuns[id] ?? null
})

/** 运行中 or 已终结。 */
const isRunning = computed(() => progress.value?.status === 'running')

/** 终态文案。 */
const statusText = computed(() => {
  const p = progress.value
  if (!p) return ''
  if (p.status === 'completed') return '✓ 已完成'
  if (p.status === 'failed') return `✗ 失败${p.error ? `：${p.error}` : ''}`
  if (p.status === 'killed') return '■ 已停止'
  return `运行中（${p.agents.filter((a) => a.status === 'done').length}/${p.agents.length} 个子代理完成）`
})

/** 运行中的子代理。 */
const runningAgents = computed(() =>
  (progress.value?.agents ?? []).filter((a) => a.status === 'running')
)

const { hasInput } = useToolFallback(() => props.tool)
const hasDetails = computed(() => !!resultText.value || hasInput.value || !!progress.value)
</script>

<template>
  <ToolShell :tool="tool" :compact="compact" :subtitle="subtitle" :has-details="hasDetails">
    <div v-if="hasDetails" class="ts-section">
      <div class="ts-section-head is-static">
        <span class="ts-section-label">运行状态</span>
        <!-- 运行中 / 终态状态标签 -->
        <span v-if="progress" class="ts-badge" :class="isRunning ? 'is-running' : 'is-done'">
          {{ statusText }}
        </span>
      </div>
      <div class="ts-section-body">
        <!-- run_id badge：高亮显示本次工作流运行 ID -->
        <div v-if="taskId" class="ts-meta">
          <span class="ts-meta-item">{{ taskId }}</span>
        </div>

        <!-- 阶段进度：phase 列表，当前 phase 高亮 -->
        <div v-if="progress && progress.phases.length > 0" class="ts-flow">
          <span
            v-for="ph in progress.phases"
            :key="ph.title"
            class="ts-flow-item"
            :class="{
              'is-current': !ph.done && ph.title === progress.currentPhase,
              'is-done': ph.done
            }"
          >{{ ph.title }}</span>
        </div>

        <!-- 运行中的子代理列表 -->
        <div v-if="runningAgents.length > 0" class="ts-agent-list">
          <div v-for="a in runningAgents" :key="a.agentId" class="ts-agent">
            <span class="ts-agent-dot"></span>
            <span class="ts-agent-label">{{ a.label ?? `agent #${a.agentId}` }}</span>
            <span v-if="a.tokenCount > 0 || a.toolCount > 0" class="ts-agent-metrics">
              {{ a.tokenCount }} tok · {{ a.toolCount }} tools
            </span>
          </div>
        </div>

        <pre class="ts-pre" :class="{ 'is-error': tool.state.status === 'error' }">{{ resultText }}</pre>
      </div>
    </div>
  </ToolShell>
</template>

<style scoped>
.ts-badge {
  font-size: 12px;
  font-weight: 600;
  padding: 1px 8px;
  border-radius: 999px;
  margin-left: 8px;
  white-space: nowrap;
}
.ts-badge.is-running {
  color: var(--ts-accent, #4c8bf5);
  background: color-mix(in srgb, var(--ts-accent, #4c8bf5) 14%, transparent);
}
.ts-badge.is-done {
  color: var(--ts-success, #2e9e5b);
  background: color-mix(in srgb, var(--ts-success, #2e9e5b) 14%, transparent);
}
.ts-flow {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 4px 0 8px;
}
.ts-flow-item {
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 6px;
  background: var(--ts-bg-muted, rgba(127, 127, 127, 0.12));
  color: var(--ts-text-muted, #888);
}
.ts-flow-item.is-current {
  color: var(--ts-accent, #4c8bf5);
  background: color-mix(in srgb, var(--ts-accent, #4c8bf5) 14%, transparent);
}
.ts-flow-item.is-done {
  color: var(--ts-success, #2e9e5b);
}
.ts-agent-list {
  margin: 4px 0 8px;
}
.ts-agent {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  padding: 2px 0;
}
.ts-agent-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--ts-accent, #4c8bf5);
  animation: ts-pulse 1.2s ease-in-out infinite;
}
.ts-agent-label {
  color: var(--ts-text, #ddd);
}
.ts-agent-metrics {
  color: var(--ts-text-muted, #888);
  margin-left: auto;
}
@keyframes ts-pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.35; }
}
</style>
