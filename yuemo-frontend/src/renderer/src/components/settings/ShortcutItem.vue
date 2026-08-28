<!--
  快捷键设置行组件（统一复用）：命令名 + 键帽 + 修改（KeyRecorder）+ 恢复默认（仅改过显示）。
  全局命令显示启用开关；主进程注册失败（键被系统占用）显示警示。
-->
<script setup lang="ts">
import { computed, ref } from 'vue'
import { NButton, NIcon, NSwitch, useMessage } from 'naive-ui'
import { AlertCircleOutline, RefreshOutline } from '@vicons/ionicons5'
import { keycapLabels } from '@renderer/shortcuts/normalizer'
import {
  isCommandEnabled,
  resetOverride,
  setCommandEnabled
} from '@renderer/shortcuts/registry'
import { globalRegistrationFailures } from '@renderer/shortcuts/mainBridge'
import type { EffectiveShortcut } from '@renderer/shortcuts/types'
import KeyRecorder from './KeyRecorder.vue'

const props = defineProps<{
  /** 命令（含生效键串与启用状态） */
  item: EffectiveShortcut
}>()

const message = useMessage()

/** 录制弹层是否打开 */
const recording = ref(false)

/** 键帽标签 */
const keycaps = computed(() => keycapLabels(props.item.keys))

/** 是否被用户改过（决定「恢复默认」按钮显隐） */
const overridden = computed(() => props.item.keys !== props.item.defaultKeys)

/** 主进程注册失败（仅 global 命令可能出现——键被系统/其他应用占用） */
const registerFailed = computed(
  () =>
    props.item.scope === 'global' &&
    props.item.enabled &&
    globalRegistrationFailures.value.includes(props.item.commandId)
)

/** 启用开关切换：冲突被拒时提示且不改状态（开关为受控组件，值来自注册表） */
function handleEnabledChange(v: boolean): void {
  if (!setCommandEnabled(props.item.commandId, v)) {
    message.warning('该按键组合已被其他命令占用，请先改键')
  }
}
</script>

<template>
  <div class="shortcut-item-row">
    <!-- 固定行为（configurable: false）：只读展示，无修改/启停控件 -->
    <template v-if="props.item.configurable === false">
      <div class="shortcut-item-left">
        <span class="shortcut-item-title">{{ props.item.title }}</span>
        <span class="shortcut-item-fixed-tag">固定</span>
      </div>
      <div class="shortcut-item-right">
        <div class="shortcut-item-keys shortcut-item-keys-fixed">
          <kbd v-for="k in keycaps" :key="k" class="keycap">{{ k }}</kbd>
        </div>
        <span class="shortcut-item-fixed-text">不可修改</span>
      </div>
    </template>
    <template v-else>
      <div class="shortcut-item-left">
        <span class="shortcut-item-title">{{ props.item.title }}</span>
        <span v-if="registerFailed" class="shortcut-item-failed">
          <NIcon :size="14"><AlertCircleOutline /></NIcon>
          键位被系统或其他应用占用，请修改
        </span>
      </div>
      <div class="shortcut-item-right">
        <template v-if="props.item.enabled">
          <div class="shortcut-item-keys" @click="recording = true">
            <kbd v-for="k in keycaps" :key="k" class="keycap">{{ k }}</kbd>
          </div>
          <NButton size="tiny" quaternary @click="recording = true">修改</NButton>
          <NButton v-if="overridden" size="tiny" quaternary @click="resetOverride(props.item.commandId)">
            <template #icon><NIcon :size="14"><RefreshOutline /></NIcon></template>
            恢复默认
          </NButton>
        </template>
        <span v-else class="shortcut-item-disabled-text">已停用</span>
        <NSwitch
          size="small"
          :value="isCommandEnabled(props.item.commandId)"
          @update:value="handleEnabledChange"
        />
      </div>
      <KeyRecorder
        v-if="recording"
        :item="props.item"
        @saved="recording = false"
        @cancel="recording = false"
      />
    </template>
  </div>
</template>

<style scoped>
.shortcut-item-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--spacing-md);
  padding: var(--spacing-sm) 0;
}

.shortcut-item-left {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  min-width: 0;
}

.shortcut-item-title {
  font-size: var(--font-size-sm);
}

.shortcut-item-failed {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--color-error, #e5484d);
  font-size: var(--font-size-sm);
}

.shortcut-item-right {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
}

.shortcut-item-keys {
  display: flex;
  gap: 4px;
  cursor: pointer;
}

/* 固定行为键帽：不可点击录制，去掉手型光标 */
.shortcut-item-keys-fixed {
  cursor: default;
}

/* 固定行为标签（标题旁小灰标签） */
.shortcut-item-fixed-tag {
  padding: 0 6px;
  border-radius: 4px;
  background-color: var(--bg-tertiary, #262626);
  color: var(--text-tertiary);
  font-size: var(--font-size-sm);
  line-height: 18px;
}

/* 固定行为右侧提示文案 */
.shortcut-item-fixed-text {
  color: var(--text-tertiary);
  font-size: var(--font-size-sm);
}

.keycap {
  padding: 2px 8px;
  border-radius: 4px;
  border: 1px solid var(--border-color, #333);
  background-color: var(--bg-tertiary, #262626);
  font-family: monospace;
  font-size: var(--font-size-sm);
}

.shortcut-item-disabled-text {
  color: var(--text-tertiary);
  font-size: var(--font-size-sm);
}
</style>
