<!--
  输入栏：TRAE Work CN 风格
  - 大圆角胶囊容器，扁平边框
  - 左侧：代码块、图片
  - 右侧：模型选择下拉、麦克风、TTS、发送
  - Enter 发送 / Ctrl+Enter 换行
  - contenteditable 富文本输入，支持 / 触发 SlashMenu + chip 原子组件
-->
<script setup lang="ts">
import { ref, computed, watch, onMounted, onBeforeUnmount, onUnmounted, nextTick, type Component } from 'vue'
import {
  NButton,
  NIcon,
  NDropdown,
  useMessage,
  useDialog,
  type DropdownOption
} from 'naive-ui'
import {
  ArrowUpOutline,
  StopCircleOutline,
  ImageOutline,
  ChevronDownOutline,
  MicOutline,
  VolumeHighOutline,
  VolumeMuteOutline,
  RefreshOutline,
  CloseCircleOutline,
  AlertCircleOutline,
  ShieldOutline,
  CreateOutline,
  ClipboardOutline,
  WarningOutline,
  ConstructOutline
} from '@vicons/ionicons5'
import { useRouter } from 'vue-router'
import { useSessionStore } from '@renderer/stores/session'
import { useModelStore } from '@renderer/stores/model'
import { useTtsStore } from '@renderer/stores/tts'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import { resolveChatBlockReason, type ChatBlockReason } from '@renderer/composables/useChatBlockReason'
import ProjectSelector from '@renderer/components/workspace/ProjectSelector.vue'
import SlashMenu from './slash/SlashMenu.vue'
import HelpPanel from './slash/HelpPanel.vue'
import ImageAttachmentCard, { type ImageAttachment } from './ImageAttachmentCard.vue'
import { uploadImage, type AttachmentRef } from '@renderer/api/session'
import { listCommands } from '@renderer/api/commands'
import { listSkills } from '@renderer/api/skills'
import { useRecentSlash } from '@renderer/composables/useRecentSlash'
import { useVoiceInput } from '@renderer/composables/useVoiceInput'
import { useVoiceController } from '@renderer/composables/useVoiceController'
import { bindShortcut, unbindShortcut } from '@renderer/shortcuts/registry'
import { registerInputInsert, type ReferenceInsertPayload } from '@renderer/composables/useInputReference'
import { renderChipHTML, isChipNode, serializeContentEditable } from './slash/chipDom'
import type { SlashMenuItem } from './slash/types'
import type {
  CommandInfo,
  CommandMessagePart,
  MessagePart,
  SkillInfo
} from '@renderer/types/api'
import { PERMISSION_MODES, TOOL_MODES, DEFAULT_DELIVERY, type ModelInfo, type PermissionMode, type ToolMode, type ModelDelivery } from '@renderer/types/session'

const props = withDefaults(
  defineProps<{
    mode?: 'centered' | 'bottom'
  }>(),
  { mode: 'bottom' }
)

const sessionStore = useSessionStore()
const modelStore = useModelStore()
const ttsStore = useTtsStore()
const settingsConfigStore = useSettingsConfigStore()
const router = useRouter()
const message = useMessage()
const dialog = useDialog()

// 语音输入（VAD + ASR）：模块级单例，驱动麦克风按钮态与语音模式样式
const {
  voiceMode: micMode,
  listening: micListening,
  loading: micLoading,
  speaking: micSpeaking,
  transcribing: micTranscribing,
  partialText: micPartialText,
  ignoreInput: micIgnoreInput
} = useVoiceInput()
// 语音对话控制器：麦克风按钮与全局快捷键共用同一开关入口
const voiceController = useVoiceController()

// 语音模式下按 Space 切换「忽略语音输入」：浮动提示当前状态。
// 开启（麦克风停收）用 warning 橙强调注意态，恢复用 success 绿传达回归正常。
// 退出语音模式时的内部重置（stop 置 false）不提示——用 micMode 守卫区分用户主动切换。
watch(micIgnoreInput, (ignored) => {
  if (!micMode.value) return
  if (ignored) {
    message.warning('已忽略语音输入，AI 回复期间不会收录你的声音（再按 Space 恢复）')
  } else {
    message.success('已恢复语音输入，请开始说话')
  }
})

// ============ contenteditable 输入框 ============
const editableRef = ref<HTMLDivElement | null>(null)
/** contenteditable 是否有内容（文本或 chip），用于 canSend 判断 */
const hasContent = ref(false)

// ============ 图片附件 ============
const imageAttachments = ref<ImageAttachment[]>([])
const fileInputRef = ref<HTMLInputElement | null>(null)

// ============ SlashMenu 状态 ============
const slashMenuRef = ref<InstanceType<typeof SlashMenu> | null>(null)
const slashMenuOpen = ref(false)
const slashMenuQuery = ref('')
/** / 触发点的 Range（指向 / 字符位置），用于命令文本插入时定位删除范围 */
let slashTriggerRange: Range | null = null

// ============ HelpPanel 状态 ============
const showHelpPanel = ref(false)

// ============ 中文输入法合成态 ============
const isComposing = ref(false)

// ============ 命令 + 技能数据 ============
const commands = ref<CommandInfo[]>([])
const skills = ref<SkillInfo[]>([])

// ============ 最近使用 ============
const recentSlash = useRecentSlash(sessionStore.currentWorkspaceId ?? 'default')

const sessionId = computed(() => sessionStore.currentSessionId)
const isStreaming = computed(() => sessionStore.isStreaming)
const isCentered = computed(() => props.mode === 'centered')

/** 是否有上传中的图片附件（上传中不允许发送，避免漏传 URL） */
const hasUploadingAttachments = computed(() =>
  imageAttachments.value.some((a) => a.status === 'uploading')
)

/** 聊天前置条件阻塞原因（无工作区 / 未配置对话模型），null 表示可正常聊天 */
const chatBlockReason = computed<ChatBlockReason | null>(() =>
  resolveChatBlockReason({
    hasSession: !!sessionId.value,
    hasModel: !!sessionStore.currentModel
  })
)

/** 模型下拉空态「去配置」入口的 key（与真实模型 key 格式不冲突） */
const MODEL_GOTO_KEY = '__goto_models'

/** 输入框 placeholder（workspace 阻塞时替换为原因文案） */
const inputPlaceholder = computed(() => {
  if (chatBlockReason.value?.kind === 'workspace') return chatBlockReason.value.message
  if (micMode.value) {
    return micIgnoreInput.value ? '已忽略语音输入，按 Space 恢复监听' : '正在聆听语音...'
  }
  return '帮你编写代码、调试 Bug、优化性能等开发工作，交付生产级代码产物。输入 / 唤起命令菜单。'
})

/** 模型未配置提示条：有 session 但无模型、且不在流式过程中 */
const showModelBlockBanner = computed(
  () => chatBlockReason.value?.kind === 'model' && !isStreaming.value
)

/** 跳转设置页「对话模型」tab */
function handleGotoConfigureModel(): void {
  router.push({ name: 'settings', query: { tab: 'chatModels' } })
}

const canSend = computed(
  () =>
    !micMode.value &&
    (hasContent.value || imageAttachments.value.length > 0) &&
    !!sessionId.value &&
    !hasUploadingAttachments.value &&
    !!sessionStore.currentModel
)

/**
 * 发送/中断按钮切换规则（语音与打字统一）：
 * - 有输入内容（文本或图片附件）→ 显示发送按钮（streaming 时点击由 sendMessage 内部先 interrupt 再 admit）
 * - 无输入内容 + 有活跃对话（streaming）→ 显示中断按钮（仅中断不发送）
 * - 无输入内容 + 无活跃对话 → 两个按钮都不显示
 */
const hasInput = computed(() => hasContent.value || imageAttachments.value.length > 0)

/**
 * 错误 banner 显示条件：
 * - 有错误信息
 * - 不在流式过程中
 * - 当前会话有效
 */
const showErrorBanner = computed(
  () => !!sessionStore.lastError && !isStreaming.value && !!sessionId.value
)

/**
 * SSE 连接状态提示。
 * ponytail: idle 态不显示 banner——绿点已能反映后端可达性。
 */
const showSseStatusBanner = computed(
  () =>
    !!sessionId.value &&
    sessionStore.sseConnectionStatus !== 'connected' &&
    sessionStore.sseConnectionStatus !== 'idle'
)

const sseStatusText = computed(() => {
  const status = sessionStore.sseConnectionStatus
  if (status === 'reconnecting') return 'SSE 断线，正在重连...'
  if (status === 'disconnected') return 'SSE 连接已断开，请检查后端服务'
  return ''
})

const canRetry = computed(() => !!sessionStore.lastFailedPrompt)

