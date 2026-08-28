<!--
  Slash 菜单浮层 —— 输入 "/" 时弹出的分组列表，显示在输入框正上方。

  功能：
  - 分组展示：最近使用 → 命令 → 技能
  - 键盘导航：ArrowUp/ArrowDown 选择，Enter 确认，Escape 关闭
  - 模糊匹配：按 name 过滤（includes）
  - 鼠标点击选择，悬浮高亮
  - 绝对定位，相对于输入框卡片显示在正上方
-->
<script setup lang="ts">
import { ref, computed, watch, nextTick } from 'vue'
import { NTag, NEmpty } from 'naive-ui'
import { REFERENCE_ICONS } from './icons'
import { SCOPE_LABEL, SCOPE_TAG_TYPE, type SlashMenuItem } from './types'

const props = defineProps<{
  /** 全部命令 + 技能（已合并为 SlashMenuItem 列表） */
  items: SlashMenuItem[]
  /** 最近使用条目（已截断到 3 条） */
  recentItems: SlashMenuItem[]
  /** 当前搜索词（/ 之后的文本） */
  query: string
}>()

const emit = defineEmits<{
  select: [item: SlashMenuItem]
  close: []
}>()

/** 当前选中索引（在 flatItems 中的位置） */
const selectedIndex = ref(0)

/** 搜索过滤后的全部条目（不含最近使用） */
const filteredItems = computed<SlashMenuItem[]>(() => {
  if (!props.query) return props.items
  const q = props.query.toLowerCase()
  return props.items.filter((item) => item.name.toLowerCase().includes(q))
})

/** 搜索过滤后的最近使用条目 */
const filteredRecent = computed<SlashMenuItem[]>(() => {
  if (!props.query) return props.recentItems
  const q = props.query.toLowerCase()
  return props.recentItems.filter((item) => item.name.toLowerCase().includes(q))
})

/** 扁平化列表（最近使用 + 全部），用于键盘导航索引计算 */
const flatItems = computed<SlashMenuItem[]>(() => {
  return [...filteredRecent.value, ...filteredItems.value]
})

/** 命令条目列表 */
const commandItems = computed(() => filteredItems.value.filter((i) => i.type === 'command'))

/** 技能条目列表 */
const skillItems = computed(() => filteredItems.value.filter((i) => i.type === 'skill'))

/** 是否显示最近使用分组 */
const showRecent = computed(() => filteredRecent.value.length > 0)

/** 是否显示命令分组 */
const showCommands = computed(() => commandItems.value.length > 0)

/** 是否显示技能分组 */
const showSkills = computed(() => skillItems.value.length > 0)

/** 是否无任何匹配 */
const isEmpty = computed(() => flatItems.value.length === 0)

// query 变化时重置选中索引
watch(() => props.query, () => {
  selectedIndex.value = 0
})

// flatItems 变化时确保选中索引不越界
watch(flatItems, (items) => {
  if (selectedIndex.value >= items.length) {
    selectedIndex.value = Math.max(0, items.length - 1)
  }
})

/** 处理键盘事件（由父组件通过 @keydown 转发） */
function handleKeydown(e: KeyboardEvent): boolean {
  if (isEmpty.value) return false

  if (e.key === 'ArrowDown') {
    e.preventDefault()
    selectedIndex.value = (selectedIndex.value + 1) % flatItems.value.length
    scrollSelectedIntoView()
    return true
  }

  if (e.key === 'ArrowUp') {
    e.preventDefault()
    selectedIndex.value =
      selectedIndex.value <= 0 ? flatItems.value.length - 1 : selectedIndex.value - 1
    scrollSelectedIntoView()
    return true
  }

  if (e.key === 'Enter') {
    e.preventDefault()
    const item = flatItems.value[selectedIndex.value]
    if (item) {
      emit('select', item)
    }
    return true
  }

  if (e.key === 'Escape') {
    e.preventDefault()
    emit('close')
    return true
  }

  return false
}

/** 滚动选中项到可视区域 */
async function scrollSelectedIntoView(): Promise<void> {
  await nextTick()
  const el = document.querySelector('.slash-menu-item.selected') as HTMLElement | null
  if (el) {
    el.scrollIntoView({ block: 'nearest' })
  }
}

/** 鼠标点击选中 */
function handleClick(item: SlashMenuItem, index: number): void {
  selectedIndex.value = index
  emit('select', item)
}

/** 鼠标悬浮设置选中 */
function handleMouseEnter(index: number): void {
  selectedIndex.value = index
}

// 暴露 handleKeydown 给父组件调用
defineExpose({ handleKeydown })
</script>

