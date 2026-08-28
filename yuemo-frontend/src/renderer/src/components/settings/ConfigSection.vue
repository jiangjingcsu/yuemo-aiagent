<!--
  配置分区组件（按 group 过滤 metadata，再按 subGroup 二次分组，每组用 ConfigGroupCard 包裹渲染）

  职责：
    1. 从 settingsConfigStore.metadata 过滤出指定 group 的所有字段
    2. 按 subGroup 二次分组（subGroup=null 的字段不显示卡片标题，subGroup!=null 的按 subGroupLabel 分组展示）
    3. 保留后端原始顺序（不重排），避免字典序打乱业务分组的展示顺序
    4. 每个子分组用 ConfigGroupCard 包裹（卡片标题 + 字段数 + 左侧强调色边条），突出分组归属
    5. v-for 渲染 ConfigFieldRenderer，modelValue 从 settingsConfigStore.settings 按 path 取值
    6. 字段级即时 PATCH：监听 ConfigFieldRenderer 的 update:modelValue 事件，
       调 settingsConfigStore.patchField(path, newValue) 提交到后端
    7. 提交失败时通过 useMessage 反馈，settings 由 patchField 内部回滚（合并返回值失败时保留旧值）

  ponytail: 字段级即时 PATCH 是用户决策；多字段快速连续改动时后端按到达顺序串行处理，
  最后一次生效。NInputNumber 的失焦触发 @update:value（Naive UI 默认 change-on-blur），
  NSwitch/NSelect 的变更立即触发，符合"字段级即时"语义。
-->
<script setup lang="ts">
import { computed } from 'vue'
import { NForm, NText, useDialog, useMessage } from 'naive-ui'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import ConfigFieldRenderer from './ConfigFieldRenderer.vue'
import ConfigGroupCard from './ConfigGroupCard.vue'
import type { FieldMeta } from '@renderer/types/api'

const props = defineProps<{
  /** 字段所属 group（appearance/chat/tools/mcp/agents） */
  group: string
  /** 分区标题（可选，省略时不显示标题） */
  title?: string
  /** 仅渲染指定 subGroup 的字段（可选，如 compaction）；为空则不过滤 */
  includeSubGroup?: string
  /**
   * 排除指定 subGroup 的字段（可选，如 compaction）；为空则不过滤。与 includeSubGroup 互斥。
   * 支持数组（如 ['compaction', 'sessionRetention']）一次排除多个子组。
   */
  excludeSubGroup?: string | string[]
  /**
   * 排除指定 path 的字段（可选，如记忆段的 memory.enabled 被父组件自定义渲染为组合区块）。
   * 用于将个别字段从通用渲染中拿出来，与 subGroup 级排除互不冲突、可叠加。
   */
  excludePaths?: string[]
  /**
   * 主开关依赖隐藏：{ 主开关字段路径: [依赖字段路径...] }。
   * 当主开关字段当前值为 false/falsy 时，隐藏对应依赖字段（如 pruneEnabled=false 时隐藏微压缩相关参数）。
   */
  dependents?: Record<string, string[]>
  /**
   * 主开关依赖置灰：{ 主开关字段路径: [依赖字段路径...] }。
   * 当主开关字段当前值为 false/falsy 时，将依赖字段置灰禁用（仍可见、可读，但不可点击/修改，
   * 如 llmHttpEnabled=false 时置灰请求/响应记录开关）。
   */
  disabledDependents?: Record<string, string[]>
  /**
   * 手动提交模式（默认 false = 字段级即时 PATCH）：
   * true 时字段变化不再即时 PATCH，改为通过 `change` 事件上抛给父组件维护草稿，
   * 由父组件统一提交（如记忆页的「保存」按钮）。显隐 dependents 与显示值仍基于 store.settings 响应式生效。
   */
  manual?: boolean
  /**
   * 危险值二次确认：{ [字段路径]: { [危险值]: 确认文案 } }。
   * 当字段被改为命中危险值时，先弹二次确认框，用户确认后才提交；取消则不产生任何修改。
   * 用于高影响配置（如全局权限模式切「完全访问」），避免误触跳过安全提示。
   */
  confirmBeforePatch?: Record<string, Record<string, string>>
}>()

