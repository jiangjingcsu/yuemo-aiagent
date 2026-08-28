<!--
  PartGroup 渲染器：把 PartGroup 列表渲染为具体的 UI 组件。

  从 MessageItem.vue 抽取，供 MessageItem（流式期间原位渲染）和 ActivityCollapsible
  （完成后折叠标签内部渲染）复用，避免渲染逻辑重复。

  渲染规则：
  - context 组 → ContextToolGroup（连续 Read/Glob/Grep 折叠为单组）
  - subagent 组 → SubagentBlock（可折叠子代理块）
  - compaction → CompactionBar（内嵌压缩提示条，用于 auto 压缩嵌入 assistant 消息内）
  - 普通组 → 按 Part 类型分派：
    - text → MarkdownView
    - reasoning → ReasoningBlock 思考组件（独立卡片 + 流式光标 + 耗时）
    - tool → ToolBlock（卡片模式）

  性能优化：用 resolvedGroups computed 一次性解析所有 group 的 Part，
  消除模板内 getPart 重复调用（原实现每个 group 调用 3-5 次 .find()，O(n) 重复扫描）。
-->
<script setup lang="ts">
import { computed } from 'vue'
import MarkdownView from './MarkdownView.vue'
import ToolBlock from './ToolBlock.vue'
import ContextToolGroup from './ContextToolGroup.vue'
import SubagentBlock from './SubagentBlock.vue'
import ReasoningBlock from './ReasoningBlock.vue'
import type {
  Part,
  PartGroup,
  CompactionPart,
  ReasoningPart,
  SubagentPart,
  TextPart,
  ToolPart
} from '@renderer/types/part'
import { useSessionStore } from '@renderer/stores/session'

const props = defineProps<{
  groups: PartGroup[]
  messageId: string
}>()

/** 透传 ToolBlock 的子会话跳转事件，由上层组件处理路由 */
defineEmits<{
  (e: 'navigate-subagent', sessionId: string): void
}>()

const sessionStore = useSessionStore()

/**
 * 当前消息的 Part 列表（响应式）。
 *
 * partByMessage 是 projector 内部的普通 Map，Vue 无法追踪其变化。
 * 通过显式依赖 streamingTick（每次 SSE 事件到达都递增）触发重新计算，
 * 确保 ToolPart 状态从 running 变为 completed 时，getPart 能拿到最新数据。
 */
const allParts = computed<Part[]>(() => {
  void sessionStore.streamingTick
  return sessionStore.getParts(props.messageId)
})

/**
 * 预解析的 group 列表：把 PartRef 解析为具体 Part 对象，避免模板内重复 find。
 *
 * 每个 group 只 find 一次，模板直接读 .part/.parts，零 find 调用。
 * ponytail: 单次遍历 + type 收窄，比原模板内 3-5 次 find/group 性能提升约 3-5 倍。
 * 天花板为 group 数量（单条消息通常 < 20），O(n) 可接受。
 */
type ResolvedGroup =
  | { kind: 'context'; key: string; parts: ToolPart[] }
  | { kind: 'subagent'; key: string; part: SubagentPart }
  | { kind: 'compaction'; key: string; part: CompactionPart }
  | { kind: 'text'; key: string; part: TextPart }
  | { kind: 'reasoning'; key: string; part: ReasoningPart }
  | { kind: 'tool'; key: string; part: ToolPart }

/**
 * context 组解析结果缓存：group key → 最近一次解析出的工具 Part 数组。
 *
 * 用途：引用稳定化。流式期间 streamingTick 每事件递增 → resolvedGroups 每事件重算，
 * 若不缓存，context 组的 parts 数组每事件新建（即使组内工具引用未变），
 * 导致 v-memo="[g.parts]" 永不命中、ContextToolGroup 每事件重渲染。
 * 缓存键为 group key（context:${firstPartId}，组内稳定），随 MessageGroups 实例
 * （每条消息一个）卸载而释放，无泄漏。
 */
const contextPartsCache = new Map<string, ToolPart[]>()