<template>
  <div class="slash-menu" @mousedown.prevent>
    <template v-if="!isEmpty">
      <!-- 最近使用分组 -->
      <div v-if="showRecent" class="slash-group">
        <div class="slash-group-title">最近使用</div>
        <div
          v-for="(item, idx) in filteredRecent"
          :key="'recent-' + item.type + '-' + item.name"
          class="slash-menu-item"
          :class="{ selected: idx === selectedIndex }"
          @click="handleClick(item, idx)"
          @mouseenter="handleMouseEnter(idx)"
        >
          <span class="item-icon" v-html="REFERENCE_ICONS[item.type]" />
          <div class="item-content">
            <span class="item-name">{{ item.name }}</span>
            <span v-if="item.description" class="item-desc">{{ item.description }}</span>
          </div>
          <NTag size="tiny" :bordered="false" :type="SCOPE_TAG_TYPE[item.source]">
            {{ SCOPE_LABEL[item.source] }}
          </NTag>
        </div>
      </div>

      <!-- 命令分组 -->
      <div v-if="showCommands" class="slash-group">
        <div class="slash-group-title">命令</div>
        <div
          v-for="(item, idx) in commandItems"
          :key="'cmd-' + item.name"
          class="slash-menu-item"
          :class="{ selected: idx + filteredRecent.length === selectedIndex }"
          @click="handleClick(item, idx + filteredRecent.length)"
          @mouseenter="handleMouseEnter(idx + filteredRecent.length)"
        >
          <span class="item-icon command-icon" v-html="REFERENCE_ICONS[item.type]" />
          <div class="item-content">
            <span class="item-name">{{ item.name }}</span>
            <span v-if="item.description" class="item-desc">{{ item.description }}</span>
          </div>
          <span class="item-shortcut">↵</span>
        </div>
      </div>

      <!-- 技能分组 -->
      <div v-if="showSkills" class="slash-group">
        <div class="slash-group-title">技能</div>
        <div
          v-for="(item, idx) in skillItems"
          :key="'skill-' + item.name"
          class="slash-menu-item"
          :class="{
            selected:
              idx + filteredRecent.length + commandItems.length
              === selectedIndex
          }"
          @click="
            handleClick(
              item,
              idx + filteredRecent.length + commandItems.length
            )
          "
          @mouseenter="
            handleMouseEnter(
              idx + filteredRecent.length + commandItems.length
            )
          "
        >
          <span class="item-icon" v-html="REFERENCE_ICONS[item.type]" />
          <div class="item-content">
            <span class="item-name">{{ item.name }}</span>
            <span v-if="item.description" class="item-desc">{{ item.description }}</span>
          </div>
          <NTag size="tiny" :bordered="false" :type="SCOPE_TAG_TYPE[item.source]">
            {{ SCOPE_LABEL[item.source] }}
          </NTag>
        </div>
      </div>
    </template>

    <!-- 无匹配 -->
    <div v-else class="slash-empty">
      <NEmpty size="small" description="无匹配项" />
    </div>
  </div>
</template>

<style scoped>
.slash-menu {
  position: absolute;
  bottom: calc(100% + 8px);
  left: 0;
  right: 0;
  z-index: 100;
  max-height: 360px;
  overflow-y: auto;
  background-color: #1a1a1a;
  border: 1px solid #333333;
  border-radius: 16px;
  box-shadow: 0 -4px 24px rgba(0, 0, 0, 0.4), 0 8px 32px rgba(0, 0, 0, 0.3);
  padding: 8px;
  font-size: 14px;
}

[data-theme='light'] .slash-menu {
  background-color: #ffffff;
  border-color: #e5e5e5;
  box-shadow: 0 -4px 24px rgba(0, 0, 0, 0.08), 0 8px 32px rgba(0, 0, 0, 0.06);
}

.slash-group {
  margin-bottom: 6px;
}

.slash-group:last-child {
  margin-bottom: 0;
}

.slash-group-title {
  padding: 8px 12px 6px;
  font-size: 13px;
  font-weight: 500;
  color: #737373;
}

[data-theme='light'] .slash-group-title {
  color: #a3a3a3;
}

.slash-menu-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 10px;
  cursor: pointer;
  transition: background-color 120ms ease;
  color: #d4d4d4;
}

[data-theme='light'] .slash-menu-item {
  color: #404040;
}

.slash-menu-item:hover,
.slash-menu-item.selected {
  background-color: rgba(255, 255, 255, 0.08);
}

[data-theme='light'] .slash-menu-item:hover,
[data-theme='light'] .slash-menu-item.selected {
  background-color: rgba(0, 0, 0, 0.05);
}

.item-icon {
  flex-shrink: 0;
  width: 28px;
  height: 28px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
  background-color: rgba(59, 130, 246, 0.15);
  color: #3b82f6;
}

.item-icon svg {
  width: 16px;
  height: 16px;
  display: block;
}

.item-icon.command-icon {
  background-color: rgba(139, 92, 246, 0.15);
  color: #8b5cf6;
}

.item-content {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
  overflow: hidden;
}

.item-name {
  font-weight: 500;
  font-size: 15px;
  line-height: 1.3;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.item-desc {
  font-size: 13px;
  color: #737373;
  line-height: 1.3;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

[data-theme='light'] .item-desc {
  color: #a3a3a3;
}

.item-shortcut {
  flex-shrink: 0;
  font-size: 14px;
  color: #525252;
  margin-left: auto;
}

[data-theme='light'] .item-shortcut {
  color: #a3a3a3;
}

.slash-empty {
  padding: 20px 0;
}
</style>
