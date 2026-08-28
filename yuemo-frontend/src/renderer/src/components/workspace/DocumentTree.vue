<!--
  文档树组件：支持 popover（小弹窗）和 inline（侧边栏全宽）两种模式。

  - 接收 cwd（工作区根目录绝对路径），挂载时通过 IPC 拉取文件树
  - 用 naive-ui 的 NTree 展示，目录优先 + 字母序（主进程已排好）
  - 点击文件节点 emit('select', filePath)，由父组件负责打开右边栏 FilePreview
  - 点击目录节点切换展开/折叠（NTree 内置）
  - 右键文件/目录节点弹出菜单：刷新 / 添加到聊天框 / 复制路径 / 在文件管理器中显示 / 打开
  - variant='popover'：固定宽高，用于小弹窗
  - variant='inline'：自适应父容器宽高，用于侧边栏文档视图
  - 文件夹展开/折叠显示不同图标，文件根据扩展名显示不同颜色
  - 懒加载：仅加载当前层，点击目录展开时才请求该目录的子节点（与主流 IDE 一致）

  数据来源：window.electronAPI.listFileTree(cwd) → FileTreeNode[]
-->
<script setup lang="ts">
import { h, onMounted, ref, watch, type VNodeChild, type HTMLAttributes } from 'vue'
import { NIcon, NTree, NSpin, NEmpty, NDropdown, useMessage, type DropdownOption } from 'naive-ui'
import type { TreeOption } from 'naive-ui'
import {
  FolderOutline,
  FolderOpenOutline,
  DocumentTextOutline,
  LogoJavascript,
  LogoVue,
  LogoHtml5,
  LogoCss3,
  CodeSlashOutline,
  ImageOutline,
  SettingsOutline,
  ChatbubbleEllipsesOutline,
  CopyOutline,
  OpenOutline,
  RefreshOutline
} from '@vicons/ionicons5'
import type { FileTreeNode } from '@shared/ipc'
import { insertInputReference } from '@renderer/composables/useInputReference'
import { useCopy } from '@renderer/composables/useCopy'
import { toRelativePath } from '@renderer/utils/relPath'

const props = withDefaults(defineProps<{
  cwd: string
  variant?: 'popover' | 'inline'
}>(), {
  variant: 'popover'
})

const emit = defineEmits<{
  (e: 'select', filePath: string): void
}>()

interface FileTreeOption extends TreeOption {
  _type: 'directory' | 'file'
  _ext: string
  _name: string
}

const loading = ref(false)
const treeData = ref<FileTreeOption[]>([])
const errorMsg = ref<string | null>(null)
const expandedKeys = ref<Set<string>>(new Set())

/** 右键菜单状态：显示坐标 + 目标节点（文件/目录） */
const contextMenu = ref<{ show: boolean; x: number; y: number; node: FileTreeOption | null }>({
  show: false, x: 0, y: 0, node: null
})
const { copy } = useCopy()
const message = useMessage()

/** 文件扩展名 → 图标组件 + 颜色 映射（ponytail: 只覆盖常见类型，其余用通用文档图标） */
const FILE_ICON_MAP: Record<string, { icon: unknown; color: string }> = {
  '.java': { icon: CodeSlashOutline, color: '#b07219' },
  '.ts': { icon: CodeSlashOutline, color: '#3178c6' },
  '.js': { icon: LogoJavascript, color: '#f7df1e' },
  '.tsx': { icon: CodeSlashOutline, color: '#3178c6' },
  '.jsx': { icon: LogoJavascript, color: '#f7df1e' },
  '.vue': { icon: LogoVue, color: '#42b883' },
  '.html': { icon: LogoHtml5, color: '#e34f26' },
  '.css': { icon: LogoCss3, color: '#1572b6' },
  '.scss': { icon: LogoCss3, color: '#cc6699' },
  '.less': { icon: LogoCss3, color: '#1d365d' },
  '.json': { icon: SettingsOutline, color: '#cbcb41' },
  '.md': { icon: DocumentTextOutline, color: '#519aba' },
  '.yml': { icon: SettingsOutline, color: '#cb171e' },
  '.yaml': { icon: SettingsOutline, color: '#cb171e' },
  '.xml': { icon: CodeSlashOutline, color: '#e37933' },
  '.sql': { icon: CodeSlashOutline, color: '#e38c00' },
  '.py': { icon: CodeSlashOutline, color: '#3572A5' },
  '.go': { icon: CodeSlashOutline, color: '#00ADD8' },
  '.rs': { icon: CodeSlashOutline, color: '#dea584' },
  '.png': { icon: ImageOutline, color: '#a074c4' },
  '.jpg': { icon: ImageOutline, color: '#a074c4' },
  '.jpeg': { icon: ImageOutline, color: '#a074c4' },
  '.gif': { icon: ImageOutline, color: '#a074c4' },
  '.svg': { icon: ImageOutline, color: '#ffb13b' },
  '.ico': { icon: ImageOutline, color: '#cbcb41' }
}