const emit = defineEmits<{ change: [path: string, value: unknown] }>()

const settingsConfigStore = useSettingsConfigStore()
const message = useMessage()
const dialog = useDialog()

/**
 * 按 group 过滤 metadata 字段，保留后端原始顺序。
 *
 * 后端 ChatSettingsMetadataProvider.all() 已按 ask → compaction → llmHttp → debug 等
 * 逻辑分组顺序定义，前端不再重排，避免字典序打乱业务分组的展示顺序
 * （如 compaction.hardLimitThresholdPct 字典序会排在 compaction.warningThresholdPct 之前）。
 *
 * ponytail: settingsConfigStore.metadata 由各段 GET 填充；未加载时返回空数组，
 * 父组件应确保进入此 tab 前已调 fetchSegment(段标识)（SettingsView watch(activeTab) 按段懒加载）。
 */
const fields = computed<FieldMeta[]>(() => {
  return settingsConfigStore.metadata.filter((m) => {
    if (m.group !== props.group) return false
    if (props.includeSubGroup && m.subGroup !== props.includeSubGroup) return false
    if (props.excludeSubGroup && isExcluded(m.subGroup, props.excludeSubGroup)) return false
    // path 级排除：被父组件自定义渲染的字段不再通用渲染（如 memory.enabled 组合区块）
    if (props.excludePaths?.includes(m.path)) return false
    // 主开关依赖隐藏：主开关为 false 时剔除其依赖字段
    if (isHiddenByDependent(m.path)) return false
    return true
  })
})

/**
 * 判断 subGroup 是否命中排除列表（兼容单值字符串与字符串数组）。
 * @param subGroup 字段子分组标识
 * @param exclude 排除配置（单值或数组）
 * @returns 命中排除列表时为 true
 */
function isExcluded(subGroup: string | null, exclude: string | string[]): boolean {
  const excluded = Array.isArray(exclude) ? exclude : [exclude]
  return subGroup != null && excluded.includes(subGroup)
}

/**
 * 判断字段是否因主开关关闭而被隐藏。
 * @param path 字段路径
 * @returns 主开关为 false 且该字段在依赖列表内时为 true
 */
function isHiddenByDependent(path: string): boolean {
  const dependents = props.dependents
  if (!dependents) return false
  for (const [masterPath, dependentPaths] of Object.entries(dependents)) {
    if (dependentPaths.includes(path) && !getValueByPath(masterPath)) {
      return true
    }
  }
  return false
}

/**
 * 判断字段是否因主开关关闭而被置灰禁用（disabledDependents）。
 * @param path 字段路径
 * @returns 主开关为 false 且该字段在依赖列表内时为 true
 */
function isDisabledByDependent(path: string): boolean {
  const disabledDependents = props.disabledDependents
  if (!disabledDependents) return false
  for (const [masterPath, dependentPaths] of Object.entries(disabledDependents)) {
    if (dependentPaths.includes(path) && !getValueByPath(masterPath)) {
      return true
    }
  }
  return false
}

/**
 * 按 subGroup 二次分组，保持后端原始顺序。
 *
 * subGroup=null 的字段归入 label='' 组（不显示卡片标题，直接渲染）；
 * subGroup 非空的字段按 subGroupLabel 分组，每组用 ConfigGroupCard 包裹并显示中文子组标题。
 * 返回 Array<{label, count, fields}>，label 非空时模板中渲染卡片标题。
 */
const groupedFields = computed<Array<{ label: string; count: number; fields: FieldMeta[] }>>(() => {
  const groups = new Map<string, FieldMeta[]>()
  for (const field of fields.value) {
    const key = field.subGroup ?? ''
    const list = groups.get(key)
    if (list) {
      list.push(field)
    } else {
      groups.set(key, [field])
    }
  }
  return Array.from(groups.entries()).map(([key, list]) => ({
    label: key === '' ? '' : (list[0]?.subGroupLabel ?? key),
    count: list.length,
    fields: list
  }))
})

