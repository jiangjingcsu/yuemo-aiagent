<!--
  记忆管理视图：嵌入设置页「记忆」tab（SettingsView activeTab === 'memory'）
  - 顶部：统计卡（总数/ACTIVE/ARCHIVED/DELETED + 蒸馏状态）
  - 工具栏：状态过滤 Tab + 类型过滤 + 语义搜索 + 新建记忆
  - 列表：记忆项（类型/作用域/重要性/访问次数/时间）+ 编辑/恢复/软删/彻底删除
  - 新建/编辑弹窗：内容、类型、作用域、重要性
  对齐后端 MemoryController /api/memories 全部端点
-->
<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  NButton,
  NInput,
  NInputNumber,
  NModal,
  NSelect,
  NTabPane,
  NTabs,
  NTag,
  NEmpty,
  NSpin,
  NText,
  useMessage,
  useDialog
} from 'naive-ui'
import {
  listMemories,
  searchMemories,
  getMemoryStats,
  fetchMemoryTypeMeta,
  createMemory,
  updateMemory,
  deleteMemory,
  restoreMemory,
  purgeMemory,
  type ListMemoriesParams
} from '@renderer/api/memory'
import {
  MEMORY_TYPE_COLORS,
  type MemoryInfo,
  type MemoryType,
  type MemoryTypeMeta,
  type MemoryScope,
  type MemoryStatus
} from '@renderer/types/memory'
import { useWorkspaceStore } from '@renderer/stores/workspace'

defineOptions({ name: 'MemoryView' })

const message = useMessage()
const dialog = useDialog()
const workspaceStore = useWorkspaceStore()

/** 记忆列表 */
const memories = ref<MemoryInfo[]>([])
/** 列表加载中 */
const loading = ref(false)
/** 统计（含蒸馏报告） */
const stats = ref<Awaited<ReturnType<typeof getMemoryStats>> | null>(null)

/** 状态过滤：all=全部 / ACTIVE / ARCHIVED / DELETED */
const statusFilter = ref<'all' | MemoryStatus>('ACTIVE')
/** 类型过滤（null=全部） */
const typeFilter = ref<MemoryType | null>(null)
/** 语义搜索关键词 */
const keyword = ref('')
/** 语义搜索返回条数上限（1~50，后端 cap 20） */
const searchTopK = ref(50)
/** 语义搜索相似度阈值（0.0~1.0） */
const searchThreshold = ref(0.6)

/** 状态过滤 Tab 选项 */
const statusTabs = [
  { key: 'ACTIVE', label: '活跃' },
  { key: 'ARCHIVED', label: '已归档' },
  { key: 'DELETED', label: '已删除' },
  { key: 'all', label: '全部' }
] as const

/** 作用域展示文案 */
const SCOPE_LABELS: Record<MemoryScope, string> = {
  GLOBAL: '全局',
  PROJECT: '项目',
  SESSION: '会话'
}

/** 加载记忆列表（关键词非空走语义搜索，否则走列表查询） */
async function loadMemories(): Promise<void> {
  loading.value = true
  try {
    if (keyword.value.trim()) {
      console.log(
        `[MEMORY] 前端 loadMemories 走语义搜索: keyword="${keyword.value.trim()}", typeFilter=${JSON.stringify(typeFilter.value)}, statusFilter=${statusFilter.value}`
      )
      memories.value = await searchMemories({
        query: keyword.value.trim(),
        types: typeFilter.value ? [typeFilter.value] : undefined,
        statuses: statusFilter.value === 'all' ? undefined : [statusFilter.value],
        topK: searchTopK.value,
        similarityThreshold: searchThreshold.value
      })
    } else {
      console.log(
        `[MEMORY] 前端 loadMemories 走列表查询: typeFilter=${JSON.stringify(typeFilter.value)}, statusFilter=${statusFilter.value}`
      )
      const params: ListMemoriesParams = {
        type: typeFilter.value ? [typeFilter.value] : undefined,
        allStatuses: statusFilter.value === 'all'
      }
      if (statusFilter.value !== 'all') params.status = [statusFilter.value]
      if (keyword.value.trim()) params.keyword = keyword.value.trim()
      memories.value = await listMemories(params)
    }
    console.log(`[MEMORY] 前端 loadMemories 结果条数: ${memories.value.length}`)
  } catch (e) {
    message.error(`加载记忆失败：${e instanceof Error ? e.message : String(e)}`)
  } finally {
    loading.value = false
  }
}

