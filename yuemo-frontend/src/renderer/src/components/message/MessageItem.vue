<!--
  单条消息组件：支持 3 种 SessionMessage 变体的渲染。

  - user: 微信风格右侧气泡（无头像），悬停显示操作栏（时间/复制/删除/重发）
  - assistant: 左侧头像 + 名字，内容恒定组件树渲染（ActivityCollapsible 全程挂载）
    - 流式中/纯文本消息：ActivityCollapsible bare 裸模式原位展开渲染全部 PartGroup
    - 完成后：切换为耗时折叠标签（包裹除最后一个 TextPart 外的所有内容），
      外部只保留 mainagent 最终输出文本（最后一个 TextPart）
    - 两种形态共用同一棵树，切换时组件实例复用不卸载（避免 hover 中的 NPopover 竞态报错）
  - compaction: 居中提示条（带 reason/summary）

  流式占位：assistant 最后一条且 store.streaming 时显示 typing dots。
-->
<script setup lang="ts">
import { computed, ref } from 'vue'
import { NButton, NIcon, useDialog, useMessage } from 'naive-ui'
import {
  CubeOutline,
  LayersOutline,
  RefreshOutline,
  CopyOutline,
  CheckmarkOutline,
  TrashOutline,
  ArrowUndoOutline,
  PlayOutline,
  PauseOutline
} from '@vicons/ionicons5'
import MarkdownView from './MarkdownView.vue'
import ActivityCollapsible from './ActivityCollapsible.vue'
import FeedbackBar from './FeedbackBar.vue'
import FileChangeSummary from './FileChangeSummary.vue'
import { formatTime } from '@renderer/utils/format'
import { parseUserMessageSegments, stripReferenceMarkers } from '@renderer/utils/messageReference'
import { REFERENCE_ICONS } from '@renderer/components/layout/slash/icons'
import type { SessionMessage } from '@renderer/types/session-message'
import type { MediaRef } from '@renderer/types/session-message'
import type { Part, PartGroup, TextPart } from '@renderer/types/part'
import { groupParts } from '@renderer/composables/usePartGroup'
import { renderable } from '@renderer/composables/useRenderable'
import { useSessionStore } from '@renderer/stores/session'
import { useCopy } from '@renderer/composables/useCopy'
import { resolveUrl } from '@renderer/api/client'

const props = defineProps<{
  message: SessionMessage
}>()

/** 用户消息的图片附件（media 中 type=image_url（直链）或 image_base64（本地媒体引用）的项，按发送顺序展示） */
const userImages = computed<MediaRef[]>(() =>
  props.message.type === 'user'
    ? props.message.media.filter((m) => m.type === 'image_url' || m.type === 'image_base64')
    : []
)

/**
 * 解析图片附件实际 src。
 * - mediaId 引用（base64 形态落盘为本地媒体文件）→ 拼接媒体读取端点 /api/sessions/{sid}/media/{mediaId}
 * - 其余（对象存储直链 url / 旧事件 data URL）→ 直接用 url
 * sessionId 为 null 时兜底回退 url（无法构造媒体端点，避免渲染空串）。
 */
function resolveImageSrc(img: MediaRef): string {
  const sid = sessionStore.currentSessionId
  if (img.mediaId && sid) return resolveUrl(`/api/sessions/${sid}/media/${img.mediaId}`)
  return img.url
}

/** 用户消息分段：委托统一解析 util，按 <yuemo_ref>/<yuemo_slash_lable> 标记拆分为文本段与 chip 段 */
const userSegments = computed(() => {
  if (props.message.type !== 'user') return []
  return parseUserMessageSegments(props.message.text)
})
const sessionStore = useSessionStore()
const dialog = useDialog()
// ponytail: 命名为 msg 而非 message，避免与 props.message（SessionMessage）冲突
const msg = useMessage()

/** 当前消息是否正在流式（最后一条 assistant 消息 + store 处于 streaming） */
const isStreaming = computed(() => {
  if (!sessionStore.isStreaming || props.message.type !== 'assistant') return false
  const msgs = sessionStore.messages
  return msgs[msgs.length - 1]?.id === props.message.id
})

/**
 * 当前消息是否正在自动重试中（StepRetrying 事件触发的 turnId 匹配本消息 turnId）。
 *
 * StepRetrying 携带的 turnId 与消息的 turnId 字段匹配（turn=message 模型）。
 * 匹配时在消息顶部显示"正在重试（第 N 次）..."提示条，告知用户 LLM 流式响应失败正在自动重试。
 */
