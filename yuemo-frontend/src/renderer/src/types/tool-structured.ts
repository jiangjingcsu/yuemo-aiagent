// 工具结构化输出类型定义 —— 集中管理所有工具的 structured 字段类型。
//
// 与后端对齐：每个接口对应后端一个 record（通过 ToolExecutionResult.structured 返回，
// 经 SSE 推送到前端 ToolPart.state.structured 字段）。前端工具组件按 kind 字段判别。
//
// 字段名、可空性必须与后端 record 严格一致，避免序列化错位。
//
// 后端契约源：com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutput（sealed interface，
// permits 12 个子类）。本文件的 ToolStructured 联合类型必须与 permits 列表严格对齐。

import type { TodoItem } from './part'

// ============ 文件操作类 ============

/** Read 工具结构化输出（对齐后端 ReadOutput） */
export interface ReadStructured {
  kind: 'read'
  filePath: string
}

/** diff 单行（对齐后端 DiffLine record） */
export interface DiffLine {
  /** 行类型：add(新增) / del(删除) / context(未变) */
  type: 'add' | 'del' | 'context'
  /** 行文本内容 */
  text: string
}

/** diff hunk（对齐后端 DiffHunk record） */
export interface DiffHunk {
  /** 旧文件起始行号 */
  oldStart: number
  /** 旧文件行数 */
  oldLines: number
  /** 新文件起始行号 */
  newStart: number
  /** 新文件行数 */
  newLines: number
  /** diff 行列表 */
  lines: DiffLine[]
}

/** 文件变更 diff（对齐后端 FileChangeDiff record） */
export interface FileChangeDiff {
  /** 文件路径 */
  filePath: string
  /** 变更状态：added(新建) / modified(修改) / deleted(删除) */
  status: 'added' | 'modified' | 'deleted'
  /** 新增行数 */
  additions: number
  /** 删除行数 */
  deletions: number
  /** diff hunks（大文件截断时为 null） */
  hunks: DiffHunk[] | null
}

/** Write 工具结构化输出（对齐后端 WriteOutput） */
export interface WriteStructured {
  kind: 'write'
  filePath: string
  content: string
  chars: number | null
  truncated: boolean | null
  fileChangeDiff: FileChangeDiff | null
}

/** Edit 工具结构化输出（对齐后端 EditOutput） */
export interface EditStructured {
  kind: 'edit'
  filePath: string
  oldString: string
  newString: string
  replaceAll: boolean | null
  matchCount: number | null
  fileChangeDiff: FileChangeDiff | null
}

/** Grep 工具结构化输出（对齐后端 GrepOutput） */
export interface GrepStructured {
  kind: 'grep'
  pattern: string
  files: string[]
}

/** Glob 工具结构化输出（对齐后端 GlobOutput） */
export interface GlobStructured {
  kind: 'glob'
  pattern: string
  files: string[]
}

// ============ Shell 执行类 ============

/** Shell 工具结构化输出（对齐后端 ShellOutput，Bash/PowerShell 共用） */
export interface ShellOutput {
  kind: 'shell'
  stdout: string
  stderr: string
  exitCode: number | null
  timedOut: boolean
  stdoutTruncated: boolean
  stderrTruncated: boolean
}

// ============ Agent 编排类 ============

/** Agent 工具结构化输出（对齐后端 InvokeAgentOutput） */
export interface AgentStructured {
  kind: 'agent'
  childSessionId: string
  agentName: string
}

// ============ 网络访问类 ============

/** 单条搜索结果（对齐后端 websearch.SearchResult record） */
export interface SearchResult {
  title: string
  url: string
  snippet: string
  content: string
  /** 结果排名（部分 provider 不提供，可为 null） */
  rank: number | null
}

/** WebSearch 工具结构化输出（对齐后端 WebSearchOutput） */
export interface WebSearchStructured {
  kind: 'websearch'
  query: string
  provider: string
  results: SearchResult[]
}

/** WebFetch 工具结构化输出（对齐后端 WebFetchOutput） */
export interface WebFetchStructured {
  kind: 'webfetch'
  url: string
  format: string
  contentType: string
  length: number
  /** 实际生效的内容过滤策略（none/pruning/bm25），用于展示过滤标记 */
  filter?: string
}

// ============ 任务管理类 ============

/** TodoWrite 工具结构化输出（对齐后端 TodoOutput） */
export interface TodoStructured {
  kind: 'todo'
  todos: TodoItem[]
}

/** Workflow 工具结构化输出（对齐后端 WorkflowOutput） */
export interface WorkflowStructured {
  kind: 'workflow'
  runId: string
  scriptPath: string | null
}

/** ReportFindings 工具结构化输出（对齐后端 ReportOutput） */
export interface ReportStructured {
  kind: 'report_findings'
  count: number
  level: string | null
}

// ============ 联合类型 ============

/** 所有带 kind 判别的结构化输出联合类型（用于类型收窄） */
export type ToolStructured =
  | ReadStructured
  | WriteStructured
  | EditStructured
  | GrepStructured
  | GlobStructured
  | ShellOutput
  | AgentStructured
  | WebSearchStructured
  | WebFetchStructured
  | TodoStructured
  | WorkflowStructured
  | ReportStructured