function getFileIcon(name: string): { icon: unknown; color: string } {
  const lower = name.toLowerCase()
  const dotIdx = lower.lastIndexOf('.')
  if (dotIdx === -1) return { icon: DocumentTextOutline, color: '#8b949e' }
  const ext = lower.slice(dotIdx)
  return FILE_ICON_MAP[ext] ?? { icon: DocumentTextOutline, color: '#8b949e' }
}

function toTreeOption(node: FileTreeNode): FileTreeOption {
  return {
    key: node.path,
    label: node.name,
    // 目录节点 isLeaf=false 才显示展开箭头并触发 on-load 懒加载；
    // 关键：初始不携带 children（undefined → shallowLoaded=false），naive-ui 才会
    // 在展开时走 on-load 拉取下一层。空目录展开后 on-load 返回空数组，children 置为 [] 即可收起。
    isLeaf: node.type === 'file',
    _type: node.type,
    _ext: node.type === 'file' ? (node.name.includes('.') ? node.name.slice(node.name.lastIndexOf('.')) : '') : '',
    _name: node.name
  }
}

/** naive-ui NTree 懒加载回调：展开目录时请求其子节点并填充。 */
async function handleLoad(node: TreeOption): Promise<void> {
  const typed = node as FileTreeOption
  const children = await window.electronAPI.listFileTree(String(node.key))
  // 直接替换节点 children 并整体覆写 treeData，naive-ui 会自动 reflash
  typed.children = children.map(toTreeOption)
  treeData.value = [...treeData.value]
}

async function load(): Promise<void> {
  if (!props.cwd) {
    treeData.value = []
    return
  }
  loading.value = true
  errorMsg.value = null
  try {
    const rawNodes = await window.electronAPI.listFileTree(props.cwd)
    // cwd 作为根节点显示（IDEA 风格：项目名作为树的第一层，而非直接平铺其子项）
    const rootName = props.cwd.split(/[\\/]/).pop() || props.cwd
    treeData.value = [{
      key: props.cwd,
      label: rootName,
      isLeaf: false,
      children: rawNodes.map(toTreeOption),
      _type: 'directory',
      _ext: '',
      _name: rootName
    }]
    // 根节点默认展开
    expandedKeys.value = new Set([props.cwd])
  } catch (e) {
    errorMsg.value = e instanceof Error ? e.message : String(e)
    treeData.value = []
  } finally {
    loading.value = false
  }
}

/**
 * 刷新文件树：保留当前展开状态，重新拉取根级与所有「展开过」目录的子节点，
 * 解决「外部新增/删除文件后，文件树无法即时反映磁盘变化」的问题。
 *
 * 递归基于 expandedKeys 判断：只重拉展开过的目录，未展开的目录保持懒加载占位
 * （children 为 undefined），待用户展开时再走 on-load 拉取，避免全量重扫。
 */