const modelOptions = computed<DropdownOption[]>(() => {
  if (modelStore.models.length === 0) {
    return [{ label: '配置对话模型 →', key: MODEL_GOTO_KEY }]
  }
  const current = sessionStore.currentModel
  return modelStore.models.map((m: ModelInfo) => {
    const isCurrent = current?.provider === m.provider && current?.model === m.model
    return {
      // 当前选中项 label 前加 ✓ 标记，让用户在下拉列表中能直观看到当前选的是哪个模型
      label: isCurrent ? `✓ ${m.displayName}` : m.displayName,
      key: `${m.provider}::${m.model}`
    }
  })
})

const currentModelLabel = computed(() => {
  const selected = sessionStore.currentModel
  return selected ? selected.displayName : '未配置模型'
})

/** 当前选中模型是否支持多模态（控制图片按钮显示） */
const isMultimodalModel = computed(() => {
  const selected = sessionStore.currentModel
  return selected?.multimodal ?? false
})

/**
 * 当前选中模型的图片投递方式（{ mode, provider }）。
 *
 * 决定 InputBar 图片处理链路：mode=url 走 POST /api/images 上传得到公网直链（provider 指定存储后端）；
 * mode=base64 本地读取为 data URL 直接编码，不走网络上传。未配置时视为 url + 默认 provider。
 */
const currentDelivery = computed<ModelDelivery>(() => {
  const d = sessionStore.currentModel?.delivery
  if (d && d.mode) {
    return { mode: d.mode, provider: d.provider ?? null }
  }
  return DEFAULT_DELIVERY
})

/**
 * 是否允许上传图片：
 * - 当前模型支持多模态
 * - 当前会话已存在（草稿态也算，sessionId 为 draft-xxx）
 *
 * 上传接口不依赖 session（POST /api/images），草稿态也能上传；图片 URL 只是普通附件，
 * 在发送消息时随 attachments 传入。
 */
const canUploadImage = computed(() => isMultimodalModel.value && !!sessionId.value)

const permissionModeOptions = computed<DropdownOption[]>(() =>
  PERMISSION_MODES.map((m) => ({ label: m.desc, key: m.code }))
)

/** 权限模式 → 语义化图标（盾牌/铅笔/剪贴板/警告，图标随当前模式切换） */
const PERMISSION_MODE_ICONS: Record<PermissionMode, Component> = {
  default: ShieldOutline,
  accept_edits: CreateOutline,
  plan: ClipboardOutline,
  bypass_permissions: WarningOutline
}

/** 当前权限模式图标组件（currentPermissionMode 永不为 null，兜底默认模式） */
const currentPermissionModeIcon = computed<Component>(
  () => PERMISSION_MODE_ICONS[sessionStore.currentPermissionMode] ?? ShieldOutline
)

/** 聊天框按钮短名（与工具模式一致，仅显示前 4 个字） */
const currentPermissionModeLabel = computed(() => {
  const code = sessionStore.currentPermissionMode
  return (PERMISSION_MODES.find((m) => m.code === code)?.label ?? '默认模式').slice(0, 4)
})

/** 按钮 tooltip 完整说明（全量语义展示） */
const currentPermissionModeDesc = computed(() => {
  const code = sessionStore.currentPermissionMode
  return PERMISSION_MODES.find((m) => m.code === code)?.desc ?? '默认模式：按规则评估'
})

// ============ 工具管理模式 ============

/** 下拉选项：显示完整 desc（选择时可见全量语义） */
const toolModeOptions = computed<DropdownOption[]>(() =>
  TOOL_MODES.map((m) => ({ label: m.desc, key: m.code }))
)

/** 全局默认工具模式（chat 段 hiddenTools.mode，草稿未预选时的默认显示；未加载时 null） */
const globalDefaultToolMode = computed<ToolMode | null>(() => {
  const mode = settingsConfigStore.settings.chat?.hiddenTools?.mode as ToolMode | undefined
  return mode && TOOL_MODES.some((m) => m.code === mode) ? mode : null
})

/** 当前生效模式（草稿态：预选优先，否则回落全局默认；已有会话：session.toolMode 只读） */
const currentToolMode = computed<ToolMode | null>(
  () => sessionStore.currentToolMode ?? globalDefaultToolMode.value
)

/** 聊天框按钮短名（与权限/model 按钮统一为文字按钮，仅显示前 4 个字） */
const currentToolModeLabel = computed(() => {
  const code = currentToolMode.value
  return (TOOL_MODES.find((m) => m.code === code)?.label ?? '工具模式').slice(0, 4)
})

/** 按钮 tooltip 完整说明（全量语义展示；无当前模式时给出引导文案） */
const currentToolModeDesc = computed(() => {
  const code = currentToolMode.value
  return TOOL_MODES.find((m) => m.code === code)?.desc ?? '工具管理模式：全量/隐藏/搜索三选一，可中途切换（切换将清空已装载的工具 k-v 缓存）'
})

// ============ SlashMenu 数据源 ============

/** 合并命令 + 技能为 SlashMenuItem 列表 */
const allSlashItems = computed<SlashMenuItem[]>(() => {
  const cmdItems: SlashMenuItem[] = commands.value.map((c) => ({
    type: 'command',
    name: c.name,
    description: c.description,
    source: c.source
  }))
  const skillItems: SlashMenuItem[] = skills.value.map((s) => ({
    type: 'skill',
    name: s.name,
    description: s.description,
    source: s.source
  }))
  return [...cmdItems, ...skillItems]
})

/** 最近使用条目（截断到 3 条，仅显示当前列表中仍存在的） */
const recentSlashItems = computed<SlashMenuItem[]>(() => {
  return recentSlash
    .getDisplayItems()
    .filter((r) => allSlashItems.value.some((i) => i.type === r.type && i.name === r.name))
    .map((r) => ({
      type: r.type,
      name: r.name,
      description: '',
      source: r.source
    }))
})

// ============ 数据加载 ============

/** 加载命令 + 技能数据（workspace 切换时重新加载技能） */
async function loadSlashData(): Promise<void> {
  const wsId = sessionStore.currentWorkspaceId
  try {
    const [cmdList, skillList] = await Promise.all([
      listCommands(),
      listSkills(wsId ?? undefined)
    ])
    commands.value = cmdList
    skills.value = skillList
  } catch (e) {
    console.error('[loadSlashData] 加载失败', e)
  }
}

onMounted(() => {
  loadSlashData()
  // 预加载 chat 配置段，确保草稿页工具模式默认值（hiddenTools.mode）可用；
  // fetchSegment 幂等（已加载跳过），失败静默——默认值回落「工具模式」兜底
  settingsConfigStore.fetchSegment('chat')
  // 注册跨栏联动插入处理器：文档树右键「添加到聊天框」→ 光标处插入 file/directory chip
  registerInputInsert((payload: ReferenceInsertPayload) => {
    const editable = editableRef.value
    if (!editable) return false
    // 聚焦后浏览器自动恢复失焦前的 Selection；无有效光标则落到末尾
    editable.focus()
    const sel = window.getSelection()
    if (!sel) return false
    let range: Range
    if (sel.rangeCount > 0 && editable.contains(sel.anchorNode)) {
      range = sel.getRangeAt(0)
    } else {
      range = document.createRange()
      range.selectNodeContents(editable)
      range.collapse(false)
    }
    const chipHTML = renderChipHTML(payload.kind, {
      kind: payload.kind,
      path: payload.path,
      rel: payload.rel
    })
    const frag = range.createContextualFragment(chipHTML + '\u200B')
    const lastNode = frag.lastChild
    range.insertNode(frag)
    // 光标移到 chip 之后（insertNode 会把 frag 的子节点移入文档，frag 本身随后变空，
    // 因此必须在 insertNode 之前捕获 lastNode）
    if (lastNode) {
      const newRange = document.createRange()
      newRange.setStartAfter(lastNode)
      newRange.collapse(true)
      sel.removeAllRanges()
      sel.addRange(newRange)
    }
    syncToStore()
    updateContentState()
    return true
  })
  // 组件可能在 v-if/v-else 切换时被销毁重建（草稿 vs 已有会话），
  // 新实例的 watch 无 immediate 不会自动恢复，需在 mount 时主动恢复
  nextTick(() => {
    restoreFromStore()
  })
})

onUnmounted(() => {
  // 组件销毁时注销跨栏联动处理器，避免引用残留到已卸载实例
  registerInputInsert(null)
})

// workspace 切换时重新加载技能（项目级技能可能不同）
watch(
  () => sessionStore.currentWorkspaceId,
  () => {
    loadSlashData()
  }
)

