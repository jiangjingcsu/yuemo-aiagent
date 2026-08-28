<!--
  待办面板：渲染当前会话的 todo 列表。

  仿 TRAE Work CN 简约风格：
  - 头部：标题 + 进度统计（已完成/总数）
  - 列表：每项一行，状态图标 + 内容（in_progress 高亮，completed 删除线灰色，cancelled 灰色删除线）
  - 空态：暂无待办

  数据来源：useSessionStore.currentTodos，由 session-projector 从 TodoWrite 工具的
  ToolSuccess.structured 投影，handleEvent 每次事件后同步到 SessionRuntime.todos。
-->
<script setup lang="ts">
import { ref, computed } from 'vue'
import { NIcon } from 'naive-ui'
import {
  CheckmarkCircleOutline,
  ChevronDownOutline,
  ChevronForwardOutline,
  CloseCircleOutline,
  EllipseOutline,
  SyncCircleOutline
} from '@vicons/ionicons5'
import { useSessionStore } from '@renderer/stores/session'
import type { TodoItem, TodoStatus } from '@renderer/types/part'

const sessionStore = useSessionStore()
const todos = computed<TodoItem[]>(() => sessionStore.currentTodos)

/** 折叠状态：默认展开，点击标题行切换（组内 state，切换 session 不重置） */
const collapsed = ref(false)

/** 点击标题行切换折叠 */
function toggleCollapse(): void {
  collapsed.value = !collapsed.value
}

/** 进度统计：已完成 / 总数 */
const progress = computed(() => {
  const total = todos.value.length
  const completed = todos.value.filter((t) => t.status === 'completed').length
  return { completed, total }
})

/** 状态元信息：图标 + 颜色 + 文本 class */
function statusMeta(status: TodoStatus): {
  icon: typeof CheckmarkCircleOutline
  color: string
  textClass: string
  spin?: boolean
} {
  switch (status) {
    case 'in_progress':
      return {
        icon: SyncCircleOutline,
        color: 'var(--color-primary, #3b82f6)',
        textClass: 'todo-text-in-progress',
        spin: true
      }
    case 'completed':
      return {
        icon: CheckmarkCircleOutline,
        color: 'var(--color-success, #10b981)',
        textClass: 'todo-text-completed'
      }
    case 'cancelled':
      return {
        icon: CloseCircleOutline,
        color: 'var(--text-quaternary)',
        textClass: 'todo-text-cancelled'
      }
    case 'pending':
    default:
      return {
        icon: EllipseOutline,
        color: 'var(--text-tertiary)',
        textClass: 'todo-text-pending'
      }
  }
}
</script>

<template>
  <div class="todo-panel">
    <!-- 头部：折叠/展开按钮 + 标题 + 进度统计 -->
    <div class="todo-header" @click="toggleCollapse">
      <div class="todo-header-left">
        <NIcon :size="12" class="todo-chevron">
          <ChevronDownOutline v-if="!collapsed" />
          <ChevronForwardOutline v-else />
        </NIcon>
        <span class="todo-title">待办</span>
      </div>
      <span v-if="progress.total > 0" class="todo-progress">
        {{ progress.completed }}/{{ progress.total }}
      </span>
    </div>

    <div v-show="!collapsed" class="todo-body">
      <!-- 空态 -->
      <div v-if="todos.length === 0" class="todo-empty">暂无待办</div>

      <!-- 任务列表 -->
      <ul v-else class="todo-list">
        <li v-for="(todo, i) in todos" :key="i" class="todo-item" :class="statusMeta(todo.status).textClass">
          <NIcon
            :size="13"
            :color="statusMeta(todo.status).color"
            class="todo-status-icon"
            :class="{ 'is-spinning': statusMeta(todo.status).spin }"
          >
            <component :is="statusMeta(todo.status).icon" />
          </NIcon>
          <span class="todo-content">{{ todo.content }}</span>
        </li>
      </ul>
    </div>
  </div>
</template>

<style scoped>
.todo-panel {
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
}

/* ============ 头部 ============ */
.todo-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px 6px;
  flex-shrink: 0;
  cursor: pointer;
  user-select: none;
}

.todo-header-left {
  display: flex;
  align-items: center;
  gap: 6px;
}

.todo-chevron {
  color: var(--text-quaternary);
}

.todo-title {
  font-size: var(--font-size-xs);
  color: var(--text-tertiary);
  font-weight: 500;
  letter-spacing: 0.02em;
}

/* ============ 折叠 body ============ */
.todo-body {
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
}

.todo-progress {
  font-size: var(--font-size-xs);
  color: var(--text-quaternary);
  font-variant-numeric: tabular-nums;
}

/* ============ 列表 ============ */
.todo-list {
  list-style: none;
  margin: 0;
  padding: 0 8px 8px;
  overflow-y: auto;
  max-height: 240px;
}

.todo-item {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding: 4px 4px;
  font-size: var(--font-size-xs);
  line-height: 1.45;
  border-radius: 4px;
  color: var(--text-secondary);
}

.todo-status-icon {
  flex-shrink: 0;
  margin-top: 1px;
}

.is-spinning {
  animation: todo-spin 1.2s linear infinite;
}

.todo-content {
  flex: 1;
  min-width: 0;
  word-break: break-word;
  white-space: pre-wrap;
}

/* 状态文本样式 */
.todo-text-in-progress {
  color: var(--color-primary, #3b82f6);
  font-weight: 500;
}

.todo-text-completed {
  color: var(--text-quaternary);
  text-decoration: line-through;
  text-decoration-color: var(--text-quaternary);
}

.todo-text-cancelled {
  color: var(--text-quaternary);
  text-decoration: line-through;
  text-decoration-color: var(--text-quaternary);
  opacity: 0.7;
}

.todo-text-pending {
  color: var(--text-secondary);
}

/* ============ 空态 ============ */
.todo-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 16px 12px 12px;
  font-size: var(--font-size-xs);
  color: var(--text-quaternary);
}

@keyframes todo-spin {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}
</style>