const retryingInfo = computed<{ attempt: number; message: string } | null>(() => {
  const r = sessionStore.currentRetrying
  if (!r || r.turnId !== props.message.id) return null
  return { attempt: r.attempt, message: r.message }
})

/**
 * assistant 消息的 Part 分组视图（对齐 opencode Part 模型）。
 *
 * 流程：
 *   1. 从 sessionStore.getParts 获取 Part 列表
 *   2. 用 renderable 统一过滤（已包含 step-start/step-finish/compaction + HIDDEN_TOOLS + 空文本过滤，
 *      消除此前与 useRenderable 的双保险冗余）
 *   3. 用 groupParts 把连续 context 类工具（Read/Glob/Grep）合并为 ContextToolGroup
 *
 * 性能优化：基于 Part 数组引用的缓存。TextDelta 期间 streamingTick 高频递增触发 computed 重新执行，
 * 但历史消息的 Part 数组引用不变（projector 只更新流式消息的 partByMessage），命中缓存直接返回
 * 上次的 groups 引用，Vue 比较结果引用相同后不触发 MessageGroups/ToolBlock 重新渲染。
 *
 * ponytail: 缓存为组件实例级（<script setup> 顶层变量），每个 MessageItem 独立维护。
 * 天花板为单条消息 Part 数量（通常 < 20），filter+map+groupParts 总开销 O(n)，缓存命中时降为 O(1)。
 */
let partGroupsCache: { partsRef: Part[]; groups: PartGroup[] } | null = null

const partGroups = computed<PartGroup[]>(() => {
  if (props.message.type !== 'assistant') return []
  // 显式依赖 streamingTick 触发响应式更新
  void sessionStore.streamingTick
  const parts = sessionStore.getParts(props.message.id)

  // 命中缓存：Part 数组引用未变（历史消息在 TextDelta 期间），直接返回缓存的 groups 引用
  if (partGroupsCache && partGroupsCache.partsRef === parts) {
    return partGroupsCache.groups
  }

  // 未命中：重算并更新缓存
  const filtered = parts.filter(renderable).map((p) => ({ messageId: props.message.id, part: p }))
  const groups = groupParts(filtered)
  partGroupsCache = { partsRef: parts, groups }
  return groups
})

const timeText = computed(() => formatTime(props.message.createdAt))

/** 用户消息悬停状态 */
const userHovered = ref(false)
/** 复制状态（由 useCopy 统一管理；resetOnExternalCopy：外部复制时重置，区分外部复制） */
const { copiedKey, copy, reset } = useCopy({ resetOnExternalCopy: true })

/** 复制用户消息文本（去除 skill 标记，只保留 skill 名） */
async function copyUserMessage(): Promise<void> {
  if (props.message.type !== 'user' || copiedKey.value !== null) return
  // 剥离引用标记为纯显示名（skill 名 / 文件路径），避免复制出 XML 标签
  const plainText = stripReferenceMarkers(props.message.text)
  // 复制失败静默处理
  await copy('user', plainText)
}

/**
 * 通用 turn 级操作确认对话框。
 *
 * ponytail: 删除/回退两个流程只差 API 调用和文案，抽取为单函数避免重复。
 * 流式传输中禁用（避免后端事件流变更与前端 SSE 订阅冲突，对齐 Sidebar.vue 删除会话的模式）。
 */
function confirmTurnAction(options: {
  title: string
  content: string
  positiveText: string
  successText: string
  action: () => Promise<void>
}): void {
  // 流式传输中禁用：避免后端事件流变更与前端 SSE 订阅冲突
  if (sessionStore.isStreaming) {
    msg.warning('会话正在回复中，请等待完成后再操作')
    return
  }
  dialog.warning({
    title: options.title,
    content: options.content,
    positiveText: options.positiveText,
    negativeText: '取消',
    onPositiveClick: async () => {
      try {
        await options.action()
        msg.success(options.successText)
      } catch (e) {
        msg.error(`操作失败：${e instanceof Error ? e.message : String(e)}`)
      }
    }
  })
}

/**
 * 删除当前 turn（用户消息 + 助手消息 + 工具调用），不回滚文件。
 * ponytail: UserMessage 有独立 id（messageId）和 turnId 字段，删除按 turnId 调 API。
 */
