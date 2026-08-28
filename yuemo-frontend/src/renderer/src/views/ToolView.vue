<!--
  工具视图：转义字符清理
  - 外层：多个工作区 Tab，可点击 "+" 新增；右上角小按钮关闭；双击标题可重命名
  - 内层（每个工作区）：
      · 文本：可编辑输入框，粘贴含 \r \n 等转义序列的原始文本
      · 清理转义字符：只读展示还原转义序列后的内容
  - 转化范围：还原 JSON 标准转义序列 \n \r \t \" \\ \/ \b \f
  - 数据自动持久化到 localStorage（防抖 500ms），重启后恢复所有 Tab 及内容
-->
<script setup lang="ts">
import { ref, watch, nextTick } from 'vue'
import { NTabs, NTabPane, NInput } from 'naive-ui'

// 暴露组件名，供 AppLayout 的 keep-alive :include 精准缓存
defineOptions({ name: 'ToolView' })

/** 单个工作区 */
interface Workspace {
  id: number
  title: string
  rawText: string
  /** 内层 tab 激活状态 */
  innerTab: 'text' | 'converted'
}

/** localStorage 持久化结构 */
interface PersistedState {
  workspaces: Workspace[]
  nextId: number
  activeId: number
}

const STORAGE_KEY = 'yuemo.toolView.workspaces'
const SAVE_DEBOUNCE_MS = 500

/**
 * 从 localStorage 同步加载初始状态。
 * ponytail: Electron 渲染进程无 SSR，setup 顶层可同步访问 localStorage，
 * 这样初始化即为持久化值，避免先渲染默认值再覆盖的闪烁。
 */
function loadPersisted(): PersistedState | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) return null
    const data = JSON.parse(raw) as PersistedState
    // 数据结构自检：非空数组才采用，否则回退默认值
    if (!Array.isArray(data.workspaces) || data.workspaces.length === 0) return null
    return data
  } catch {
    // 损坏数据忽略，回退默认值
    return null
  }
}

const persisted = loadPersisted()

/** 工作区自增 id（恢复持久化值，避免 id 冲突） */
let nextId = persisted?.nextId ?? 1

/** 工作区列表 */
const workspaces = ref<Workspace[]>(
  persisted?.workspaces ?? [{ id: nextId++, title: '文本1', rawText: '', innerTab: 'text' }]
)

/** 当前激活的工作区 id */
const activeId = ref<number>(
  persisted && persisted.activeId && workspaces.value.some((w) => w.id === persisted.activeId)
    ? persisted.activeId
    : workspaces.value[0].id
)

/* === 标题双击编辑 === */
/** 正在编辑标题的 workspace id（null 表示无编辑） */
const editingId = ref<number | null>(null)
/** 编辑中的临时标题文本 */
const editingTitle = ref('')
/** NInput 实例引用（函数 ref 绑定，避免 v-for 内字符串 ref 被收集成数组） */
const titleInputRef = ref<{ focus: () => void } | null>(null)

function setTitleInputRef(el: unknown): void {
  titleInputRef.value = (el as { focus: () => void } | null) ?? null
}

function startEdit(ws: Workspace): void {
  editingId.value = ws.id
  editingTitle.value = ws.title
  nextTick(() => titleInputRef.value?.focus())
}

function commitEdit(): void {
  if (editingId.value === null) return
  const ws = workspaces.value.find((w) => w.id === editingId.value)
  if (ws) {
    const t = editingTitle.value.trim()
    // 空值保留原标题，避免无标题 tab
    if (t) ws.title = t
  }
  editingId.value = null
}

function cancelEdit(): void {
  editingId.value = null
}

/* === localStorage 自动持久化（防抖） === */
let saveTimer: ReturnType<typeof setTimeout> | null = null
function scheduleSave(): void {
  if (saveTimer) clearTimeout(saveTimer)
  saveTimer = setTimeout(saveNow, SAVE_DEBOUNCE_MS)
}
function saveNow(): void {
  try {
    localStorage.setItem(
      STORAGE_KEY,
      JSON.stringify({
        workspaces: workspaces.value,
        nextId,
        activeId: activeId.value
      })
    )
  } catch {
    // 忽略写入失败（如配额超限），不影响使用
  }
}

// 深度监听 workspaces + activeId 变化，自动保存
watch([workspaces, activeId], scheduleSave, { deep: true })

/**
 * 还原 JSON 标准转义序列
 * 单次正则扫描，顺序无关，不会重复处理
 * 未知转义（如 \x）保留原样
 */