// ============ contenteditable 同步 ============

/** 将 contenteditable 纯文本同步到 store 缓存（草稿/按会话隔离） */
function syncToStore(): void {
  const editable = editableRef.value
  if (!editable) return
  const text = editable.textContent ?? ''
  if (sessionStore.isCurrentDraft) {
    sessionStore.draftInput = text
  } else {
    const id = sessionStore.currentSessionId
    if (id) sessionStore.setSharedInput(id, text)
  }
}

/** 从 store 缓存恢复文本到 contenteditable */
function restoreFromStore(): void {
  const editable = editableRef.value
  if (!editable) return
  const text = sessionStore.isCurrentDraft
    ? sessionStore.draftInput
    : (sessionStore.currentSessionId ? sessionStore.getSharedInput(sessionStore.currentSessionId) : '')
  editable.textContent = text
  updateContentState()
}

/** 更新 hasContent + placeholder 状态 */
function updateContentState(): void {
  const editable = editableRef.value
  if (!editable) return
  const hasText = !!editable.textContent?.trim()
  const hasChip = !!editable.querySelector('.command-chip')
  hasContent.value = hasText || hasChip
  // placeholder 通过 data-empty 属性控制
  editable.setAttribute('data-empty', hasContent.value ? 'false' : 'true')
}

// 会话切换时恢复缓存的文本
watch(
  [() => sessionStore.currentSessionId, () => sessionStore.isCurrentDraft],
  () => {
    nextTick(() => {
      restoreFromStore()
    })
  }
)

// ============ 事件处理 ============

function handleKeydown(e: KeyboardEvent): void {
  // SlashMenu 打开时，先让菜单处理导航键
  if (slashMenuOpen.value && slashMenuRef.value) {
    if (slashMenuRef.value.handleKeydown(e)) {
      return
    }
  }

  // Enter 发送（非合成态、无修饰键）
  if (e.key === 'Enter' && !e.shiftKey && !e.ctrlKey && !e.metaKey && !e.isComposing) {
    e.preventDefault()
    handleSend()
    return
  }

  // Backspace chip 整体删除
  if (e.key === 'Backspace' && !e.isComposing) {
    handleBackspace(e)
  }
}

// ============ 快捷键注册表接线（chat.newline：Ctrl+Enter 插入换行） ============
// 分发器（window capture）命中后 preventDefault 并回调；handler 内校验事件目标
// 在本输入框内才生效——焦点在其他输入控件（如设置页搜索框）时不抢占。
function handleNewlineShortcut(e: KeyboardEvent): void {
  const editable = editableRef.value
  if (!editable || !editable.contains(e.target as Node | null)) return
  document.execCommand('insertText', false, '\n')
  syncToStore()
  updateContentState()
}

bindShortcut('chat.newline', handleNewlineShortcut)
onBeforeUnmount(() => {
  unbindShortcut('chat.newline')
})

/** Backspace 时检查光标前是否为 chip，是则整体删除 */
function handleBackspace(e: KeyboardEvent): void {
  const sel = window.getSelection()
  if (!sel || !sel.isCollapsed || sel.rangeCount === 0) return

  const range = sel.getRangeAt(0)
  let nodeBeforeCursor: Node | null = null

  if (range.startContainer.nodeType === Node.TEXT_NODE) {
    if (range.startOffset === 0) {
      nodeBeforeCursor = range.startContainer.previousSibling
    }
  } else if (range.startContainer.nodeType === Node.ELEMENT_NODE) {
    const el = range.startContainer as HTMLElement
    nodeBeforeCursor = el.childNodes[range.startOffset - 1] ?? null
  }

  if (nodeBeforeCursor && isChipNode(nodeBeforeCursor)) {
    e.preventDefault()
    const chip = nodeBeforeCursor as HTMLElement
    // 同时移除 chip 后面的零宽空格（如果存在）
    const next = chip.nextSibling
    if (next && next.nodeType === Node.TEXT_NODE && next.nodeValue === '\u200B') {
      next.remove()
    }
    chip.remove()
    updateContentState()
    syncToStore()
  }
}

/**
 * 检查当前光标位置输入 / 是否应该触发 SlashMenu。
 * 规则：/ 前面是空白字符（空格、换行等）或在文本开头时触发。
 * 注意：input 事件触发时 / 已插入 DOM，光标在 / 之后。
 */
function shouldTriggerSlash(): boolean {
  const sel = window.getSelection()
  if (!sel || sel.rangeCount === 0) return false

  const range = sel.getRangeAt(0)
  if (!range.collapsed) return false

  const container = range.startContainer

  // 光标在文本节点中
  if (container.nodeType === Node.TEXT_NODE) {
    const textNode = container as Text
    const offset = range.startOffset
    const text = textNode.textContent ?? ''

    // offset === 1：/ 是该文本节点的第一个字符，需要检查前一个兄弟节点
    if (offset === 1) {
      return isPrevNodeWhitespaceOrChip(textNode)
    }
    // offset > 1：检查 / 前面的字符（即 text[offset - 2]）是否为空白或零宽空格（chip 后分隔符）
    if (offset >= 2) {
      return /[\s\u200B]/.test(text[offset - 2])
    }
    return false
  }

  // 光标在元素节点中（如刚删除内容后、或在 chip 之间）
  if (container.nodeType === Node.ELEMENT_NODE) {
    const el = container as HTMLElement
    const offset = range.startOffset
    // 在元素开头 → 检查前一个兄弟节点
    if (offset === 0) {
      return isPrevNodeWhitespaceOrChip(el)
    }
    // 前一个子节点是文本节点且最后一个字符是空白，或是 chip
    const prevNode = el.childNodes[offset - 1]
    if (!prevNode) return true
    if (isChipNode(prevNode)) return true
    if (prevNode.nodeType === Node.TEXT_NODE) {
      const prevText = (prevNode as Text).textContent ?? ''
      return prevText.length === 0 || /[\s\u200B]/.test(prevText[prevText.length - 1])
    }
    return false
  }

  return false
}

/**
 * 检查节点的前一个兄弟节点是否是空白文本或 chip（或没有前导节点即开头）。
 */
function isPrevNodeWhitespaceOrChip(node: Node): boolean {
  const prev = node.previousSibling
  if (!prev) return true
  if (isChipNode(prev)) return true
  if (prev.nodeType === Node.TEXT_NODE) {
    const text = (prev as Text).textContent ?? ''
    return text.length === 0 || /[\s\u200B]/.test(text[text.length - 1])
  }
  return false
}

/**
 * contenteditable input 事件处理。
 *
 * 职责：
 * 1. 中文输入法合成态时不处理（compositionstart/end 守门）
 * 2. 同步纯文本到 store 缓存
 * 3. 更新 hasContent + placeholder
 * 4. 检测 / 触发 SlashMenu
 * 5. SlashMenu 打开时更新 query
 */
function handleInput(e: InputEvent): void {
  if (isComposing.value) return

  syncToStore()
  updateContentState()

  if (!slashMenuOpen.value) {
    // 检测 / 触发：/ 前面必须是空白字符或在文本开头
    if (e.inputType === 'insertText' && e.data === '/' && shouldTriggerSlash()) {
      openSlashMenu()
    }
  } else {
    // 菜单已打开，更新查询
    updateSlashQuery()
  }
}

/** 打开 SlashMenu：记录 / 触发点位置 */
function openSlashMenu(): void {
  const sel = window.getSelection()
  if (!sel || sel.rangeCount === 0) return

  const range = sel.getRangeAt(0)
  // / 刚输入，光标在 / 之后；触发点 Range 指向 / 字符位置（offset - 1）
  const triggerStart = Math.max(0, range.startOffset - 1)
  const triggerRange = document.createRange()
  triggerRange.setStart(range.startContainer, triggerStart)
  triggerRange.setEnd(range.startContainer, triggerStart)
  slashTriggerRange = triggerRange

  slashMenuQuery.value = ''
  slashMenuOpen.value = true
}

/** 更新 SlashMenu 查询词（/ 之后的文本） */
function updateSlashQuery(): void {
  if (!slashTriggerRange) {
    closeSlashMenu()
    return
  }

  const sel = window.getSelection()
  if (!sel || sel.rangeCount === 0) {
    closeSlashMenu()
    return
  }

  const currentRange = sel.getRangeAt(0)

  try {
    // 从 / 之后到当前光标的文本即为查询词
    const queryRange = document.createRange()
    queryRange.setStart(
      slashTriggerRange.startContainer,
      slashTriggerRange.startOffset + 1
    )
    queryRange.setEnd(currentRange.endContainer, currentRange.endOffset)
    const query = queryRange.toString()

    // 查询含空格/换行 → 命令/技能名不含空格，关闭菜单
    if (/\s/.test(query)) {
      closeSlashMenu()
      return
    }

    slashMenuQuery.value = query

    // 无匹配项 → 关闭
    if (!hasMatchingItems(query)) {
      closeSlashMenu()
    }
  } catch {
    // DOM 结构变化导致 Range 创建失败 → 关闭
    closeSlashMenu()
  }
}

