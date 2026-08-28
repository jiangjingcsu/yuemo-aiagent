// 工具组件自动注册表 —— 参考 opencode ToolRegistry 的注册机制，改为编译期自动收集。
//
// 约定（零冲突并行关键）：
// - 每个工具子组件放在本目录，文件名形如 Tool{Xxx}Block.vue
// - 组件通过 <script lang="ts"> 块导出 toolNames: string[] 声明自己负责的工具名
//   （PascalCase，与后端 ToolType 枚举对齐，如 ['Bash','PowerShell']）
// - ToolDefaultBlock.vue 为兜底组件（不导出 toolNames），自动作为 DEFAULT_TOOL_COMPONENT
//
// 新增工具组件时只需往本目录加文件，无需修改本文件或 ToolBlock.vue，多 subagent 可零冲突并行。

import type { Component } from 'vue'

/** 自动收集本目录下所有 Tool*Block.vue（eager 同步加载） */
const modules = import.meta.glob('./Tool*Block.vue', { eager: true }) as Record<
  string,
  { default: Component; toolNames?: string[] }
>

/** toolName → 组件 映射（由各组件 export const toolNames 声明） */
export const TOOL_COMPONENTS: Record<string, Component> = {}

/** 兜底组件（未在 TOOL_COMPONENTS 命中的工具使用） */
let defaultComponent: Component | null = null

for (const [path, mod] of Object.entries(modules)) {
  // ToolDefaultBlock.vue 作为兜底，不参与 toolName 映射
  if (path.endsWith('ToolDefaultBlock.vue')) {
    defaultComponent = mod.default
    continue
  }
  if (!mod.toolNames || mod.toolNames.length === 0) continue
  for (const name of mod.toolNames) {
    TOOL_COMPONENTS[name] = mod.default
  }
}

export const DEFAULT_TOOL_COMPONENT: Component | null = defaultComponent
