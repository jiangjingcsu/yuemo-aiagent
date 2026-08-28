<!--
  HelpPanel —— /help 命令触发的帮助面板。

  职责：
  - 展示所有可用命令清单（name + description）
  - 展示所有可用技能清单（name + description + source 标签）
  - 模态浮层，Escape / 点击遮罩 / 关闭按钮可关闭
  - 纯展示，不支持点击插入（插入由 SlashMenu 负责）

  触发方式：父组件通过 v-model:show 控制。
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NModal, NTabs, NTabPane, NEmpty, NTag, NSpin, NIcon } from 'naive-ui'
import { CloseOutline } from '@vicons/ionicons5'
import { listCommands } from '@renderer/api/commands'
import { listSkills } from '@renderer/api/skills'
import type { CommandInfo, SkillInfo } from '@renderer/types/api'
import { REFERENCE_ICONS } from './icons'
import { SCOPE_LABEL, SCOPE_TAG_TYPE } from './types'

const props = defineProps<{
  /** 是否显示 */
  show: boolean
  /** 工作区 ID（用于加载项目级技能） */
  workspaceId: string | null
}>()

const emit = defineEmits<{
  'update:show': [value: boolean]
}>()

/** 命令清单 */
const commands = ref<CommandInfo[]>([])
/** 技能清单 */
const skills = ref<SkillInfo[]>([])
/** 加载中 */
const loading = ref(false)
/** 加载错误 */
const loadError = ref<string | null>(null)
/** 当前 tab */
const activeTab = ref<'commands' | 'skills'>('commands')

/** 是否显示（v-model 双向绑定） */
const visible = computed<boolean>({
  get: () => props.show,
  set: (v) => emit('update:show', v)
})

/**
 * 加载命令与技能数据。
 *
 * ponytail: 每次打开都重新加载，避免数据陈旧；命令/技能变更频率低，重复请求可接受。
 * 加载失败时展示错误信息，不阻塞面板打开。
 */
async function loadData(): Promise<void> {
  if (!props.show) return
  loading.value = true
  loadError.value = null
  try {
    const [cmdList, skillList] = await Promise.all([
      listCommands(),
      listSkills(props.workspaceId ?? undefined)
    ])
    commands.value = cmdList
    skills.value = skillList
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
}

// 打开时加载数据
watch(
  () => props.show,
  (show) => {
    if (show) {
      loadData()
    }
  }
)
</script>

<template>
  <NModal
    v-model:show="visible"
    preset="card"
    :title="'帮助'"
    :style="{ width: '640px', maxWidth: '90vw' }"
    :bordered="false"
    size="medium"
    :mask-closable="true"
  >
    <template #header-extra>
      <button class="close-btn" aria-label="关闭" @click="visible = false">
        <NIcon :size="18"><CloseOutline /></NIcon>
      </button>
    </template>

    <div v-if="loading" class="help-loading">
      <NSpin size="medium" />
    </div>

    <div v-else-if="loadError" class="help-error">
      <NEmpty :description="loadError" />
    </div>

    <div v-else class="help-content">
      <NTabs v-model:value="activeTab" type="line" animated>
        <!-- 命令清单 -->
        <NTabPane name="commands" tab="命令">
          <div v-if="commands.length === 0" class="help-empty">
            <NEmpty description="暂无可用命令" />
          </div>
          <ul v-else class="help-list">
            <li v-for="cmd in commands" :key="cmd.name" class="help-item">
              <span class="item-icon" v-html="REFERENCE_ICONS.command" />
              <div class="item-body">
                <div class="item-title">
                  <span class="item-name">/{{ cmd.name }}</span>
                  <NTag
                    size="tiny"
                    :bordered="false"
                    :type="SCOPE_TAG_TYPE[cmd.source]"
                  >
                    {{ SCOPE_LABEL[cmd.source] }}
                  </NTag>
                </div>
                <div class="item-desc">{{ cmd.description }}</div>
              </div>
            </li>
          </ul>
        </NTabPane>

        <!-- 技能清单 -->
        <NTabPane name="skills" tab="技能">
          <div v-if="skills.length === 0" class="help-empty">
            <NEmpty description="暂无可用技能" />
          </div>
          <ul v-else class="help-list">
            <li v-for="skill in skills" :key="skill.name" class="help-item">
              <span class="item-icon" v-html="REFERENCE_ICONS.skill" />
              <div class="item-body">
                <div class="item-title">
                  <span class="item-name">{{ skill.name }}</span>
                  <NTag
                    size="tiny"
                    :bordered="false"
                    :type="SCOPE_TAG_TYPE[skill.source]"
                  >
                    {{ SCOPE_LABEL[skill.source] }}
                  </NTag>
                </div>
                <div class="item-desc">{{ skill.description }}</div>
              </div>
            </li>
          </ul>
        </NTabPane>
      </NTabs>
    </div>
  </NModal>
</template>

<style scoped>
.close-btn {
  width: 28px;
  height: 28px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: none;
  background: transparent;
  border-radius: 6px;
  cursor: pointer;
  color: inherit;
  opacity: 0.6;
  transition: all 150ms ease;
  padding: 0;
}

.close-btn:hover {
  opacity: 1;
  background-color: rgba(255, 255, 255, 0.08);
}

[data-theme='light'] .close-btn:hover {
  background-color: rgba(0, 0, 0, 0.06);
}

.help-loading,
.help-error,
.help-empty {
  display: flex;
  justify-content: center;
  align-items: center;
  padding: 40px 0;
}

.help-content {
  min-height: 200px;
  max-height: 60vh;
  overflow-y: auto;
}

.help-list {
  list-style: none;
  padding: 0;
  margin: 0;
}

.help-item {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 8px;
  border-radius: 8px;
  transition: background-color 100ms ease;
}

.help-item:hover {
  background-color: rgba(255, 255, 255, 0.04);
}

[data-theme='light'] .help-item:hover {
  background-color: rgba(0, 0, 0, 0.03);
}

.item-icon {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  line-height: 1;
}

.item-icon svg {
  width: 16px;
  height: 16px;
  display: block;
}

.item-body {
  flex: 1;
  min-width: 0;
}

.item-title {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 2px;
}

.item-name {
  font-weight: 600;
  font-size: 14px;
  color: inherit;
}

.item-desc {
  font-size: 13px;
  color: #a3a3a3;
  line-height: 1.5;
}

[data-theme='light'] .item-desc {
  color: #525252;
}
</style>