/** 加载统计 */
async function loadStats(): Promise<void> {
  try {
    stats.value = await getMemoryStats()
  } catch (e) {
    console.warn('[MEMORY] 加载统计失败', e)
  }
}

/** 刷新全部数据 */
async function refresh(): Promise<void> {
  await Promise.all([loadMemories(), loadStats()])
}

/* ============ 新建记忆 ============ */
const createVisible = ref(false)
const createContent = ref('')
const createType = ref<MemoryType>('USER_PREFERENCE')
const createScope = ref<MemoryScope>('GLOBAL')

/**
 * 类型元数据映射（name → label/desc），由后端 /api/memories/meta 下发。
 * 作为类型文案的唯一来源，避免前端硬编码标签与后端漂移。
 */
const typeMeta = ref<Record<MemoryType, MemoryTypeMeta>>({} as Record<MemoryType, MemoryTypeMeta>)

/** 类型下拉选项（仅当元数据已加载时可用） */
const typeOptions = computed<{ value: MemoryType; label: string }[]>(() =>
  (Object.keys(typeMeta.value) as MemoryType[]).map((t) => ({
    label: `${typeMeta.value[t].label}（${t}）`,
    value: t
  }))
)

/** 取类型短名（元数据未加载时回退枚举名） */
function typeLabel(t: MemoryType): string {
  return typeMeta.value[t]?.label ?? t
}

/** 取类型展示颜色（纯视觉属性由前端维护） */
function typeColor(t: MemoryType): string {
  return MEMORY_TYPE_COLORS[t]
}

/** 加载类型元数据 */
async function loadTypeMeta(): Promise<void> {
  try {
    const metas = await fetchMemoryTypeMeta()
    const map = {} as Record<MemoryType, MemoryTypeMeta>
    metas.forEach((m) => {
      map[m.name] = m
    })
    typeMeta.value = map
  } catch (e) {
    console.warn('[MEMORY] 加载类型元数据失败', e)
  }
}
const scopeOptions = ([
  { value: 'GLOBAL', label: '全局（跨项目共享）' },
  { value: 'PROJECT', label: '项目（绑定工作区）' },
  { value: 'SESSION', label: '会话（绑定会话）' }
] as const).map((s) => ({ value: s.value, label: s.label }))

function openCreate(): void {
  createContent.value = ''
  createType.value = 'USER_PREFERENCE'
  createScope.value = 'GLOBAL'
  createVisible.value = true
}

async function handleCreate(): Promise<void> {
  if (!createContent.value.trim()) {
    message.warning('记忆内容不能为空')
    return
  }
  // 项目作用域需要当前已选中的工作区（workspaceId）；无工作区时阻止创建
  let workspaceId: string | null = null
  if (createScope.value === 'PROJECT') {
    workspaceId = workspaceStore.currentWorkspaceId
    if (!workspaceId) {
      message.warning('项目作用域需要先选择工作区')
      return
    }
  }
  try {
    await createMemory({
      content: createContent.value.trim(),
      type: createType.value,
      scope: createScope.value,
      workspaceId: workspaceId ?? undefined
    })
    message.success('记忆已创建')
    createVisible.value = false
    await refresh()
  } catch (e) {
    message.error(`创建失败：${e instanceof Error ? e.message : String(e)}`)
  }
}

/* ============ 编辑记忆 ============ */
const editVisible = ref(false)
const editId = ref('')
const editContent = ref('')
const editImportance = ref<number | null>(null)

function openEdit(m: MemoryInfo): void {
  editId.value = m.id
  editContent.value = m.content
  editImportance.value = m.importance
  editVisible.value = true
}

async function handleEdit(): Promise<void> {
  try {
    await updateMemory(editId.value, {
      content: editContent.value.trim() || undefined,
      importance: editImportance.value ?? undefined
    })
    message.success('记忆已更新')
    editVisible.value = false
    await refresh()
  } catch (e) {
    message.error(`更新失败：${e instanceof Error ? e.message : String(e)}`)
  }
}

/* ============ 删除 / 恢复 / 彻底删除 ============ */
function handleSoftDelete(m: MemoryInfo): void {
  dialog.warning({
    title: '软删除记忆',
    content: `确定删除该记忆？删除后不再参与召回，但可恢复。\n「${truncate(m.content, 60)}」`,
    positiveText: '删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      try {
        await deleteMemory(m.id)
        message.success('已软删除')
        await refresh()
      } catch (e) {
        message.error(`删除失败：${e instanceof Error ? e.message : String(e)}`)
      }
    }
  })
}