/** 检查是否有匹配的菜单项 */
function hasMatchingItems(query: string): boolean {
  if (!query) return true
  const q = query.toLowerCase()
  return allSlashItems.value.some((item) => item.name.toLowerCase().includes(q))
}

/** 关闭 SlashMenu */
function closeSlashMenu(): void {
  slashMenuOpen.value = false
  slashTriggerRange = null
  slashMenuQuery.value = ''
}

/** SlashMenu 选中项 → 插入 chip */
function handleSlashSelect(item: SlashMenuItem): void {
  // 先保存触发点引用，closeSlashMenu 会清空 slashTriggerRange
  const triggerRange = slashTriggerRange
  closeSlashMenu()

  if (!triggerRange) return

  const sel = window.getSelection()
  if (!sel || sel.rangeCount === 0) return

  const currentRange = sel.getRangeAt(0)

  // 创建从 / 到当前光标的删除范围
  const deleteRange = document.createRange()
  deleteRange.setStart(
    triggerRange.startContainer,
    triggerRange.startOffset
  )
  deleteRange.setEnd(currentRange.endContainer, currentRange.endOffset)
  deleteRange.deleteContents()
  deleteRange.collapse(true)

  // 插入 chip HTML + 普通空格（命令后自动加空格，方便继续输入参数）
  const chipHTML = renderChipHTML(item.type, { name: item.name, source: item.source })
  const frag = deleteRange.createContextualFragment(chipHTML + ' ')
  const lastNode = frag.lastChild
  deleteRange.insertNode(frag)

  // 移动光标到空格之后
  if (lastNode) {
    const newRange = document.createRange()
    newRange.setStartAfter(lastNode)
    newRange.collapse(true)
    sel.removeAllRanges()
    sel.addRange(newRange)
  }

  // 记录最近使用
  recentSlash.addRecent({ type: item.type, name: item.name, source: item.source })

  // 同步状态
  syncToStore()
  updateContentState()
}

/** SlashMenu 关闭事件 */
function handleSlashClose(): void {
  closeSlashMenu()
}

// ============ 中文输入法合成态守门 ============

function handleCompositionStart(): void {
  isComposing.value = true
}

function handleCompositionEnd(): void {
  isComposing.value = false
  // 合成结束后检查 / 触发
  syncToStore()
  updateContentState()
}

// ============ 粘贴拦截 ============

/**
 * 粘贴拦截：
 * - 图片：添加到附件列表
 * - 文本：插入纯文本，防止破坏 chip 结构
 * ponytail: document.execCommand('insertText') 虽已废弃但浏览器广泛支持，
 * 是最简洁的纯文本插入方案。升级路径：Range API + TextNode 手动插入。
 */
function handlePaste(e: ClipboardEvent): void {
  const items = e.clipboardData?.items
  if (!items) return

  // 检查是否有图片
  const imageFiles: File[] = []
  for (const item of items) {
    if (item.type.startsWith('image/')) {
      const file = item.getAsFile()
      if (file) {
        imageFiles.push(file)
      }
    }
  }

  if (imageFiles.length > 0) {
    e.preventDefault()
    if (!isMultimodalModel.value) {
      message.warning('当前模型不支持图片输入')
      return
    }
    if (!canUploadImage.value) {
      message.warning('请先选择会话后再上传图片')
      return
    }
    imageFiles.forEach((file) => addImageAttachment(file))
    return
  }

  // 纯文本粘贴
  e.preventDefault()
  const text = e.clipboardData?.getData('text/plain') ?? ''
  if (!text) return
  document.execCommand('insertText', false, text)
}

// ============ 图片附件处理 ============

/**
 * 从 File 对象创建 ImageAttachment（初始状态为 uploading，等待异步上传完成）
 */
function createImageAttachment(file: File): ImageAttachment {
  const id = `img_${Date.now()}_${Math.random().toString(36).slice(2, 9)}`
  const url = URL.createObjectURL(file)
  const ext = file.name.split('.').pop()?.toLowerCase() ?? file.type.split('/')[1] ?? 'png'
  return {
    id,
    file,
    thumbnailUrl: url,
    name: file.name || `image.${ext}`,
    format: ext,
    size: file.size,
    status: 'uploading'
  }
}

/** 图片附件最大数量 */
const MAX_IMAGE_ATTACHMENTS = 5

/**
 * 添加图片附件并立即上传到后端。
 *
 * 流程：
 *   1. 本地创建 attachment（status=uploading），UI 立即显示缩略图 + spinner
 *   2. 调用 POST /api/images 上传（不依赖 session，草稿态也可上传）
 *   3. 成功：更新 status=uploaded + remoteUrl
 *   4. 失败：更新 status=error + error，并 toast 提示
 *
 * ponytail: 上传逻辑直接放 InputBar，不抽 store——这是 InputBar 的局部 UI 状态，
 * 没有跨组件复用需求。store 只关心已上传成功的 URL 列表（通过 sendMessage 入参传入）。
 */
function addImageAttachment(file: File): void {
  if (!file.type.startsWith('image/')) {
    message.warning('仅支持图片文件')
    return
  }
  if (imageAttachments.value.length >= MAX_IMAGE_ATTACHMENTS) {
    message.warning(`最多支持 ${MAX_IMAGE_ATTACHMENTS} 张图片`)
    return
  }
  if (!sessionId.value) {
    message.warning('请先选择会话后再上传图片')
    return
  }

  const attachment = createImageAttachment(file)
  imageAttachments.value.push(attachment)

  // 异步上传，不阻塞 UI（上传接口不依赖 session，草稿态也可上传）
  void uploadImageAttachment(attachment)
}

/**
 * 处理单个图片附件，更新 attachment 状态。
 *
 * 根据当前模型 delivery 方式分支：
 * - url：调用 POST /api/images 上传到对象存储，得到公网直链
 * - base64：本地 FileReader 读取为 data URL，不走网络上传
 *
 * 失败时不从数组移除（保留 error 状态供用户查看），用户可手动删除。
 */
async function uploadImageAttachment(attachment: ImageAttachment): Promise<void> {
  try {
    const target = imageAttachments.value.find((a) => a.id === attachment.id)
    if (!target) return

    if (currentDelivery.value.mode === 'base64') {
      // base64 投递：本地读取为 data URL，不走网络
      const dataUrl = await readFileAsDataUrl(attachment.file)
      target.status = 'uploaded'
      target.base64Data = dataUrl
      // remoteUrl 同步填充 data URL，供乐观预览与统一发送逻辑复用
      target.remoteUrl = dataUrl
    } else {
      // url 投递：上传到对象存储（provider 指定存储后端，缺省时后端回退第一个已配置 provider）
      const result = await uploadImage(attachment.file, currentDelivery.value.provider)
      const t = imageAttachments.value.find((a) => a.id === attachment.id)
      if (!t) return
      t.status = 'uploaded'
      t.remoteUrl = result.url
    }
  } catch (e) {
    const target = imageAttachments.value.find((a) => a.id === attachment.id)
    if (!target) return
    target.status = 'error'
    const errMsg = e instanceof Error ? e.message : String(e)
    target.error = errMsg
    message.error(`图片处理失败：${errMsg}`)
  }
}

/** 将 File 读取为 data URL（base64 编码），Promise 封装 FileReader */
function readFileAsDataUrl(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(reader.result as string)
    reader.onerror = () => reject(reader.error ?? new Error('文件读取失败'))
    reader.readAsDataURL(file)
  })
}

/**
 * 移除图片附件并释放 ObjectURL
 */
function removeImageAttachment(id: string): void {
  const idx = imageAttachments.value.findIndex((a) => a.id === id)
  if (idx !== -1) {
    URL.revokeObjectURL(imageAttachments.value[idx].thumbnailUrl)
    imageAttachments.value.splice(idx, 1)
  }
}

/**
 * 清空所有图片附件
 */
function clearImageAttachments(): void {
  imageAttachments.value.forEach((a) => URL.revokeObjectURL(a.thumbnailUrl))
  imageAttachments.value = []
}

/**
 * 点击图片按钮：触发文件选择。
 * 上传接口不依赖 session，草稿态（draft 会话）也能上传。
 */