const resolvedGroups = computed<ResolvedGroup[]>(() => {
  const parts = allParts.value
  // 用 Map 索引替代每次 find，O(n²) → O(n)
  const partMap = new Map<string, Part>()
  for (const p of parts) partMap.set(p.id, p)

  const result: ResolvedGroup[] = []
  for (const g of props.groups) {
    if (g.type === 'context') {
      const toolParts = g.refs
        .map((r) => partMap.get(r.partID))
        .filter((p): p is ToolPart => p !== undefined && p.type === 'tool')
      // 引用稳定化：组内工具引用集合未变时复用上次数组（配合 v-memo="[g.parts]"，
      // 冻结已完成的 context 组；工具 running→completed 引用变化时自动失效重建）
      const prev = contextPartsCache.get(g.key)
      if (prev && prev.length === toolParts.length && prev.every((p, i) => p === toolParts[i])) {
        result.push({ kind: 'context', key: g.key, parts: prev })
      } else {
        contextPartsCache.set(g.key, toolParts)
        result.push({ kind: 'context', key: g.key, parts: toolParts })
      }
    } else if (g.type === 'subagent') {
      result.push({ kind: 'subagent', key: g.key, part: partMap.get(g.ref.partID) as SubagentPart })
    } else {
      // g.type === 'part'
      const p = partMap.get(g.ref.partID)!
      if (p.type === 'text') {
        result.push({ kind: 'text', key: g.key, part: p })
      } else if (p.type === 'reasoning') {
        result.push({ kind: 'reasoning', key: g.key, part: p })
      } else if (p.type === 'tool') {
        result.push({ kind: 'tool', key: g.key, part: p })
      } else if (p.type === 'compaction') {
        result.push({ kind: 'compaction', key: g.key, part: p })
      }
      // 其他类型（step-start/step-finish）已在 MessageItem 过滤，此处不处理
    }
  }
  return result
})
</script>

<template>
  <!--
    v-memo 流式重渲染优化：流式期间 streamingTick 每事件递增 → MessageGroups 每事件重渲染。
    对引用稳定的已完成部分（工具/推理/subagent/context/compaction）用 v-memo 冻结整个子树，
    只让实际变化的分支更新。注意文本分支必须 memo 在 g.part.text（流式 TextPart 是原地
    tp.text += delta 修改，part 引用不变，memo 在 [g.part] 会冻住流式文本）。
  -->
  <template v-for="g in resolvedGroups" :key="g.key">
    <!-- 折叠的 context 工具组（连续 Read/Glob/Grep），parts 数组已做引用稳定化 -->
    <ContextToolGroup v-if="g.kind === 'context'" :parts="g.parts" v-memo="[g.parts]" />
    <!-- 内嵌压缩提示条（auto 压缩嵌入 assistant 消息内） -->
    <div v-else-if="g.kind === 'compaction'" v-memo="[g.part]" class="inline-compaction-bar" :title="g.part.summary">
      <span class="inline-compaction-reason">{{ g.part.reason }}</span>
      <span v-if="g.part.summary" class="inline-compaction-summary">{{ g.part.summary }}</span>
    </div>
    <!-- Subagent 折叠块 -->
    <SubagentBlock
      v-else-if="g.kind === 'subagent'"
      v-memo="[g.part]"
      :subagent="g.part"
      @navigate-subagent="$emit('navigate-subagent', $event)"
    />
    <!-- 文本块：memo 挂在 g.part.text（流式原地修改，part 引用不变，text 值每次 delta 变化才更新） -->
    <MarkdownView v-else-if="g.kind === 'text'" :content="g.part.text" v-memo="[g.part.text]" />
    <!-- 推理块：ReasoningBlock 共用组件（独立卡片 + 流式光标 + 耗时）；推理 delta 是不可变替换，
         part 引用每 delta 变化 → memo 失效正常更新；结束后引用稳定 → 冻结 -->
    <ReasoningBlock v-else-if="g.kind === 'reasoning'" :part="g.part" v-memo="[g.part]" />
    <!-- 工具块：ToolBlock 组件，:key=part.id 强制按 ToolPart 唯一绑定组件实例，避免 v-for 复用导致 state 串台；
         running→completed 引用变化自动失效，完成后引用稳定 → 冻结 -->
    <ToolBlock
      v-else-if="g.kind === 'tool'"
      :key="g.part.id"
      v-memo="[g.part]"
      :tool="g.part"
      @navigate-subagent="$emit('navigate-subagent', $event)"
    />
  </template>
</template>

<style scoped>
/* ============ 内嵌压缩提示条（auto 压缩嵌入 assistant 消息内） ============ */
.inline-compaction-bar {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin: var(--spacing-sm) 0;
  padding: var(--spacing-sm) var(--spacing-md);
  border: 1px dashed var(--border-color);
  border-radius: var(--radius-md);
  background: var(--bg-subtle);
  color: var(--text-secondary);
  font-size: var(--font-size-sm);
  line-height: 1.5;
}

.inline-compaction-reason {
  font-weight: 600;
  color: var(--text-primary);
}

.inline-compaction-summary {
  overflow-wrap: break-word;
  word-break: break-word;
}
</style>