function handlePurge(m: MemoryInfo): void {
  dialog.warning({
    title: '彻底删除记忆',
    content: `确定彻底删除该记忆？此操作不可恢复。\n「${truncate(m.content, 60)}」`,
    positiveText: '彻底删除',
    negativeText: '取消',
    onPositiveClick: async () => {
      try {
        await purgeMemory(m.id)
        message.success('已彻底删除')
        await refresh()
      } catch (e) {
        message.error(`彻底删除失败：${e instanceof Error ? e.message : String(e)}`)
      }
    }
  })
}

async function handleRestore(m: MemoryInfo): Promise<void> {
  try {
    await restoreMemory(m.id)
    message.success('已恢复')
    await refresh()
  } catch (e) {
    message.error(`恢复失败：${e instanceof Error ? e.message : String(e)}`)
  }
}

/* ============ 展示工具 ============ */
function truncate(text: string, max: number): string {
  return text.length > max ? `${text.slice(0, max)}...` : text
}

/** 截取数值前 4 位小数（仅截断不舍入），完整精度保留在悬浮提示中 */
function fmtScore(v: number): number {
  return Math.trunc(v * 1e4) / 1e4
}

function formatTime(iso: string | null): string {
  if (!iso) return '-'
  try {
    return new Date(iso).toLocaleString()
  } catch {
    return iso
  }
}

/** 根据 workspaceId 解析工作区可读标签（取工作区名称），解析不到显示「未知项目」（调用处 title 展示原始 workspaceId 便于排查） */
function workspaceLabel(workspaceId: string): string {
  return workspaceStore.workspaces.find((w) => w.id === workspaceId)?.name ?? '未知项目'
}

function statusTagType(status: MemoryStatus): 'success' | 'warning' | 'error' | 'default' {
  return status === 'ACTIVE' ? 'success' : status === 'ARCHIVED' ? 'warning' : 'error'
}

function statusLabel(status: MemoryStatus): string {
  return status === 'ACTIVE' ? '活跃' : status === 'ARCHIVED' ? '已归档' : '已删除'
}

/** 状态过滤 Tab 切换：更新过滤条件并重载列表 */
function onStatusChange(v: string): void {
  statusFilter.value = v as typeof statusFilter.value
  void loadMemories()
}

onMounted(() => {
  void loadTypeMeta()
  void refresh()
})
</script>