function handleImageClick(): void {
  if (!canUploadImage.value) {
    message.warning('请先选择会话后再上传图片')
    return
  }
  fileInputRef.value?.click()
}

/**
 * 文件选择回调
 */
function handleFileSelect(e: Event): void {
  const input = e.target as HTMLInputElement
  const files = input.files
  if (!files) return
  Array.from(files).forEach((file) => addImageAttachment(file))
  input.value = ''
}

// ============ 点击/失焦 ============

function handleClick(): void {
  // 点击 contenteditable 时关闭已打开的 SlashMenu
  if (slashMenuOpen.value) {
    closeSlashMenu()
  }
}

function handleBlur(): void {
  // 失焦时关闭 SlashMenu
  // ponytail: SlashMenu 有 @mousedown.prevent，点击菜单项不会触发此处 blur
  closeSlashMenu()
}

// ============ 发送 ============

async function handleSend(): Promise<void> {
  if (!canSend.value) return

  const editable = editableRef.value
  if (!editable) return

  // 序列化 contenteditable 为 parts 数组
  const allParts = serializeContentEditable(editable)

  // 剥离 /help command parts（弹出 HelpPanel）
  const helpParts = allParts.filter(
    (p): p is CommandMessagePart => p.type === 'command' && p.name === 'help'
  )
  const remainingParts = allParts.filter(
    (p) => !(p.type === 'command' && p.name === 'help')
  )

  // 有 /help chip → 弹出帮助面板
  if (helpParts.length > 0) {
    showHelpPanel.value = true
  }

  // 提取已上传成功的图片附件（上传中/失败的附件不发送）
  // url 投递：remoteUrl 为公网直链；base64 投递：remoteUrl 为 data URL + base64Data 携带原始编码
  const attachments: AttachmentRef[] = imageAttachments.value
    .filter((a) => a.status === 'uploaded' && a.remoteUrl)
    .map((a) => ({
      type: 'image_url' as const,
      url: a.remoteUrl!,
      ...(a.base64Data ? { base64Data: a.base64Data } : {})
    }))

  // 剩余内容非空 或 有已上传图片附件 → 发送到后端
  if (remainingParts.length > 0 || attachments.length > 0) {
    const plainText = remainingParts.length > 0 ? partsToPlainText(remainingParts) : ''
    // 清空 contenteditable + 图片附件
    editable.textContent = ''
    clearImageAttachments()
    updateContentState()
    syncToStore()
    await sessionStore.sendMessage(plainText, remainingParts, attachments)
  } else if (helpParts.length > 0) {
    // 仅有 /help chip → 清空 contenteditable
    editable.textContent = ''
    updateContentState()
    syncToStore()
  }

  await nextTick()
  editableRef.value?.focus()
}

/** 将 parts 数组转为纯文本（用于乐观消息显示 + prompt 兜底）。
 *  skill part 转为 <yuemo_ref kind="skill" name="xxx"/> 标记、file part 转为 <yuemo_ref kind="file" path="..."/>
 *  标记，与后端 resolveParts 产出一致，保证乐观显示文本与 Prompted.prompt 严格相等（onPrompted 匹配成功）。
 */
function partsToPlainText(parts: MessagePart[]): string {
  return parts
    .map((p) => {
      if (p.type === 'text') return p.content
      if (p.type === 'skill') return `<yuemo_ref kind="skill" name="${p.name}"/>`
      if (p.type === 'command') return `/${p.name}`
      if (p.type === 'file') return `<yuemo_ref kind="${p.kind}" path="${p.rel}"/>`
      return ''
    })
    .join('')
}

async function handleInterrupt(): Promise<void> {
  await sessionStore.interruptCurrent()
}

/** 麦克风按钮 title（按加载/转写/说话/语音模式切换文案） */
const micTitle = computed(() => {
  if (micLoading.value) return '正在加载语音模型...'
  if (micTranscribing.value) return '正在转写语音...'
  if (micMode.value) {
    if (micIgnoreInput.value) return '已忽略语音输入（按 Space 恢复监听），点击退出语音模式'
    return micSpeaking.value ? '正在聆听，说完一句会自动发送（点击退出语音模式）' : '语音模式聆听中，请说话（点击退出）'
  }
  return '点击进入语音模式'
})

/**
 * 麦克风按钮点击：进入/退出语音模式。
 *
 * ponytail: 具体编排逻辑已收敛到 useVoiceController.toggleVoice()（与全局快捷键共用同一入口），
 * 此处仅做加载中防抖，避免按钮连点重复触发。
 */
async function handleMicClick(): Promise<void> {
  if (micLoading.value) return
  await voiceController.toggleVoice()
}

/**
 * TTS 按钮是否禁用：后端未配置任何 TTS provider 时才置灰。
 *
 * 当前会话关闭 TTS 后 enabled=false，但 hasTtsProvider 仍为 true，
 * 按钮可点击重新启用——避免"关闭后必须去设置页才能开启"的死锁。
 */
const ttsButtonDisabled = computed(() => !ttsStore.hasTtsProvider)

/** 切换当前会话 TTS 开关（委托 session store 持久化 per-session）。按钮 disabled 时 @click 不触发，无需再判。 */
async function handleTtsClick(): Promise<void> {
  try {
    await ttsStore.toggleTts(sessionStore.currentSessionId)
  } catch {
    message.error('切换 TTS 开关失败')
  }
}

function handleModelSelect(key: string | number): void {
  const modelKey = String(key)
  if (modelKey === MODEL_GOTO_KEY) {
    handleGotoConfigureModel()
    return
  }
  const model = modelStore.models.find((m) => `${m.provider}::${m.model}` === modelKey)
  if (model) {
    // 切换模型只影响当前 session 状态（草稿态更新前端 draftModel，已有会话调 PUT /api/session/:id/model），
    // 不再调 settingsConfigStore.changeDefaultModel 修改全局 defaultModel
    void sessionStore.switchModel(model.provider, model.model)
  }
}

async function handlePermissionModeSelect(key: string | number): Promise<void> {
  const mode = String(key) as PermissionMode
  const before = sessionStore.currentPermissionMode
  const sessionId = sessionStore.currentSessionId
  console.log('[InputBar][permission-mode] 用户点击切换权限模式', {
    sessionId,
    before,
    after: mode,
    isDraft: sessionStore.isCurrentDraft
  })
  try {
    await sessionStore.switchPermissionMode(mode)
    console.log('[InputBar][permission-mode] 切换权限模式成功', { sessionId, mode })
  } catch (e) {
    console.error('[InputBar][permission-mode] 切换权限模式失败', { sessionId, mode, error: e })
    message.error('切换权限模式失败')
  }
}

function handleToolModeSelect(key: string | number): void {
  const mode = String(key) as ToolMode
  const before = currentToolMode.value
  const sessionId = sessionStore.currentSessionId
  console.log('[InputBar][tool-mode] 用户点击切换工具模式', {
    sessionId,
    before,
    after: mode,
    isDraft: sessionStore.isCurrentDraft
  })

  // 草稿态：后端无 Session 实体、无已装载工具缓存，直接前端预选，无需二次确认
  if (sessionStore.isCurrentDraft) {
    sessionStore.setToolMode(mode)
    return
  }

  // 已有会话：中途切换会导致原工具 k-v 缓存全盘失效、需重新搜索加载，二次确认后调用后端接口
  const targetLabel = TOOL_MODES.find((m) => m.code === mode)?.desc ?? mode
  dialog.warning({
    title: '切换工具模式',
    content: `切换为「${targetLabel}」后，当前会话已装载的工具（k-v）缓存将全盘失效，需要重新搜索加载。是否继续？`,
    positiveText: '切换',
    negativeText: '取消',
    async onPositiveClick() {
      try {
        await sessionStore.switchToolMode(mode)
        console.log('[InputBar][tool-mode] 已有会话切换工具模式成功', { sessionId, mode })
      } catch (e) {
        console.error('[InputBar][tool-mode] 已有会话切换工具模式失败', { sessionId, mode, error: e })
        message.error('切换工具模式失败')
        return false
      }
    }
  })
}

async function handleRetry(): Promise<void> {
  await sessionStore.retryLastFailed()
  await nextTick()
  editableRef.value?.focus()
}

function handleDismissError(): void {
  sessionStore.clearLastError()
}
</script>