function onDeleteTurn(): void {
  if (props.message.type !== 'user') return
  const turnId = props.message.turnId
  confirmTurnAction({
    title: '删除该轮对话',
    content: '将删除该轮的用户消息、助手回复及所有工具调用记录。此操作不可撤销。',
    positiveText: '删除',
    successText: '已删除该轮对话',
    action: () => sessionStore.removeTurn(turnId)
  })
}

/**
 * 回退到当前 turn 之前（时间倒流 + 文件回滚）。
 * 删除该 turn 及之后所有 turn，并按 turnId 回滚这些 turn 修改的文件。
 */
function onRollbackToTurn(): void {
  if (props.message.type !== 'user') return
  const turnId = props.message.turnId
  confirmTurnAction({
    title: '回退到本轮对话前',
    content: '将删除该轮及之后所有对话，并回滚这些轮次修改的文件。此操作不可撤销。',
    positiveText: '回退',
    successText: '已回退到本轮对话前',
    action: () => sessionStore.rollbackToTurn(turnId)
  })
}

/** Agent 显示名称：优先从 sessionStore.agentMap 查找，回退到 message.agent，再回退到默认值 */
const agentDisplayName = computed(() => {
  if (props.message.type !== 'assistant') return ''
  const agentName = props.message.agent
  if (agentName) {
    const info = sessionStore.getAgentInfo?.(agentName)
    if (info?.displayName) return info.displayName
    return agentName
  }
  return 'Assistant'
})

/** Agent 头像 emoji：优先从 agentMap 查找，回退到默认 emoji */
const agentAvatar = computed(() => {
  if (props.message.type !== 'assistant') return ''
  const agentName = props.message.agent
  if (agentName) {
    const info = sessionStore.getAgentInfo?.(agentName)
    if (info?.avatar) return info.avatar
  }
  return '🤖'
})

/**
 * 任务完成后，把 partGroups 分成两部分：
 * - activityGroups：除最后一个 TextPart 外的所有 groups（包进耗时折叠标签）
 * - lastText：最后一个 TextPart 的文本内容（外面正常渲染）
 *
 * 识别「最后一个 TextPart」：从 partGroups 倒序找第一个 type='part' 且 Part 类型为 text 的 group。
 * ponytail: 启发式识别——后端无 isFinal 标记字段，依赖「最后一个 step 的最后一个 TextEnded」
 * 即为 mainagent 最终输出的假设（见源码分析：subagent 的 TextPart 不会出现在主 turn 的 part 列表中）。
 * 天花板：如果最后一个 step 未产出文本（纯工具调用就结束），lastText 为 null，全部内容进耗时标签。
 *
 * 性能优化：单次倒序扫描定位 lastTextIdx，用 slice+concat 替代 filter 生成 activityGroups，
 * 避免双次遍历（原实现：倒序找 + filter 全量扫描）。
 *
 * 关键约束（流式期间）：仅当最后一个 TextPart 是 partGroups 末尾 group 时才视为 mainagent 最终输出。
 * 若其后还跟着工具/推理等 group（"中途文本 → 工具 → 最终文本"流式进行中），lastText 置 null、
 * 全部留在折叠区内——避免把中途文本当最终输出渲染到折叠区外，导致流式期间顺序倒挂
 * （文本应显示在后续工具块上方，却被渲染到折叠区之后）。
 * 完成态保留原行为：非末尾 text 也拆分（如 turn 以「文本→工具」结束，答案仍显示在折叠区外）。
 */
const splitGroups = computed<{ activityGroups: PartGroup[]; lastText: string | null }>(() => {
  const groups = partGroups.value
  if (groups.length === 0) return { activityGroups: [], lastText: null }

  // 一次性构建 Part Map，避免循环内多次 find（O(n²) → O(n)）
  const parts = sessionStore.getParts(props.message.id)
  const partMap = new Map<string, Part>()
  for (const p of parts) partMap.set(p.id, p)

  // 单次倒序扫描定位最后一个 text group
  let lastTextIdx = -1
  for (let i = groups.length - 1; i >= 0; i--) {
    const g = groups[i]
    if (g.type === 'part') {
      const part = partMap.get(g.ref.partID)
      if (part?.type === 'text') {
        lastTextIdx = i
        break
      }
    }
  }

  // 没有 text，或「流式中 text 非末尾 group」（其后还有工具/推理，可能是中途文本而非最终输出）
  // → 不拆分，全部留在折叠区内，避免流式期间顺序倒挂。
  // 完成态保留原行为：非末尾 text 也拆分（如 turn 以「文本→工具」结束，答案仍显示在折叠区外，
  // 此时即便有重挂载，也被 MarkdownView 的模块级渲染缓存兜底，不会二次全量解析）。
  if (lastTextIdx < 0 || (lastTextIdx !== groups.length - 1 && isStreaming.value)) {
    return { activityGroups: groups, lastText: null }
  }

  const lastTextPart = partMap.get(
    (groups[lastTextIdx] as Extract<PartGroup, { type: 'part' }>).ref.partID
  ) as TextPart
  // slice+concat 比 filter 更快（避免对每个元素调用 !==）
  const activityGroups = groups.slice(0, lastTextIdx).concat(groups.slice(lastTextIdx + 1))
  return { activityGroups, lastText: lastTextPart.text }
})