<template>
  <div class="memory-view">
    <!-- 顶部统计 -->
    <div class="stats-bar">
      <div class="stat-card">
        <div class="stat-value">{{ stats?.total ?? '-' }}</div>
        <div class="stat-label">记忆总数</div>
      </div>
      <div class="stat-card">
        <div class="stat-value stat-active">{{ stats?.activeCount ?? '-' }}</div>
        <div class="stat-label">活跃</div>
      </div>
      <div class="stat-card">
        <div class="stat-value stat-archived">{{ stats?.archivedCount ?? '-' }}</div>
        <div class="stat-label">已归档</div>
      </div>
      <div class="stat-card">
        <div class="stat-value stat-deleted">{{ stats?.deletedCount ?? '-' }}</div>
        <div class="stat-label">已删除</div>
      </div>
      <div class="stat-card distill">
        <div class="stat-value">
          {{ stats?.distill?.thresholdReached ? '可蒸馏' : '正常' }}
        </div>
        <div class="stat-label">
          蒸馏{{ stats?.distill ? `（${stats.distill.daysSinceLastDistill} 天前）` : '' }}
        </div>
      </div>
    </div>

    <!-- 工具栏 -->
    <div class="toolbar">
      <NTabs
        type="line"
        size="small"
        :value="statusFilter"
        class="status-tabs"
        @update:value="onStatusChange"
      >
        <NTabPane v-for="tab in statusTabs" :key="tab.key" :name="tab.key" :tab="tab.label" />
      </NTabs>
      <div class="toolbar-right">
        <NSelect
          v-model:value="typeFilter"
          :options="typeOptions"
          placeholder="全部类型"
          clearable
          size="small"
          class="type-select"
          @update:value="() => void loadMemories()"
        />
        <NInput
          v-model:value="keyword"
          size="small"
          placeholder="语义搜索..."
          clearable
          class="search-input"
          @keydown.enter="() => void loadMemories()"
        />
        <NInputNumber
          v-model:value="searchTopK"
          size="small"
          :min="1"
          :max="50"
          class="recall-param"
          title="返回条数上限"
        />
        <NInputNumber
          v-model:value="searchThreshold"
          size="small"
          :min="0"
          :max="1"
          :step="0.05"
          class="recall-param"
          title="相似度阈值"
        />
        <NButton size="small" type="primary" @click="() => void loadMemories()">搜索</NButton>
        <NButton size="small" type="primary" secondary @click="openCreate">新建记忆</NButton>
      </div>
    </div>

    <!-- 列表 -->
    <div class="memory-list">
      <NSpin :show="loading">
        <NEmpty v-if="!loading && memories.length === 0" description="暂无记忆" class="empty" />
        <div
          v-for="m in memories"
          :key="m.id"
          class="memory-item"
        >
          <div class="memory-head">
            <div class="memory-content" :title="m.content">
              {{ m.content }}
            </div>
            <!-- 语义搜索结果徽标：内容行右侧，样式颜色与类型标签（如「用户偏好」）一致；正文截取前 4 位小数，悬浮提示完整精度 -->
            <div v-if="m.vectorSimilarity != null || m.combinedScore != null" class="memory-score-badges">
              <NTag
                v-if="m.vectorSimilarity != null"
                size="small"
                :type="typeColor(m.type) as never"
                :bordered="false"
                :title="`向量相似度：${m.vectorSimilarity}`"
              >
                向量相似度 {{ fmtScore(m.vectorSimilarity) }}
              </NTag>
              <NTag
                v-if="m.combinedScore != null"
                size="small"
                :type="typeColor(m.type) as never"
                :bordered="false"
                :title="`综合分数：${m.combinedScore}`"
              >
                综合分数 {{ fmtScore(m.combinedScore) }}
              </NTag>
            </div>
          </div>
          <div class="memory-meta">
            <NTag size="small" :type="typeColor(m.type) as never">
              {{ typeLabel(m.type) }}
            </NTag>
            <NTag size="small" :bordered="false">{{ SCOPE_LABELS[m.scope] }}</NTag>
            <NTag size="small" :type="statusTagType(m.status)" :bordered="false">
              {{ statusLabel(m.status) }}
            </NTag>
            <span class="meta-item">{{ m.content.length }} 字符</span>
            <span class="meta-item">重要度 {{ m.importance.toFixed(2) }}</span>
            <span class="meta-item">访问 {{ m.accessCount }}</span>
            <span class="meta-item">{{ formatTime(m.updatedAt) }}</span>
            <span v-if="m.workspaceId" class="meta-item path" :title="m.workspaceId">
              {{ workspaceLabel(m.workspaceId) }}
            </span>
          </div>
          <div class="memory-actions">
            <NButton
              v-if="m.status !== 'ACTIVE'"
              size="tiny"
              type="success"
              secondary
              @click="() => void handleRestore(m)"
            >
              恢复
            </NButton>
            <NButton
              v-if="m.status === 'ACTIVE'"
              size="tiny"
              @click="openEdit(m)"
            >
              编辑
            </NButton>
            <NButton
              v-if="m.status === 'DELETED'"
              size="tiny"
              type="error"
              @click="handlePurge(m)"
            >
              彻底删除
            </NButton>
            <NButton
              v-else
              size="tiny"
              type="warning"
              secondary
              @click="handleSoftDelete(m)"
            >
              删除
            </NButton>
          </div>
        </div>
      </NSpin>
    </div>

    <!-- 新建记忆弹窗 -->
    <NModal
      v-model:show="createVisible"
      preset="card"
      title="新建记忆"
      style="width: 520px"
    >
      <div class="form-field">
        <NText depth="3" class="field-label">内容</NText>
        <NInput v-model:value="createContent" type="textarea" :rows="4" placeholder="要记住的内容..." />
      </div>
      <div class="form-row">
        <div class="form-field">
          <NText depth="3" class="field-label">类型</NText>
          <NSelect v-model:value="createType" :options="typeOptions" />
        </div>
        <div class="form-field">
          <NText depth="3" class="field-label">作用域</NText>
          <NSelect v-model:value="createScope" :options="scopeOptions" />
        </div>
      </div>
      <div v-if="createScope === 'PROJECT'" class="form-field">
        <NText depth="3" class="field-label">工作区（必填）</NText>
        <div v-if="workspaceStore.currentWorkspace" class="workspace-info">
          <span class="workspace-name">{{ workspaceStore.currentWorkspace.name }}</span>
          <span class="workspace-cwd">{{ workspaceStore.currentWorkspace.cwd }}</span>
        </div>
        <NText v-else depth="3" class="workspace-tip">
          项目作用域需要先选择工作区，请到侧边栏工作区列表选择后重试
        </NText>
      </div>
      <template #footer>
        <div class="dialog-footer">
          <NButton @click="createVisible = false">取消</NButton>
          <NButton type="primary" @click="() => void handleCreate()">创建</NButton>
        </div>
      </template>
    </NModal>

    <!-- 编辑记忆弹窗 -->
    <NModal
      v-model:show="editVisible"
      preset="card"
      title="编辑记忆"
      style="width: 520px"
    >
      <div class="form-field">
        <NText depth="3" class="field-label">内容</NText>
        <NInput v-model:value="editContent" type="textarea" :rows="4" />
      </div>
      <div class="form-field">
        <NText depth="3" class="field-label">重要性（0.0 ~ 1.0）</NText>
        <NInputNumber
          v-model:value="editImportance"
          :min="0"
          :max="1"
          :step="0.1"
          style="width: 100%"
        />
      </div>
      <template #footer>
        <div class="dialog-footer">
          <NButton @click="editVisible = false">取消</NButton>
          <NButton type="primary" @click="() => void handleEdit()">保存</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.memory-view {
  /* 嵌入设置页内容区：去掉独立页的定高/卡片背景/内边距，随内容自然流动（背景与内边距由设置页 .settings-content 提供） */
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* 统计条 */
.stats-bar {
  display: flex;
  gap: 10px;
  flex-shrink: 0;
}

.stat-card {
  flex: 1;
  padding: 12px 16px;
  border-radius: var(--radius-md);
  background-color: var(--bg-elevated);
  border: 1px solid var(--border-color);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.stat-card.distill {
  flex: 1.4;
}

.stat-value {
  font-size: 22px;
  font-weight: 600;
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
}

.stat-value.stat-active {
  color: var(--color-success);
}

.stat-value.stat-archived {
  color: var(--color-warning);
}

.stat-value.stat-deleted {
  color: var(--color-error);
}

.stat-label {
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
}

/* 工具栏 */
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-shrink: 0;
  /* 窗口较窄时允许换行，避免右侧元素溢出内容区被裁剪 */
  flex-wrap: wrap;
}

.status-tabs {
  flex-shrink: 0;
}

.toolbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1;
  justify-content: flex-end;
  /* 右侧控件过多时同样换行，防止挤压 */
  flex-wrap: wrap;
  min-width: 0;
}