<template>
  <div class="input-bar-container">
    <!-- SSE 连接状态 banner -->
    <Transition name="error-banner">
      <div v-if="showSseStatusBanner" class="error-banner sse-status-banner" role="alert">
        <NIcon :size="16" class="error-icon"><AlertCircleOutline /></NIcon>
        <span class="error-text">{{ sseStatusText }}</span>
      </div>
    </Transition>
    <!-- 模型未配置提示条：有会话但未配置对话模型时的可行动引导 -->
    <Transition name="error-banner">
      <div v-if="showModelBlockBanner" class="error-banner model-block-banner" role="alert">
        <NIcon :size="16" class="error-icon"><ConstructOutline /></NIcon>
        <span class="error-text">{{ chatBlockReason?.message }}</span>
        <div class="error-actions">
          <NButton size="tiny" type="warning" ghost class="retry-btn" @click="handleGotoConfigureModel">
            去配置
          </NButton>
        </div>
      </div>
    </Transition>
    <!-- 错误 banner：ChatGPT 风格，输入框上方展示 + 重试 + 关闭 -->
    <Transition name="error-banner">
      <div v-if="showErrorBanner" class="error-banner" role="alert">
        <NIcon :size="16" class="error-icon"><AlertCircleOutline /></NIcon>
        <span class="error-text">{{ sessionStore.lastError }}</span>
        <div class="error-actions">
          <NButton
            v-if="canRetry"
            size="tiny"
            type="error"
            ghost
            class="retry-btn"
            @click="handleRetry"
          >
            <template #icon>
              <NIcon :size="14"><RefreshOutline /></NIcon>
            </template>
            重试
          </NButton>
          <button class="dismiss-btn" :aria-label="'关闭错误提示'" @click="handleDismissError">
            <NIcon :size="16"><CloseCircleOutline /></NIcon>
          </button>
        </div>
      </div>
    </Transition>

    <!-- 输入框卡片：草稿页带阴影浮层效果，聊天页紧贴底部 -->
    <div class="input-card" :class="{ 'floating': isCentered }">
      <!-- SlashMenu 浮层：显示在输入框正上方 -->
      <SlashMenu
        v-if="slashMenuOpen"
        ref="slashMenuRef"
        :items="allSlashItems"
        :recent-items="recentSlashItems"
        :query="slashMenuQuery"
        @select="handleSlashSelect"
        @close="handleSlashClose"
      />
      <!-- 隐藏的文件选择输入框 -->
      <input
        ref="fileInputRef"
        type="file"
        accept="image/*"
        multiple
        style="display: none"
        @change="handleFileSelect"
      />

      <!-- 语音实时识别气泡：火山引擎流式链路，边说边上屏（全量替换）。
           显示条件：语音模式且已有 partial 文本；说话中高亮，暂停时降淡提示等待最终结果。 -->
      <Transition name="partial-bubble">
        <div
          v-if="micMode && micPartialText"
          class="partial-bubble"
          :class="{ 'partial-idle': !micSpeaking }"
        >
          <NIcon :size="14" class="partial-icon"><MicOutline /></NIcon>
          <span class="partial-text">{{ micPartialText }}</span>
        </div>
      </Transition>

      <div class="input-bar">
        <!-- 图片附件预览区 -->
        <div v-if="imageAttachments.length > 0" class="attachments-area">
          <ImageAttachmentCard
            v-for="img in imageAttachments"
            :key="img.id"
            :attachment="img"
            @remove="removeImageAttachment"
          />
        </div>

        <!-- 输入区：contenteditable 富文本 -->
        <div class="input-wrapper">
          <div
            ref="editableRef"
            class="message-editable"
            :contenteditable="!micMode && chatBlockReason?.kind !== 'workspace'"
            data-empty="true"
            :data-placeholder="inputPlaceholder"
            :data-disabled="!sessionId || micMode"
            :data-voice-mode="micMode ? 'true' : 'false'"
            @keydown="handleKeydown"
            @input="handleInput"
            @compositionstart="handleCompositionStart"
            @compositionend="handleCompositionEnd"
            @paste="handlePaste"
            @click="handleClick"
            @blur="handleBlur"
          ></div>
        </div>

        <!-- 底部工具栏 -->
        <div class="input-toolbar">
          <div class="toolbar-left">
            <!-- 图片按钮（仅多模态模型显示） -->
            <NButton v-if="isMultimodalModel" quaternary size="tiny" class="tool-btn" @click="handleImageClick">
              <template #icon>
                <NIcon :size="18"><ImageOutline /></NIcon>
              </template>
            </NButton>
            <!-- 权限模式选择：短名按钮（与工具模式一致只显示前 4 字），图标随当前模式切换；
                 窄屏（<640px）折叠为仅图标，见 .permission-mode-btn 容器查询 -->
            <NDropdown
              :options="permissionModeOptions"
              :show-arrow="false"
              trigger="click"
              @select="handlePermissionModeSelect"
            >
              <NButton text size="tiny" class="mode-btn permission-mode-btn" :title="currentPermissionModeDesc">
                <NIcon :size="16"><component :is="currentPermissionModeIcon" /></NIcon>
                <span class="mode-name">{{ currentPermissionModeLabel }}</span>
                <NIcon :size="12" class="mode-chevron"><ChevronDownOutline /></NIcon>
              </NButton>
            </NDropdown>
            <!-- 工具管理模式选择（外观与权限/model 按钮完全一致；草稿态直接预选，已有会话经二次确认后中途切换，
                 切换将使已装载的工具 k-v 缓存全盘失效、下一 turn 按新模式重装，见 handleToolModeSelect）。
                 ponytail: 不用 NTooltip 包 NDropdown——嵌套 popover 下外层浮层的 trigger 引用依赖
                 naive-ui 跨组件同步链，断链后其常驻 mousemoveoutside 监听会持续抛
                 "Cannot read properties of null (reading 'contains')"；hover 说明改用原生 title，
                 与 mic/tts 按钮做法一致 -->
            <NDropdown
              :options="toolModeOptions"
              :show-arrow="false"
              trigger="click"
              @select="handleToolModeSelect"
            >
              <NButton text size="tiny" class="mode-btn" :title="currentToolModeDesc">
                <NIcon :size="16"><ConstructOutline /></NIcon>
                <span class="mode-name">{{ currentToolModeLabel }}</span>
                <NIcon :size="12"><ChevronDownOutline /></NIcon>
              </NButton>
            </NDropdown>
          </div>

          <div class="toolbar-right">
            <!-- 模型选择 -->
            <NDropdown
              :options="modelOptions"
              :show-arrow="false"
              trigger="click"
              @select="handleModelSelect"
            >
              <NButton text size="tiny" class="model-btn">
                <span class="model-name">{{ currentModelLabel }}</span>
                <NIcon :size="12"><ChevronDownOutline /></NIcon>
              </NButton>
            </NDropdown>

            <!-- 话筒/语音输入：进入语音模式后 VAD 自动分段录音 → 上传 → ASR 转写 → 自动提交到文字聊天流程。
                 语音模式（mic-mode）时按钮主色高亮；speaking 时更亮；transcribing 时保持高亮提示转写中；
                 与手动输入互斥（canSend 已禁用）；loading（首次拉 CDN 模型）时 disabled。 -->
            <NButton
              quaternary
              size="tiny"
              class="tool-btn mic-btn"
              :class="{
                'mic-mode': micMode,
                'mic-listening': micListening,
                'mic-speaking': micListening && micSpeaking,
                'mic-transcribing': micTranscribing
              }"
              :disabled="micLoading"
              :title="micTitle"
              @click="handleMicClick"
            >
              <template #icon>
                <NIcon :size="18">
                  <StopCircleOutline v-if="micMode" />
                  <MicOutline v-else />
                </NIcon>
              </template>
            </NButton>

            <!-- TTS 语音播报：切换当前会话 per-session TTS 开关（委托 session store 持久化）。
                 hasTtsProvider 决定按钮是否可点（后端无 provider 时置灰跳设置页）；
                 enabled 决定图标静音/喇叭 + title 文案。与麦克风联动（进入语音模式自动开启）。 -->
            <NButton
              quaternary
              size="tiny"
              class="tool-btn tts-btn"
              :class="{
                'tts-playing': ttsStore.playing && ttsStore.enabled,
                'tts-off': ttsButtonDisabled,
                'tts-disabled': ttsButtonDisabled
              }"
              :disabled="ttsButtonDisabled"
              :title="ttsButtonDisabled ? 'TTS 未配置（去设置页添加提供商）' : (ttsStore.enabled ? '点击关闭当前会话 TTS' : '点击启用当前会话 TTS')"
              @click="handleTtsClick"
            >
              <template #icon>
                <NIcon :size="18">
                  <VolumeMuteOutline v-if="!ttsStore.enabled" />
                  <VolumeHighOutline v-else />
                </NIcon>
              </template>
            </NButton>

            <!-- 发送/停止：有输入显发送（streaming 时点击自动先打断再发送），无输入+活跃对话显中断 -->
            <!-- 禁用态 tooltip 由外层 span 承载：Electron/Chromium 下原生 disabled 按钮不接收 pointer 事件，title 无法悬停显示 -->
            <span
              v-if="hasInput"
              :title="chatBlockReason?.kind === 'model' ? chatBlockReason.message : undefined"
            >
              <NButton
                size="tiny"
                :disabled="!canSend"
                @click="handleSend"
                class="send-btn"
                :class="{ 'can-send': canSend }"
              >
                <template #icon>
                  <NIcon :size="18"><ArrowUpOutline /></NIcon>
                </template>
              </NButton>
            </span>
            <NButton
              v-else-if="isStreaming"
              size="tiny"
              @click="handleInterrupt"
              class="send-btn stop-btn"
            >
              <template #icon>
                <NIcon :size="18"><StopCircleOutline /></NIcon>
              </template>
            </NButton>
          </div>
        </div>
      </div>
    </div>

    <!-- HelpPanel 帮助面板 -->
    <HelpPanel
      v-model:show="showHelpPanel"
      :workspace-id="sessionStore.currentWorkspaceId"
    />

    <!--
      底部扩展区：草稿会话或无任何会话时显示。
    -->
    <div v-if="isCentered && (sessionStore.isCurrentDraft || !sessionStore.currentSessionId)" class="extensions-bar">
      <div class="extension-slot extension-slot--before"></div>
      <div class="extension-item">
        <ProjectSelector />
      </div>
      <div class="extension-slot extension-slot--after"></div>
    </div>
  </div>