/**
 * 是否使用耗时折叠标签模式（完成后 + 有非文本内容需要折叠）。
 * 只有当 activityGroups 非空时才显示耗时标签（纯文本消息不需要）。
 */
const useActivityCollapsible = computed(() => {
  return (
    !isStreaming.value &&
    props.message.type === 'assistant' &&
    props.message.completedAt !== null &&
    splitGroups.value.activityGroups.length > 0
  )
})

/** 任务耗时（ms→可读文本） */
const durationText = computed(() => {
  if (props.message.type !== 'assistant' || !props.message.completedAt) return null
  const ms = Date.parse(props.message.completedAt) - Date.parse(props.message.createdAt)
  if (ms < 1000) return `${ms}ms`
  const sec = Math.floor(ms / 1000)
  if (sec < 60) return `${sec}s`
  return `${Math.floor(sec / 60)}分${sec % 60}s`
})

/**
 * assistant 消息用于复制的纯文本。
 * 优先取最后一个 TextPart（mainagent 最终输出），回退到拼接所有 text 类型 Part 的文本。
 */
const assistantCopyText = computed(() => {
  if (props.message.type !== 'assistant') return ''
  if (splitGroups.value.lastText) return splitGroups.value.lastText
  const parts = sessionStore.getParts(props.message.id)
  return parts
    .filter((p) => p.type === 'text')
    .map((p) => (p as TextPart).text)
    .join('\n')
})

/** assistant 消息是否完成（非流式中 + 有 completedAt） */
const isCompleted = computed(() => {
  return props.message.type === 'assistant' && !isStreaming.value && props.message.completedAt !== null
})

/**
 * 是否已点击"继续"按钮（避免重复点击）。
 *
 * ponytail: 用组件实例级 ref 而非 store 状态——"继续"是本条消息的局部交互，
 * 不需要跨组件共享。点击后隐藏按钮，发送失败时恢复让用户可重试。
 */
const continueClicked = ref(false)

/**
 * 是否应显示"继续"按钮。
 *
 * 显示条件：assistant 消息完成（非 streaming）+ turn 终结原因非正常（endReason 为
 * step_limit_reached/output_truncated）+ 未点击过。
 * 这两种 endReason 都表示 LLM 输出未自然完成，用户可发"继续"让 LLM 接着输出。
 * 仅依赖 endReason，不再看 finish 字段（后端在 finish=length/pause_turn 时无条件标记
 * OUTPUT_TRUNCATED，正常结束统一为 normal）。
 */
const showContinueButton = computed(() => {
  if (props.message.type !== 'assistant') return false
  if (!isCompleted.value) return false
  if (continueClicked.value) return false
  const endReason = props.message.endReason
  return endReason === 'step_limit_reached' || endReason === 'output_truncated'
})

/** 点击"继续"按钮：发送内容为"继续"的普通用户消息（与用户手动输入"继续"完全相同的路径） */
async function handleContinue(): Promise<void> {
  if (sessionStore.isStreaming) return
  continueClicked.value = true
  try {
    await sessionStore.sendMessage('继续')
  } catch (e) {
    msg.error(`继续失败：${e instanceof Error ? e.message : String(e)}`)
    // 失败时恢复按钮，让用户可重试
    continueClicked.value = false
  }
}

/** Agent 工具点击"查看子会话"时跳转到子会话 */
function handleNavigateSubagent(sessionId: string): void {
  sessionStore.selectSession(sessionId)
}

/**
 * 当前 assistant 消息的 turn 是否包含可播放的历史音频。
 *
 * 数据来自独立音频事件流（session store 打开会话时拉取重建），与主对话消息投影无关。
 * 只有当该 turn 存在至少一个含 audioRef 的分段时才显示播放按钮。
 */
