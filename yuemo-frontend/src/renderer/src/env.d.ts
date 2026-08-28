// Vite 客户端类型：为 import.meta.env / import.meta.glob 提供类型声明。
// 三斜线 reference 不受 tsconfig.web.json 中 compilerOptions.types 数组限制，故此处引用即可全局生效。
/// <reference types="vite/client" />

// GFM 任务列表插件缺类型声明，此处补充最小声明（Compatibility 默认导出）。
declare module 'markdown-it-task-lists' {
  import type MarkdownIt from 'markdown-it'
  interface TaskListsOptions {
    enabled?: boolean
    label?: boolean
    labelAfter?: boolean
  }
  const taskLists: (md: MarkdownIt, options?: Partial<TaskListsOptions>) => void
  export default taskLists
}