async function refresh(): Promise<void> {
  if (!props.cwd) return
  if (treeData.value.length === 0) {
    await load()
    return
  }
  async function reloadIfExpanded(node: FileTreeOption): Promise<void> {
    if (node._type !== 'directory' || !expandedKeys.value.has(node.key as string)) return
    const raw = await window.electronAPI.listFileTree(String(node.key))
    node.children = raw.map(toTreeOption)
    await Promise.all(node.children.map((c) => reloadIfExpanded(c as FileTreeOption)))
  }
  await reloadIfExpanded(treeData.value[0])
  treeData.value = [...treeData.value]
}

/**
 * NTree node-props 回调：为每个节点附加 DOM 属性/事件。
 *
 * naive-ui NTree 没有 node-click 事件，处理节点点击的官方方式是通过 node-props
 * 为节点附加 onClick。block-line=true 时 nodeProps 附加到整行节点 div 上。
 *
 * - 文件节点：onClick → emit('select', filePath)；目录节点：不干预，保留 NTree 默认展开/折叠（expandOnClick）
 * - 文件/目录节点均附加 onContextmenu → 弹出右键菜单（添加到聊天框/复制路径/显示/打开）
 */
function nodeProps({ option }: { option: TreeOption }): HTMLAttributes & Record<string, unknown> {
  const typed = option as FileTreeOption
  if (typed._type === 'file' || typed._type === 'directory') {
    return {
      onClick: (): void => {
        if (typed._type === 'file') emit('select', String(typed.key))
      },
      onContextmenu: (e: MouseEvent): void => {
        e.preventDefault()
        contextMenu.value = { show: true, x: e.clientX, y: e.clientY, node: typed }
      }
    }
  }
  return {}
}

/** NDropdown 选项图标渲染工厂（与 Sidebar.vue 的 renderMenuIcon 一致） */
function renderMenuIcon(icon: unknown): () => import('vue').VNodeChild {
  return () => h(NIcon, { size: 16 }, { default: () => h(icon as never) })
}

/** 文件/目录右键菜单选项 */
const fileMenuOptions: DropdownOption[] = [
  { label: '刷新', key: 'refresh', icon: renderMenuIcon(RefreshOutline) },
  { label: '添加到聊天框', key: 'add-to-chat', icon: renderMenuIcon(ChatbubbleEllipsesOutline) },
  { label: '复制路径', key: 'copy-path', icon: renderMenuIcon(CopyOutline) },
  { label: '在文件管理器中显示', key: 'show-in-folder', icon: renderMenuIcon(FolderOpenOutline) },
  { label: '打开', key: 'open', icon: renderMenuIcon(OpenOutline) }
]

/**
 * 右键菜单选择处理：按 key 派发。
 * - refresh：重新拉取文件树（保留展开状态）
 * - add-to-chat：插入引用 chip 到聊天输入框（InputBar 未挂载时提示先进入聊天页）
 * - copy-path：复制相对路径（相对 cwd；不在 cwd 内则回退绝对路径）
 * - show-in-folder：系统文件管理器中定位
 * - open：系统默认应用打开
 */
function handleFileMenuSelect(key: string | number): void {
  const node = contextMenu.value.node
  contextMenu.value.show = false
  if (!node) return
  const absPath = String(node.key)
  if (key === 'refresh') {
    void refresh().catch(() => message.error('刷新文件树失败'))
  } else if (key === 'add-to-chat') {
    const rel = toRelativePath(absPath, props.cwd) ?? absPath
    const kind = node._type === 'directory' ? 'directory' : 'file'
    const inserted = insertInputReference({ kind, path: absPath, rel })
    if (!inserted) message.warning('请先进入聊天页，再添加文件引用')
  } else if (key === 'copy-path') {
    const rel = toRelativePath(absPath, props.cwd) ?? absPath
    void copy('path', rel)
  } else if (key === 'show-in-folder') {
    void window.electronAPI.showItemInFolder(absPath)
  } else if (key === 'open') {
    void window.electronAPI.openFile(absPath)
  }
}

/** 监听展开/折叠变化，更新 expandedKeys */
function handleExpandedKeysChange(keys: Array<string | number>): void {
  expandedKeys.value = new Set(keys.filter((k): k is string => typeof k === 'string'))
}