const hasTurnAudio = computed(() => {
  if (props.message.type !== 'assistant') return false
  void sessionStore.streamingTick
  return sessionStore.getAudioHistoryForTurn(props.message.turnId).some((s) =>
    s.segments.some((seg) => !!seg.audioRef)
  )
})

/** 当前 assistant 消息的 turn 音频是否正在播放（驱动"播放中"态） */
const isTurnPlaying = computed(() => {
  if (props.message.type !== 'assistant') return false
  void sessionStore.streamingTick
  return sessionStore.isTurnAudioPlaying(props.message.turnId)
})

/** 点击历史音频播放按钮：播放该 turn 的历史音频（受单一播放限制约束） */
async function handlePlayTurnAudio(): Promise<void> {
  if (props.message.type !== 'assistant') return
  await sessionStore.playTurnAudio(props.message.turnId)
}
</script>

<template>
  <!-- 用户消息：微信风格右侧气泡 -->
  <div
    v-if="message.type === 'user'"
    class="message-row user-row"
    :data-turn-id="message.turnId"
    data-turn-anchor="true"
    @mouseenter="userHovered = true"
    @mouseleave="userHovered = false; reset()"
  >
    <div class="user-message-wrapper">
      <div class="user-bubble">
        <!-- 图片附件（点击新标签页打开原图） -->
        <div v-if="userImages.length > 0" class="user-media">
          <a
            v-for="img in userImages"
            :key="img.mediaId ?? img.url"
            class="user-media-item"
            :href="resolveImageSrc(img)"
            target="_blank"
            rel="noopener noreferrer"
            :title="resolveImageSrc(img)"
          >
            <img :src="resolveImageSrc(img)" alt="图片附件" loading="lazy" />
          </a>
        </div>
        <template v-for="(seg, i) in userSegments" :key="i">
          <span v-if="seg.type === 'skill'" class="message-skill-chip">
            <span class="chip-icon" v-html="REFERENCE_ICONS.skill" />
            <span class="chip-name">{{ seg.name }}</span>
          </span>
          <span v-else-if="seg.type === 'file'" class="message-skill-chip msg-file-chip" :title="seg.path">
            <span class="chip-icon" v-html="REFERENCE_ICONS.file" />
            <span class="chip-name">{{ seg.path }}</span>
          </span>
          <span v-else-if="seg.type === 'directory'" class="message-skill-chip msg-dir-chip" :title="seg.path">
            <span class="chip-icon" v-html="REFERENCE_ICONS.directory" />
            <span class="chip-name">{{ seg.path }}</span>
          </span>
          <MarkdownView v-else :content="seg.type === 'command' ? seg.name : seg.content" />
        </template>
      </div>
      <div class="user-actions" :class="{ visible: userHovered }">
        <span class="action-time">{{ timeText }}</span>
        <button class="action-btn" :class="{ active: copiedKey !== null }" :title="copiedKey !== null ? '已复制' : '复制'" @click="copyUserMessage">
                <NIcon size="16">
                  <CheckmarkOutline v-if="copiedKey !== null" />
            <CopyOutline v-else />
          </NIcon>
        </button>
        <!-- 会话活跃期间禁用删除/回退：与 FeedbackBar 重试按钮一致，避免后端事件流变更与前端 SSE 订阅冲突 -->
        <button class="action-btn" title="删除" :disabled="sessionStore.isStreaming" @click="onDeleteTurn">
          <NIcon :size="15"><TrashOutline /></NIcon>
        </button>
        <button class="action-btn" title="回退到本轮对话前" :disabled="sessionStore.isStreaming" @click="onRollbackToTurn">
          <NIcon :size="15"><ArrowUndoOutline /></NIcon>
        </button>
      </div>
    </div>
  </div>

  <!-- assistant 消息：头像+名字同行，内容左对齐与头像边缘对齐 -->
  <div v-else-if="message.type === 'assistant'" class="message-row assistant-row" :data-turn-id="message.turnId">
    <!-- 第一行：头像 + 名字 -->
    <div class="assistant-header">
      <span class="assistant-avatar-emoji">{{ agentAvatar }}</span>
      <span class="assistant-name">{{ agentDisplayName }}</span>
      <span v-if="isStreaming" class="streaming-badge">回复中</span>
    </div>

    <div class="message-content assistant-content">
      <!-- 重试中提示条 -->
      <Transition name="retry-banner">
        <div v-if="retryingInfo" class="retry-banner" role="status">
          <NIcon :size="14" class="retry-icon"><RefreshOutline /></NIcon>
          <span class="retry-text">正在重试（第 {{ retryingInfo.attempt }} 次）：{{ retryingInfo.message }}</span>
        </div>
      </Transition>

      <!-- 流式占位 -->
      <div v-if="isStreaming && partGroups.length === 0" class="streaming-placeholder">
        <span class="typing-dots">
          <span class="dot"></span>
          <span class="dot"></span>
          <span class="dot"></span>
        </span>
      </div>

      <!--
        恒定组件树：ActivityCollapsible 全程挂载，避免流式→完成切换时整棵消息树
        卸载重建（v-if 分支切换会销毁所有 ToolShell/SubagentBlock 实例，导致
        hover 中的 NPopover 触发器被卸载，触发 naive-ui 竞态报错：
        Cannot read properties of null: getBoundingClientRect / contains）。
        - 流式期间/纯文本消息：bare 裸模式原位展开渲染全部 partGroups（视觉与原 MessageGroups 直渲一致）
        - 完成且有可折叠内容：切换为折叠模式（耗时头 + activityGroups），最终文本渲染在外部
        切换时 MessageGroups 内部 v-for key 稳定（part.id），工具/子代理实例全部复用。
      -->
      <template v-else>
        <!-- 纯文本完成时显示耗时（无可折叠内容时不显示折叠头） -->
        <div v-if="!isStreaming && durationText && !useActivityCollapsible" class="duration-text">
          任务耗时 {{ durationText }}
        </div>
        <ActivityCollapsible
          :bare="!useActivityCollapsible"
          :duration-text="durationText ?? ''"
          :groups="splitGroups.activityGroups"
          :message-id="message.id"
          @navigate-subagent="handleNavigateSubagent"
        />
        <!-- mainagent 最终输出文本（最后一个 TextPart）：始终渲染在折叠标签外部。
             流式与完成共用同一 MarkdownView 实例（v-if 只随 lastText 是否为 null 变化，
             不含完成态切换），避免完成瞬间卸载重挂载导致的二次全量解析
             （markdown-it + DOMPurify + 代码块/mermaid 重挂载）。 -->
        <MarkdownView v-if="splitGroups.lastText !== null" :content="splitGroups.lastText ?? ''" />
      </template>

      <!-- error 消息 -->
      <div v-if="message.error" class="assistant-error">
        <NIcon :size="14"><CubeOutline /></NIcon>
        <span>{{ message.error?.message }}</span>
      </div>

      <!-- 历史音频回放按钮（数据来自独立音频事件流，与主对话消息投影无关） -->
      <div v-if="hasTurnAudio && isCompleted" class="audio-replay-row">
        <button
          class="audio-replay-btn"
          :class="{ playing: isTurnPlaying }"
          :title="isTurnPlaying ? '停止播放' : '播放语音'"
          @click="handlePlayTurnAudio"
        >
          <NIcon :size="14">
            <PauseOutline v-if="isTurnPlaying" />
            <PlayOutline v-else />
          </NIcon>
          <span>{{ isTurnPlaying ? '播放中' : '播放语音' }}</span>
        </button>
      </div>

      <!-- 完成后：文件变更摘要 + 反馈栏 -->
      <template v-if="isCompleted">
        <FileChangeSummary :message-id="message.id" />
        <FeedbackBar :text="assistantCopyText" :turn-id="message.turnId" />
        <!-- endReason=step_limit_reached/output_truncated 时显示"继续"按钮（turn 未自然完成，用户可让 LLM 接着输出） -->
        <div v-if="showContinueButton" class="continue-row">
          <NButton
            size="small"
            type="primary"
            :disabled="sessionStore.isStreaming"
            @click="handleContinue"
          >
            继续
          </NButton>
        </div>
      </template>
    </div>
  </div>

  <!-- compaction 消息：居中提示条（带 reason/summary） -->
  <div v-else-if="message.type === 'compaction'" class="meta-message meta-compaction" :data-turn-id="message.turnId">
    <NIcon :size="12"><LayersOutline /></NIcon>
    <div class="compaction-body">
      <span class="compaction-reason">{{ message.reason }}</span>
      <span v-if="message.summary" class="compaction-summary">{{ message.summary }}</span>
    </div>
    <span class="meta-time">{{ timeText }}</span>
  </div>