/**
 * 按 path 从 settingsConfigStore.settings 取值。
 *
 * 支持点分嵌套路径，如 "chat.ask.timeoutSeconds"。
 * 中间节点为 null/undefined 时返回 null（让控件显示占位符或默认值）。
 */
function getValueByPath(path: string): unknown {
  const segments = path.split('.')
  let acc: unknown = settingsConfigStore.settings
  for (const seg of segments) {
    if (acc == null) return null
    acc = (acc as Record<string, unknown>)[seg]
  }
  return acc ?? null
}

/**
 * 字段级即时 PATCH：失焦/变更后立即提交到后端。
 *
 * 失败时弹错误提示；成功时不弹提示（避免频繁打扰，用户能看到表单值已更新即视为成功）。
 * patchSettings 内部会合并后端返回的完整 values 到 settings.value，保证状态同步。
 */
async function handlePatch(path: string, value: unknown): Promise<void> {
  const ok = await settingsConfigStore.patchField(path, value)
  if (!ok) {
    message.error(settingsConfigStore.error ?? `保存失败：${path}`)
  }
}

/**
 * 命中危险值检查：{ path: { 危险值: 确认文案 } }。
 * @param path 字段路径
 * @param value 变更后的字段值
 * @returns 命中危险值时返回确认文案，否则 null
 */
function shouldConfirmBeforePatch(path: string, value: unknown): string | null {
  const rules = props.confirmBeforePatch?.[path]
  if (!rules) return null
  return rules[String(value)] ?? null
}

/**
 * 字段变更统一入口：manual 模式上抛 `change` 供父组件维护草稿；否则即时 PATCH。
 * 变更值命中 confirmBeforePatch 危险值时，先弹二次确认框，确认后才提交，取消则丢弃本次变更。
 */
function onFieldUpdate(path: string, value: unknown): void {
  const confirmMessage = shouldConfirmBeforePatch(path, value)
  if (confirmMessage) {
    dialog.warning({
      title: '危险操作确认',
      content: confirmMessage,
      positiveText: '确认切换',
      negativeText: '取消',
      async onPositiveClick() {
        if (props.manual) {
          emit('change', path, value)
        } else {
          await handlePatch(path, value)
        }
      }
    })
    return
  }
  if (props.manual) {
    emit('change', path, value)
  } else {
    void handlePatch(path, value)
  }
}
</script>

<template>
  <div class="config-section">
    <!-- 头部行：标题（可选）+ header-extra 具名插槽（如记忆页保存按钮）；title 为空时仅渲染插槽内容 -->
    <div v-if="title || $slots['header-extra']" class="config-section-header">
      <h3 v-if="title" class="config-section-title">
        {{ title }}
        <NText depth="3" style="font-size: 12px; font-weight: normal; margin-left: 8px;">
          共 {{ fields.length }} 项
        </NText>
      </h3>
      <!-- 行右侧扩展区（可选）：使用方通过 margin-left:auto 推到最右 -->
      <slot name="header-extra" />
    </div>
    <template v-if="fields.length > 0">
      <ConfigGroupCard
        v-for="grp in groupedFields"
        :key="grp.label || 'default'"
        :title="grp.label"
        :count="grp.count"
      >
        <NForm label-placement="left" :label-width="160" class="config-form">
          <ConfigFieldRenderer
            v-for="meta in grp.fields"
            :key="meta.path"
            :meta="meta"
            :model-value="getValueByPath(meta.path)"
            :disabled="isDisabledByDependent(meta.path)"
            @update:model-value="onFieldUpdate(meta.path, $event)"
          />
        </NForm>
      </ConfigGroupCard>
    </template>
    <NText v-else depth="3" style="font-size: 12px;">
      无可配置项
    </NText>
  </div>
</template>

<style scoped>
.config-section {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md, 12px);
}

.config-section-header {
  display: flex;
  align-items: center;
}

.config-section-title {
  margin: 0 0 4px 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary);
  display: flex;
  align-items: center;
}

.config-form {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
</style>