</template>

<style scoped>
.input-bar-container {
  display: flex;
  flex-direction: column;
  align-items: center;
  flex-shrink: 0;
  width: 100%;
}

/* 错误 banner：ChatGPT 风格，输入框上方 */
.error-banner {
  width: 100%;
  max-width: 768px;
  display: flex;
  align-items: center;
  gap: var(--spacing-sm, 8px);
  padding: 8px 12px;
  margin-bottom: 8px;
  background-color: rgba(239, 68, 68, 0.1);
  border: 1px solid rgba(239, 68, 68, 0.3);
  border-radius: 12px;
  color: #ef4444;
  font-size: var(--font-size-sm, 14px);
  box-sizing: border-box;
}

[data-theme='light'] .error-banner {
  background-color: rgba(239, 68, 68, 0.08);
  border-color: rgba(239, 68, 68, 0.25);
}

/* 模型未配置提示条：warning 色，区别于错误红 */
.model-block-banner {
  background-color: rgba(245, 158, 11, 0.12);
  border: 1px solid rgba(245, 158, 11, 0.35);
  color: #f59e0b;
}

[data-theme='light'] .model-block-banner {
  background-color: rgba(245, 158, 11, 0.1);
  border-color: rgba(245, 158, 11, 0.3);
}

.error-icon {
  flex-shrink: 0;
  color: #ef4444;
}

.error-text {
  flex: 1;
  min-width: 0;
  overflow-wrap: break-word;
  line-height: 1.4;
}

.error-actions {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.retry-btn {
  flex-shrink: 0;
}

.dismiss-btn {
  width: 24px;
  height: 24px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
  border: none;
  background: transparent;
  color: #ef4444;
  opacity: 0.7;
  cursor: pointer;
  transition: all var(--transition-fast, 150ms);
  padding: 0;
}

.dismiss-btn:hover {
  opacity: 1;
  background-color: rgba(239, 68, 68, 0.15);
}

/* 进出动画 */
.error-banner-enter-active,
.error-banner-leave-active {
  transition: all var(--transition-fast, 150ms) ease;
}

.error-banner-enter-from,
.error-banner-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}

/*
 * 输入卡片容器。
 */
.input-card {
  width: 100%;
  position: relative;
}

.input-card.floating {
  position: relative;
  z-index: 2;
}

/* 语音实时识别气泡：悬浮于输入卡片上方，边说边上屏 */
.partial-bubble {
  position: absolute;
  left: 18px;
  right: 18px;
  bottom: calc(100% + 8px);
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 14px;
  background-color: #1f1f1f;
  border: 1px solid #333333;
  border-radius: 14px;
  color: #e5e5e5;
  font-size: 15px;
  line-height: 1.5;
  box-shadow: 0 8px 32px rgba(0, 0, 0, 0.4);
}

[data-theme='light'] .partial-bubble {
  background-color: #ffffff;
  border-color: #e5e5e5;
  color: #171717;
  box-shadow: 0 8px 32px rgba(0, 0, 0, 0.12);
}

.partial-icon {
  flex-shrink: 0;
  margin-top: 2px;
  color: var(--color-error);
}

/* 暂停说话（等待最终结果）：降淡提示，区别于说话中的高亮 */
.partial-bubble.partial-idle {
  opacity: 0.7;
}

.partial-text {
  flex: 1;
  min-width: 0;
  overflow-wrap: break-word;
}

/* 气泡进出动画 */
.partial-bubble-enter-active,
.partial-bubble-leave-active {
  transition: all var(--transition-fast, 150ms) ease;
}

.partial-bubble-enter-from,
.partial-bubble-leave-to {
  opacity: 0;
  transform: translateY(4px);
}

/*
 * 输入栏外观统一（草稿页/聊天页共用同一套样式）。
 */
.input-bar {
  width: 100%;
  display: flex;
  flex-direction: column;
  background-color: #171717;
  border: 1px solid #333333;
  border-radius: 24px;
  transition: border-color var(--transition-fast);
}

[data-theme='light'] .input-bar {
  background-color: #ffffff;
  border-color: #e5e5e5;
}

/* 仅草稿页（floating）模式下添加浮层阴影 */
.input-card.floating .input-bar {
  box-shadow: 0 8px 32px rgba(0, 0, 0, 0.4), 0 2px 8px rgba(0, 0, 0, 0.3);
}

[data-theme='light'] .input-card.floating .input-bar {
  box-shadow: 0 8px 32px rgba(0, 0, 0, 0.1), 0 2px 8px rgba(0, 0, 0, 0.06);
}

.input-bar:focus-within {
  border-color: #525252;
}

[data-theme='light'] .input-bar:focus-within {
  border-color: #a3a3a3;
}

/* 图片附件预览区 */
.attachments-area {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding: 12px 18px 0;
}

.input-wrapper {
  padding: 12px 18px 4px;
}

/*
 * contenteditable 输入区域。
 * 替代原 NInput textarea，支持富文本（chip 组件）。
 * autosize：min-height 3 行，max-height 8 行，超出滚动。
 */
.message-editable {
  width: 100%;
  min-height: 76px;  /* ~3 行：16px * 1.6 * 3 */
  max-height: 200px; /* ~8 行：16px * 1.6 * 8 */
  overflow-y: auto;
  font-size: 16px;
  line-height: 1.6;
  color: #e5e5e5;
  outline: none;
  word-wrap: break-word;
  white-space: pre-wrap;
  position: relative;
}

[data-theme='light'] .message-editable {
  color: #171717;
}

/* placeholder：通过 data-empty 属性控制，比 :empty 更可靠 */
.message-editable[data-empty='true']::before {
  content: attr(data-placeholder);
  color: #737373;
  pointer-events: none;
}

[data-theme='light'] .message-editable[data-empty='true']::before {
  color: #a3a3a3;
}

/* 禁用态（无 session 时） */
.message-editable[data-disabled='true'] {
  opacity: 0.5;
  cursor: not-allowed;
}

/* 语音模式：输入区禁用态（手动输入互斥） */
.message-editable[data-voice-mode='true'] {
  opacity: 0.5;
  cursor: default;
}

.input-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 10px 10px 10px;
}

.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 2px;
}

.tool-btn {
  width: 34px;
  height: 34px;
  padding: 0;
  border-radius: 8px;
  color: #a3a3a3;
}

[data-theme='light'] .tool-btn {
  color: #737373;
}

.tool-btn:hover {
  color: #e5e5e5;
  background-color: rgba(255, 255, 255, 0.08);
}

[data-theme='light'] .tool-btn:hover {
  color: #171717;
  background-color: rgba(0, 0, 0, 0.06);
}

/* TTS 按钮状态样式 */
/* 后端未启用：置灰 + 禁用 hover 效果 */
.tts-btn.tts-disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.tts-btn.tts-disabled:hover {
  color: var(--text-tertiary);
  background-color: transparent;
}

/* 关闭态：error 色系（TTS 未启用时显示） */
.tts-btn.tts-off {
  color: var(--color-error);
}

.tts-btn.tts-off:hover {
  color: var(--color-error);
  background-color: var(--color-error-bg);
}