</template>

<style scoped>
/* ============ 消息行容器 ============ */
.message-row {
  padding: var(--spacing-md) 0;
}

/* ============ 用户消息：右侧气泡（仿微信） ============ */
.user-row {
  display: flex;
  justify-content: flex-end;
}

.user-message-wrapper {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  /* 最大宽度与 AI 回复内容区一致（占满 messages-container 内容区），
     长消息时左右边缘与 AI 回复对齐；短消息时靠右自适应宽度保持气泡形态 */
  max-width: 100%;
  /* flex item 的 min-width 默认是 auto（=内容固有宽度），长 URL/代码/无空格文本
     会撑破 max-width。设为 0 允许被 max-width 约束，与 AI 消息的 block 布局行为一致 */
  min-width: 0;
}

.user-bubble {
  background: var(--bg-hover);
  border-radius: var(--radius-lg);
  padding: var(--spacing-sm) var(--spacing-md);
  color: var(--text-primary);
  font-size: var(--font-size-md);
  line-height: var(--line-height-relaxed);
  word-wrap: break-word;
  /* 配合父级 flex 链路的 min-width: 0，确保气泡内宽内容不撑破容器 */
  min-width: 0;
  /* 限制气泡最大宽度为 wrapper 的 100%。flex column + align-items: flex-end 下，
     flex item 交叉轴尺寸默认按 max-content 计算，宽内容（长代码/URL/表格）会
     撑开超过 wrapper 边界。加 max-width 约束后：内容少时按 max-content 自适应
     靠右变窄；内容多时封顶为 wrapper 宽度（= AI 消息宽度），不会超过 AI 回复 */
  max-width: 100%;
}