function renderLabel({ option }: { option: TreeOption }): VNodeChild {
  const typed = option as FileTreeOption
  let iconComp: unknown
  let iconColor: string
  if (typed._type === 'directory') {
    const isExpanded = expandedKeys.value.has(typed.key as string)
    iconComp = isExpanded ? FolderOpenOutline : FolderOutline
    iconColor = '#dcb67a'
  } else {
    const fi = getFileIcon(typed._name)
    iconComp = fi.icon
    iconColor = fi.color
  }
  return h('span', { class: 'tree-node-label' }, [
    h(NIcon, { size: 14, class: 'tree-node-icon', color: iconColor }, { default: () => h(iconComp as never) }),
    h('span', { class: 'tree-node-name', title: option.label as string }, option.label as string)
  ])
}

onMounted(load)
watch(() => props.cwd, load)
</script>

<template>
  <div class="document-tree" :class="{ 'is-inline': variant === 'inline' }">
    <div v-if="loading" class="tree-status">
      <NSpin :size="14" />
      <span>加载文件树...</span>
    </div>
    <div v-else-if="errorMsg" class="tree-status tree-error">
      加载失败：{{ errorMsg }}
    </div>
    <NTree
      v-else-if="treeData.length > 0"
      :data="treeData"
      :block-line="true"
      :expand-on-click="true"
      :remote="true"
      :on-load="handleLoad"
      :render-label="renderLabel"
      :node-props="nodeProps"
      :expanded-keys="Array.from(expandedKeys)"
      :on-update:expanded-keys="handleExpandedKeysChange"
      :style="variant === 'popover' ? 'height: 360px' : 'height: 100%'"
    />
    <NEmpty v-else description="工作区目录为空" size="small" />
    <!-- 右键菜单（trigger=manual：显示位置/开关完全由 contextMenu 状态驱动） -->
    <NDropdown
      trigger="manual"
      placement="bottom-start"
      :show="contextMenu.show"
      :x="contextMenu.x"
      :y="contextMenu.y"
      :options="fileMenuOptions"
      @select="handleFileMenuSelect"
      @clickoutside="contextMenu.show = false"
    />
  </div>
</template>

<style scoped>
.document-tree {
  width: 320px;
  max-width: 90vw;
  padding: 4px 0;
  overflow: auto;
}

.document-tree.is-inline {
  width: 100%;
  max-width: none;
  height: 100%;
  display: flex;
  flex-direction: column;
  padding: 0;
  overflow: hidden;
}

.tree-status {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 16px;
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
}

.tree-error {
  color: var(--color-error);
}

:deep(.tree-node-label) {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

:deep(.tree-node-icon) {
  flex-shrink: 0;
}

:deep(.tree-node-name) {
  white-space: nowrap;
}

/* popover 模式：紧凑 */
.document-tree:not(.is-inline) :deep(.n-tree-node) {
  padding: 1px 0;
}

.document-tree:not(.is-inline) :deep(.n-tree-node-content) {
  font-size: var(--font-size-xs);
  cursor: pointer;
}

/* inline 模式：IDEA 风格（紧凑行高、小间隔） */
.document-tree.is-inline :deep(.n-tree) {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding-bottom: 8px;
}

.document-tree.is-inline :deep(.n-tree-node) {
  padding: 0;
}

.document-tree.is-inline :deep(.n-tree-node-content) {
  font-size: 13px;
  padding: 1px 6px 1px 2px;
  border-radius: 3px;
  min-height: 20px;
  line-height: 1.25;
  cursor: pointer;
}

.document-tree.is-inline :deep(.n-tree-node-content:hover) {
  background-color: var(--bg-hover);
}

/* 箭头(switcher)与目录名间隔收紧 */
.document-tree.is-inline :deep(.n-tree-node-switcher) {
  margin-right: 1px;
  color: var(--text-quaternary);
}

/* 缩进线调淡（IDEA 风格几乎不可见） */
.document-tree.is-inline :deep(.n-tree-node-indent .n-tree-node-indent__line) {
  border-left-color: rgba(255, 255, 255, 0.04);
}
</style>