/* 播放中：主色高亮 + 脉冲动画 */
.tts-btn.tts-playing {
  color: var(--color-primary);
  animation: tts-pulse 1.5s ease-in-out infinite;
}

.tts-btn.tts-playing:hover {
  color: var(--color-primary-pressed);
  background-color: var(--color-primary-bg-hover);
}

/* ponytail: keyframe 内 rgba 通道无法从 --color-primary 提取，保持硬编码 primary 色值 */
@keyframes tts-pulse {
  0%, 100% {
    box-shadow: 0 0 0 0 rgba(59, 130, 246, 0.5);
  }
  50% {
    box-shadow: 0 0 0 6px rgba(59, 130, 246, 0);
  }
}

/* 麦克风按钮状态样式（语音输入） */
/* 语音模式：主色高亮（区别于 listening 的红色脉冲），表示已进入语音模式、手动输入互斥 */
.mic-btn.mic-mode {
  color: var(--color-primary);
  background-color: var(--color-primary-bg-hover);
}

/* 监听中：红色脉冲（区别于 TTS 的蓝色脉冲），表示正在录音 */
.mic-btn.mic-listening {
  color: var(--color-error);
  animation: mic-pulse 1.5s ease-in-out infinite;
}

.mic-btn.mic-listening:hover {
  color: var(--color-error);
  background-color: var(--color-error-bg);
}

/* 正在说话：脉冲更急促，提示用户语音正在被采集 */
.mic-btn.mic-speaking {
  animation-duration: 0.8s;
}

/* 转写中：保持高亮（不脉冲），提示上传+ASR roundtrip 进行中 */
.mic-btn.mic-transcribing {
  color: var(--color-primary);
  animation: none;
}

/* ponytail: keyframe rgba 通道无法从 --color-error 提取，保持硬编码 error 色值 */
@keyframes mic-pulse {
  0%, 100% {
    box-shadow: 0 0 0 0 rgba(239, 68, 68, 0.5);
  }
  50% {
    box-shadow: 0 0 0 6px rgba(239, 68, 68, 0);
  }
}

.model-btn {
  height: 34px;
  padding: 0 8px 0 10px;
  border-radius: 8px;
  color: #d4d4d4;
  font-size: 15px;
  gap: 4px;
  font-weight: 500;
}

[data-theme='light'] .model-btn {
  color: #262626;
}

.model-btn:hover {
  color: #fafafa;
  background-color: rgba(255, 255, 255, 0.08);
}

[data-theme='light'] .model-btn:hover {
  color: #171717;
  background-color: rgba(0, 0, 0, 0.06);
}

.model-name {
  font-weight: 600;
  letter-spacing: 0.2px;
}

/* 权限模式按钮：样式与 .model-btn 严格一致（颜色/字号/字重/padding 统一） */
.mode-btn {
  height: 34px;
  padding: 0 8px 0 10px;
  border-radius: 8px;
  color: #d4d4d4;
  font-size: 15px;
  gap: 4px;
  font-weight: 500;
}

[data-theme='light'] .mode-btn {
  color: #262626;
}

.mode-btn:hover {
  color: #fafafa;
  background-color: rgba(255, 255, 255, 0.08);
}

[data-theme='light'] .mode-btn:hover {
  color: #171717;
  background-color: rgba(0, 0, 0, 0.06);
}

.mode-name {
  font-weight: 600;
  letter-spacing: 0.2px;
}

/* 中间栏（chat-card）较窄（<640px）时：权限模式按钮折叠为仅图标（隐藏文字+箭头），
   避免工具栏溢出放不下全部内容。容器查询基于中间栏实际宽度而非窗口宽度，
   容器由 AppLayout 的 .chat-card 设置 container-type: inline-size 提供。 */
@container (max-width: 640px) {
  .permission-mode-btn {
    padding: 0 6px;
  }
  .permission-mode-btn .mode-name,
  .permission-mode-btn .mode-chevron {
    display: none;
  }
}

.send-btn {
  width: 42px;
  height: 36px;
  padding: 0;
  margin-left: 6px;
  border-radius: 12px;
  background-color: #312e81;
  color: rgba(255, 255, 255, 0.4);
  transition: all var(--transition-fast);
}

.send-btn:hover {
  background-color: #3730a3;
}

.send-btn.can-send {
  background-color: #3730a3;
  color: #ffffff;
}

.send-btn.can-send:hover {
  background-color: #4338ca;
}

.stop-btn {
  background-color: #dc2626 !important;
  color: white !important;
}

.stop-btn:hover {
  background-color: #b91c1c !important;
}

/*
 * 底部扩展区。
 */
.extensions-bar {
  width: 100%;
  margin-top: -14px;
  padding: 20px 14px 10px;
  background-color: var(--bg-sidebar, #252526);
  border: 1px solid var(--border-color, rgba(255, 255, 255, 0.08));
  border-top: none;
  border-radius: 0 0 24px 24px;
  box-sizing: border-box;
  display: flex;
  align-items: center;
  gap: 4px;
  position: relative;
  z-index: 1;
}

[data-theme='light'] .extensions-bar {
  background-color: var(--bg-sidebar, #e3e3e3);
  border-color: var(--border-color, rgba(0, 0, 0, 0.08));
  border-top: none;
}

.extension-slot {
  display: flex;
  align-items: center;
  flex-shrink: 0;
}

.extension-slot--before:empty,
.extension-slot--after:empty {
  display: none;
}

.extension-item {
  display: flex;
  align-items: center;
}

.extensions-bar :deep(.project-trigger) {
  background-color: transparent;
  padding: 6px 10px;
  font-size: 15px;
  border-radius: 10px;
}

.extensions-bar :deep(.project-trigger:hover) {
  background-color: rgba(255, 255, 255, 0.06);
}

[data-theme='light'] .extensions-bar :deep(.project-trigger:hover) {
  background-color: rgba(0, 0, 0, 0.04);
}
</style>

<!--
  非 scoped 样式：chip 组件样式。
  chip 通过 chipDom.ts 的 renderChipHTML 生成为原生 HTML 插入 contenteditable，
  不经过 Vue 渲染，因此 scoped 样式（带 data-v-xxx 属性）无法命中。
  此处用非 scoped 样式接管 .command-chip 选择器。
-->
<style>
.command-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 6px;
  user-select: none;
  -webkit-user-select: none;
  cursor: default;
  vertical-align: baseline;
  white-space: nowrap;
  font-size: 0.9em;
  line-height: 1.5;
  margin: 0 1px;
}

/* 技能 chip：蓝色主题 */
.command-chip[data-chip-type="skill"] {
  background-color: rgba(59, 130, 246, 0.15);
  color: #3b82f6;
}

/* 命令 chip：紫色主题 */
.command-chip[data-chip-type="command"] {
  background-color: rgba(139, 92, 246, 0.15);
  color: #8b5cf6;
}

[data-theme='light'] .command-chip[data-chip-type="skill"] {
  background-color: rgba(59, 130, 246, 0.1);
}

[data-theme='light'] .command-chip[data-chip-type="command"] {
  background-color: rgba(139, 92, 246, 0.1);
}

/* 文件 chip：绿色主题 */
.command-chip[data-chip-type="file"] {
  background-color: rgba(34, 197, 94, 0.15);
  color: #22c55e;
}

/* 目录 chip：橙色主题 */
.command-chip[data-chip-type="directory"] {
  background-color: rgba(245, 158, 11, 0.15);
  color: #f59e0b;
}

[data-theme='light'] .command-chip[data-chip-type="file"] {
  background-color: rgba(34, 197, 94, 0.1);
}

[data-theme='light'] .command-chip[data-chip-type="directory"] {
  background-color: rgba(245, 158, 11, 0.1);
}

.command-chip .chip-icon {
  display: inline-flex;
  align-items: center;
  line-height: 1;
}

.command-chip .chip-icon svg {
  width: 1em;
  height: 1em;
  display: block;
}

.command-chip .chip-name {
  font-weight: 500;
  color: inherit;
}

/* scope 标签（模拟 NTag 样式） */
.command-chip .chip-scope {
  display: inline-flex;
  align-items: center;
  padding: 0 5px;
  font-size: 0.8em;
  line-height: 1.4;
  border-radius: 4px;
  color: #fff;
  margin-left: 2px;
}

.command-chip .chip-scope.n-tag--info-type {
  background-color: rgba(59, 130, 246, 0.7);
}

.command-chip .chip-scope.n-tag--success-type {
  background-color: rgba(34, 197, 94, 0.7);
}

.command-chip .chip-scope.n-tag--warning-type {
  background-color: rgba(245, 158, 11, 0.7);
}
</style>