[data-theme='light'] .user-bubble {
  background: var(--bg-hover);
}

.user-bubble :deep(p:last-child) {
  margin-bottom: 0;
}

/* 用户消息图片附件区 */
.user-media {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 6px;
}

.user-media-item {
  display: block;
  max-width: 220px;
  border-radius: var(--radius-sm, 6px);
  overflow: hidden;
  border: 1px solid var(--border-color);
  line-height: 0;
}

.user-media-item img {
  display: block;
  width: 100%;
  height: auto;
  max-height: 220px;
  object-fit: cover;
  cursor: pointer;
  transition: opacity var(--transition-fast);
}

.user-media-item:hover img {
  opacity: 0.85;
}

/* 消息气泡内的 skill chip（只读展示，非编辑态） */
.message-skill-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: var(--radius-sm, 6px);
  background: var(--primary-color-soft, rgba(99, 102, 241, 0.15));
  font-size: 0.875em;
  vertical-align: baseline;
  white-space: nowrap;
}

.message-skill-chip .chip-icon {
  display: inline-flex;
  align-items: center;
  line-height: 1;
}

.message-skill-chip .chip-icon svg {
  width: 1em;
  height: 1em;
  display: block;
}

.message-skill-chip .chip-name {
  font-weight: 500;
  color: var(--primary-color, #6366f1);
}

/* 用户消息操作按钮 */
.user-actions {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  margin-top: var(--spacing-xs);
  opacity: 0;
  transition: opacity var(--transition-fast);
}

.user-actions.visible {
  opacity: 1;
}

.action-time {
  font-size: var(--font-size-xs);
  color: var(--text-quaternary);
  font-variant-numeric: tabular-nums;
  margin-right: var(--spacing-xs);
}

.action-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: var(--radius-sm);
  color: var(--text-tertiary);
  transition: all var(--transition-fast);
}

.action-btn:hover:not(:disabled) {
  background: var(--bg-hover);
  color: var(--text-primary);
}

.action-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.action-btn.active {
  color: var(--color-primary);
}

/* ============ Assistant 消息布局 ============ */
.assistant-row {
  display: block;
}

.assistant-header {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  margin-bottom: var(--spacing-sm);
}

.assistant-avatar-emoji {
  font-size: 22px;
  line-height: 1;
  flex-shrink: 0;
}

.assistant-name {
  font-size: var(--font-size-base);
  font-weight: 600;
  color: var(--text-primary);
  letter-spacing: -0.01em;
}

.streaming-badge {
  font-size: 10px;
  font-weight: 500;
  padding: 1px 6px;
  border-radius: var(--radius-full);
  background-color: var(--color-primary-bg);
  color: var(--color-primary);
  letter-spacing: 0;
}

