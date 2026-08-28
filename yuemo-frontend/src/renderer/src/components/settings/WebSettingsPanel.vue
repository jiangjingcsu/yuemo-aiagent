<!--
  WebSettingsPanel：WebSearch / WebFetch 配置面板（独立 tab 专用）

  解决通用 ConfigSection 的两个问题：
    1. 参数冗余：不同 provider 参数完全不同（bocha/searxng/anysearch），
       不再一次性平铺所有 provider 参数，而是按「当前选中的 provider」只展示其专属字段；
    2. 输入框宽度：URL / API Key 等长参数需要足够宽的输入框（WebFieldItem 全宽渲染）。

  分区结构：
    - 基础区：搜索 Provider 单选 + 搜索公共字段（timeoutMs/defaultCount/connectTimeoutCapMs）
    - Provider 专属区：仅渲染当前选中 provider 的专属字段
    - 兜底/高级区：Mega 聚合 + 防反爬 + 探针（对所有 provider 生效）
    - WebFetch 区：抓取 timeoutMs/maxBytes/connectTimeoutCapMs

  数据来源：
    - 字段值从 settingsConfigStore.settings.tools.web.* 按路径读取
    - 数值约束（min/max/step/unit）与合法值从 settingsConfigStore.metadata 按路径获取
    - 字段 label/desc 以 web-field-schemas.ts 为准（自包含简短标签 + 下方注释）

  ponytail: 字段级即时 PATCH，与 ConfigSection 一致；失败时弹错误提示，成功不打扰。
  后端 metadata 中以 tools.web.search.* 前缀命名的字段在 web 段，patchField 按前缀路由到 web PATCH。
-->
<script setup lang="ts">
import { computed } from 'vue'
import { NForm, NFormItem, NSelect, NText, useMessage } from 'naive-ui'
import { useSettingsConfigStore } from '@renderer/stores/settings-config'
import ConfigGroupCard from './ConfigGroupCard.vue'
import WebFieldItem from './WebFieldItem.vue'
import type { FieldMeta } from '@renderer/types/api'
import {
  WEB_FETCH_FIELDS,
  WEB_SEARCH_COMMON_FIELDS,
  WEB_SEARCH_GLOBAL_FIELDS,
  WEB_SEARCH_PROVIDER_OPTIONS,
  getWebProviderFields
} from '@renderer/api/web-field-schemas'

const settingsConfigStore = useSettingsConfigStore()
const message = useMessage()

/** 当前选中 provider（从 settings.tools.web.search.provider 读取，缺省 anysearch） */
const currentProvider = computed<string>(() => {
  const v = getValueByPath('tools.web.search.provider')
  return typeof v === 'string' && v ? v : 'anysearch'
})

/** 当前 provider 的专属字段 schema */
const providerFields = computed(() => getWebProviderFields(currentProvider.value))

/** 按 path 从 settingsConfigStore.settings 取值（点分嵌套） */
function getValueByPath(path: string): unknown {
  const segments = path.split('.')
  let acc: unknown = settingsConfigStore.settings
  for (const seg of segments) {
    if (acc == null) return null
    acc = (acc as Record<string, unknown>)[seg]
  }
  return acc ?? null
}

/** 按 path 从 metadata 取 FieldMeta（找不到返回 null） */
function getMetaByPath(path: string): FieldMeta | null {
  return settingsConfigStore.metadata.find((m) => m.path === path) ?? null
}

/** 字段级即时 PATCH：变更后提交到后端，失败弹错误提示 */
async function handlePatch(path: string, value: unknown): Promise<void> {
  const ok = await settingsConfigStore.patchField(path, value)
  if (!ok) {
    message.error(settingsConfigStore.error ?? `保存失败：${path}`)
  }
}
</script>

<template>
  <div class="web-settings-panel">
    <!-- ============ WebSearch 基础区 ============ -->
    <ConfigGroupCard title="Web 搜索（基础）">
      <NForm label-placement="left" :label-width="200" class="web-form">
        <!-- Provider 单选 -->
        <NFormItem label="搜索 Provider" class="web-field-item">
          <NSelect
            :value="currentProvider"
            :options="WEB_SEARCH_PROVIDER_OPTIONS"
            class="web-input"
            @update:value="handlePatch('tools.web.search.provider', $event)"
          />
          <NText depth="3" class="web-field-desc">
            Web 搜索后端提供商，切换后下方仅展示该 provider 的专属参数；搜索失败统一降级到 Mega
          </NText>
        </NFormItem>
        <!-- 公共字段 -->
        <WebFieldItem
          v-for="path in WEB_SEARCH_COMMON_FIELDS"
          :key="path"
          :field="{ label: getMetaByPath(path)?.label ?? path, path, type: 'number' }"
          :meta="getMetaByPath(path)"
          :model-value="getValueByPath(path)"
          @update:model-value="handlePatch(path, $event)"
        />
      </NForm>
    </ConfigGroupCard>

    <!-- ============ WebSearch Provider 专属区 ============ -->
    <ConfigGroupCard
      v-if="providerFields.length > 0"
      :title="`${currentProvider} 专属参数`"
      :count="providerFields.length"
    >
      <NForm label-placement="left" :label-width="200" class="web-form">
        <WebFieldItem
          v-for="field in providerFields"
          :key="field.path"
          :field="field"
          :meta="getMetaByPath(field.path)"
          :model-value="getValueByPath(field.path)"
          @update:model-value="handlePatch(field.path, $event)"
        />
      </NForm>
    </ConfigGroupCard>

    <!-- ============ WebSearch 兜底/高级区 ============ -->
    <ConfigGroupCard title="Mega 兜底 / 反爬 / 探针" :count="WEB_SEARCH_GLOBAL_FIELDS.length">
      <NForm label-placement="left" :label-width="200" class="web-form">
        <WebFieldItem
          v-for="path in WEB_SEARCH_GLOBAL_FIELDS"
          :key="path"
          :field="{ label: getMetaByPath(path)?.label ?? path, path, type: 'number' }"
          :meta="getMetaByPath(path)"
          :model-value="getValueByPath(path)"
          @update:model-value="handlePatch(path, $event)"
        />
      </NForm>
    </ConfigGroupCard>

    <!-- ============ WebFetch 区 ============ -->
    <ConfigGroupCard title="Web 抓取" :count="WEB_FETCH_FIELDS.length">
      <NForm label-placement="left" :label-width="200" class="web-form">
        <WebFieldItem
          v-for="path in WEB_FETCH_FIELDS"
          :key="path"
          :field="{ label: getMetaByPath(path)?.label ?? path, path, type: 'number' }"
          :meta="getMetaByPath(path)"
          :model-value="getValueByPath(path)"
          @update:model-value="handlePatch(path, $event)"
        />
      </NForm>
    </ConfigGroupCard>
  </div>
</template>

<style scoped>
.web-settings-panel {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md, 12px);
}

.web-form {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
</style>