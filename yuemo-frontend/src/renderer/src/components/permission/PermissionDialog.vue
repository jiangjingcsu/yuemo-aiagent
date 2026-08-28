<!--
  权限询问对话框：当后端发送 permission.ask 事件时弹出
  - 显示工具名 + 输入参数（JSON 格式化）
  - 四个操作按钮：允许本次 / 允许并记住 / 拒绝 / 拒绝并记住
  - 队列模式：多个询问依次处理
  - 套用 BaseDialog 通用模板，variant=warning（警告语义）
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NButton, NSpace, NIcon } from 'naive-ui'
import {
  CheckmarkCircleOutline,
  CloseCircleOutline,
  ShieldCheckmarkOutline,
  ShieldOutline,
  WarningOutline
} from '@vicons/ionicons5'
import { usePermission } from '@renderer/composables/usePermission'
import { useSessionStore } from '@renderer/stores/session'
import BaseDialog from '@renderer/components/dialog/BaseDialog.vue'
import PermissionInfoCard from '@renderer/components/permission/PermissionInfoCard.vue'

// 顶层一次解构，避免在函数内重复调用 usePermission（Pinia 单例虽不出错，但违反 DRY）
const { currentAsk, hasPending, resolve, dismiss } = usePermission()
const sessionStore = useSessionStore()

/**
 * 当前会话 id（按 session 维度查询队列；空字符串时 currentAsk 返回 null 不弹窗）。
 * ponytail: 直接读 store.currentSessionId 的 ref，用 computed 包装保证响应式。
 */
const sessionId = computed(() => sessionStore.currentSessionId ?? '')

/** 当前展示的询问（按 session 维度查询） */
const ask = computed(() => currentAsk(sessionId.value))

/** 当前 session 是否有待处理询问（驱动 showModal 同步） */
const pending = computed(() => hasPending(sessionId.value))

/**
 * 对话框显示状态（双向绑定）
 *
 * 不能用只读 computed，因为 BaseDialog 的 v-model:show 需要 ESC/点击遮罩时回写。
 * 用 ref + watch pending 同步：有询问时显示，用户关闭时调 dismiss 移除队列首项。
 */
const showModal = ref(false)
watch(pending, (p) => {
  showModal.value = p
}, { immediate: true })

/** 用户主动关闭对话框（ESC / 点遮罩）：移除当前询问，不调 API */
function handleClose(): void {
  dismiss(sessionId.value)
}

/** 横幅文案：动态拼接工具名；subagent 场景追加来源标识 */
const bannerText = computed(() => {
  if (!ask.value) return ''
  const base = `工具 ${ask.value.toolName} 请求执行，请确认是否允许`
  // subagent 场景：追加来源标识，让用户区分多 subagent 并行
  if (ask.value.childSessionId) {
    const agentName = sessionStore.getSubagentAgentName(ask.value.childSessionId)
    if (agentName) return `来自子代理「${agentName}」：${base}`
  }
  return base
})

/** 允许（本次） */
async function handleAllow(): Promise<void> {
  await resolve(sessionId.value, 'allow', false)
}

/** 允许并记住 */
async function handleAllowRemember(): Promise<void> {
  await resolve(sessionId.value, 'allow', true)
}

/** 拒绝（本次） */
async function handleDeny(): Promise<void> {
  await resolve(sessionId.value, 'deny', false)
}

/** 拒绝并记住 */
async function handleDenyRemember(): Promise<void> {
  await resolve(sessionId.value, 'deny', true)
}
</script>

<template>
  <BaseDialog
    v-model:show="showModal"
    variant="warning"
    title="是否允许执行此工具？"
    :icon="WarningOutline"
    :banner="bannerText"
    :width="560"
    @close="handleClose"
  >
    <!-- 信息卡片：工具名 + 输入参数 + 询问时间（抽取为子组件，subagent 内嵌对话框复用） -->
    <template v-if="ask" #info>
      <PermissionInfoCard
        :tool-name="ask.toolName"
        :input-json="ask.inputJson"
        :created-at="ask.createdAt"
      />
    </template>

    <!-- 底部按钮：拒绝本次 → 拒绝并记住 → 允许本次 → 允许并记住（蓝，最右） -->
    <template #footer>
      <NSpace justify="end" :size="8">
        <NButton @click="handleDeny">
          <template #icon>
            <NIcon><CloseCircleOutline /></NIcon>
          </template>
          拒绝本次
        </NButton>
        <NButton @click="handleDenyRemember">
          <template #icon>
            <NIcon><ShieldOutline /></NIcon>
          </template>
          拒绝并记住
        </NButton>
        <NButton @click="handleAllow">
          <template #icon>
            <NIcon><CheckmarkCircleOutline /></NIcon>
          </template>
          允许本次
        </NButton>
        <NButton type="primary" @click="handleAllowRemember">
          <template #icon>
            <NIcon><ShieldCheckmarkOutline /></NIcon>
          </template>
          允许并记住
        </NButton>
      </NSpace>
    </template>
  </BaseDialog>
</template>