.message-content {
  font-size: var(--font-size-md);
  line-height: var(--line-height-relaxed);
  color: var(--text-primary);
}

/* 任务耗时显示（纯文本消息，无可折叠内容时） */
.duration-text {
  font-size: var(--font-size-sm);
  color: var(--text-secondary);
  margin-bottom: var(--spacing-sm);
  padding-bottom: var(--spacing-sm);
  border-bottom: 1px solid var(--border-color);
  cursor: pointer;
  width: fit-content;
}

.streaming-placeholder {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  color: var(--text-tertiary);
  font-size: var(--font-size-sm);
  padding: var(--spacing-sm) 0;
}

.typing-dots {
  display: flex;
  gap: 3px;
}

.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background-color: var(--text-tertiary);
  animation: typing 1.4s infinite;
}

.dot:nth-child(2) {
  animation-delay: 0.2s;
}

.dot:nth-child(3) {
  animation-delay: 0.4s;
}

@keyframes typing {
  0%,
  60%,
  100% {
    transform: translateY(0);
    opacity: 0.4;
  }
  30% {
    transform: translateY(-4px);
    opacity: 1;
  }
}

/* ============ Assistant error 错误条 ============ */
.assistant-error {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  margin-top: var(--spacing-sm);
  padding: var(--spacing-xs) var(--spacing-sm);
  background-color: var(--color-error-bg, rgba(239, 68, 68, 0.1));
  border: 1px solid rgba(239, 68, 68, 0.2);
  border-radius: var(--radius-sm);
  color: var(--color-error, #ef4444);
  font-size: var(--font-size-sm);
}

/* ============ 历史音频回放按钮 ============ */
.audio-replay-row {
  margin-top: var(--spacing-sm);
  display: flex;
  align-items: center;
}

.audio-replay-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 12px;
  border-radius: var(--radius-full);
  border: 1px solid var(--border-color);
  background: var(--bg-hover);
  color: var(--text-secondary);
  font-size: var(--font-size-sm);
  cursor: pointer;
  transition: all var(--transition-fast);
}

.audio-replay-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.audio-replay-btn.playing {
  border-color: var(--color-primary);
  color: var(--color-primary);
  background: var(--color-primary-bg);
}

/* ============ 继续按钮容器（endReason=step_limit_reached/output_truncated 时显示） ============ */
.continue-row {
  margin-top: var(--spacing-sm);
  display: flex;
  align-items: center;
}

/* ============ Retry banner 重试中提示条 ============ */
.retry-banner {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  margin-bottom: var(--spacing-sm);
  padding: var(--spacing-xs) var(--spacing-sm);
  background-color: rgba(59, 130, 246, 0.1);
  border: 1px solid rgba(59, 130, 246, 0.25);
  border-radius: var(--radius-sm);
  color: #3b82f6;
  font-size: var(--font-size-sm);
}

.retry-icon {
  animation: retry-spin 1.5s linear infinite;
}

.retry-text {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

@keyframes retry-spin {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}

[data-theme='light'] .retry-banner {
  background-color: rgba(59, 130, 246, 0.08);
  border-color: rgba(59, 130, 246, 0.2);
  color: #2563eb;
}

.retry-banner-enter-active,
.retry-banner-leave-active {
  /* 只过渡实际变化的合成器友好属性（opacity/transform），
     避免 transition:all 波及背景/边框等只能在主线程过渡的属性 */
  transition:
    opacity 0.25s ease,
    transform 0.25s ease;
}

.retry-banner-enter-from,
.retry-banner-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}

/* ============ Meta 消息（compaction） ============ */
.meta-message {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--spacing-sm);
  padding: var(--spacing-xs) var(--spacing-md);
  margin: var(--spacing-sm) auto;
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  background: var(--bg-hover);
  border-radius: var(--radius-full);
  text-align: center;
  max-width: fit-content;
}

.meta-compaction {
  flex-direction: row;
  align-items: center;
  background: var(--bg-secondary, var(--bg-hover));
  border: 1px dashed var(--border-color);
  border-radius: var(--radius-md);
  padding: var(--spacing-sm) var(--spacing-md);
}

.compaction-body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  flex: 1;
  min-width: 0;
  text-align: left;
}

.compaction-reason {
  font-weight: 500;
  color: var(--text-secondary);
}

.compaction-summary {
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.meta-time {
  font-size: 10px;
  color: var(--text-quaternary);
  font-variant-numeric: tabular-nums;
}
</style>