function unescape(s: string): string {
  return s.replace(/\\(.)/g, (m, c) => {
    switch (c) {
      case 'n': return '\n'
      case 'r': return '\r'
      case 't': return '\t'
      case '"': return '"'
      case '\\': return '\\'
      case '/': return '/'
      case 'b': return '\b'
      case 'f': return '\f'
      default: return m
    }
  })
}

/** 新增工作区 */
function handleAdd(): void {
  const idx = workspaces.value.length + 1
  const ws: Workspace = { id: nextId++, title: `文本${idx}`, rawText: '', innerTab: 'text' }
  workspaces.value.push(ws)
  activeId.value = ws.id
}

/** 关闭工作区（至少保留一个）。naive-ui @close 回调传入 tab 的 name */
function handleClose(name: number | string): void {
  const id = Number(name)
  const idx = workspaces.value.findIndex((w) => w.id === id)
  if (idx === -1) return
  workspaces.value.splice(idx, 1)
  // 全部关完则自动补一个空的
  if (workspaces.value.length === 0) {
    const ws: Workspace = { id: nextId++, title: '文本1', rawText: '', innerTab: 'text' }
    workspaces.value.push(ws)
    activeId.value = ws.id
    return
  }
  // 关闭的是当前激活项时，切到相邻工作区
  if (activeId.value === id) {
    const newIdx = Math.min(idx, workspaces.value.length - 1)
    activeId.value = workspaces.value[newIdx].id
  }
}
</script>

<template>
  <div class="tool-view">
    <!-- 外层：工作区 Tab（可新增 / 可关闭；双击标题可重命名） -->
    <NTabs
      v-model:value="activeId"
      type="card"
      closable
      addable
      :tab-style="{ minWidth: '180px' }"
      class="workspace-tabs"
      @close="handleClose"
      @add="handleAdd"
    >
      <NTabPane
        v-for="ws in workspaces"
        :key="ws.id"
        :name="ws.id"
        display-directive="show"
      >
        <!-- 自定义 tab 标题：双击进入编辑，回车/失焦确认，Esc 取消 -->
        <template #tab>
          <NInput
            v-if="editingId === ws.id"
            :ref="setTitleInputRef"
            v-model:value="editingTitle"
            size="tiny"
            autofocus
            style="width: 140px"
            @blur="commitEdit"
            @keyup.enter="commitEdit"
            @keyup.esc="cancelEdit"
          />
          <span v-else class="tab-title-text" @dblclick="startEdit(ws)">{{ ws.title }}</span>
        </template>

        <!-- 内层：文本 / 清理转义字符 -->
        <NTabs
          v-model:value="ws.innerTab"
          type="line"
          animated
          class="inner-tabs"
          pane-wrapper-class="inner-pane-wrapper"
          pane-class="inner-pane"
        >
          <NTabPane name="text" tab="文本">
            <NInput
              v-model:value="ws.rawText"
              type="textarea"
              placeholder="粘贴含 \r \n 等转义字符的文本…"
              class="tool-input"
            />
          </NTabPane>
          <NTabPane name="converted" tab="清理转义字符">
            <NInput
              :value="unescape(ws.rawText)"
              type="textarea"
              readonly
              placeholder="清理转义字符后的内容将在此显示"
              class="tool-input"
            />
          </NTabPane>
        </NTabs>
      </NTabPane>
    </NTabs>
  </div>
</template>

<style scoped>
.tool-view {
  height: 100%;
  display: flex;
  flex-direction: column;
  padding: var(--spacing-lg);
  box-sizing: border-box;
}

/* 外层工作区 Tab 撑满 */
.workspace-tabs {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.workspace-tabs :deep(.n-tab-pane) {
  height: 100%;
}

/* tab 标题文本：双击可编辑 */
.tab-title-text {
  cursor: pointer;
  user-select: none;
}

/* 内层 Tab 撑满外层 pane */
.inner-tabs {
  height: 100%;
  display: flex;
  flex-direction: column;
}

.inner-tabs :deep(.n-tab-pane) {
  height: 100%;
}

.inner-tabs :deep(.inner-pane-wrapper) {
  flex: 1;
  min-height: 0;
}

.inner-tabs :deep(.inner-pane) {
  height: 100%;
}

/* 输入框撑满内层 pane */
.tool-input {
  height: 100%;
}

.tool-input :deep(textarea) {
  height: 100% !important;
  font-family: 'JetBrains Mono', 'Fira Code', monospace;
  font-size: 13px;
}
</style>