.type-select {
  width: 220px;
}

.search-input {
  width: 220px;
}

/* 召回参数输入框（条数上限 + 相似度阈值） */
.recall-param {
  width: 110px;
}

/* 列表 */
.memory-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.memory-item {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 14px;
  border-radius: var(--radius-md);
  background-color: var(--bg-elevated);
  border: 1px solid var(--border-color);
  transition: border-color var(--transition-fast);
}

.memory-item:hover {
  border-color: var(--color-primary);
}

.memory-head {
  display: flex;
  align-items: flex-start;
  gap: 8px;
}

.memory-content {
  flex: 1;
  min-width: 0;
  font-size: var(--font-size-sm);
  color: var(--text-primary);
  line-height: 1.5;
  word-break: break-all;
  white-space: pre-wrap;
}

/* 内容行右侧的语义搜索结果徽标（正文截取前 4 位小数，样式颜色由类型标签决定，不换行、不挤压内容宽度） */
.memory-score-badges {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.memory-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.meta-item {
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  font-variant-numeric: tabular-nums;
}

.meta-item.path {
  color: var(--text-secondary);
}

.memory-actions {
  display: flex;
  justify-content: flex-end;
  gap: 6px;
}

.empty {
  margin-top: 60px;
}

/* 弹窗表单 */
.form-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 12px;
}

.form-row {
  display: flex;
  gap: 12px;
}

.form-row .form-field {
  flex: 1;
}

.field-label {
  font-size: var(--font-size-xs);
}

/* 新建记忆弹窗 PROJECT 作用域：当前工作区信息展示 */
.workspace-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px 10px;
  border-radius: var(--radius-sm);
  background-color: var(--bg-elevated);
  border: 1px solid var(--border-color);
}

.workspace-name {
  font-size: var(--font-size-sm);
  color: var(--text-primary);
}

.workspace-cwd {
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  word-break: break-all;
}

.workspace-tip {
  font-size: var(--font-size-xs);
  color: var(--color-warning);
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
