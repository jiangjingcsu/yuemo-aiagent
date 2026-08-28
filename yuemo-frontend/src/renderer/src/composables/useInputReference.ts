/**
 * 跨栏联动单例：文档树右键「添加到聊天框」→ InputBar 光标处插入 chip。
 * DocumentTree 与 InputBar 是 AppLayout 下的兄弟节点，用模块级单例解耦。
 */

/** 插入载荷：文件/目录引用（type 即 kind） */
export interface ReferenceInsertPayload {
  kind: 'file' | 'directory'
  /** 绝对路径（ground truth） */
  path: string
  /** 相对 cwd 路径（显示用） */
  rel: string
}

type InsertHandler = (payload: ReferenceInsertPayload) => boolean

/** 由 InputBar 在 mount/unmount 时注册/注销的处理器 */
let handler: InsertHandler | null = null

export function registerInputInsert(fn: InsertHandler | null): void {
  handler = fn
}

/** 文档树调用：有处理器则插入并返回 true；无处理器（InputBar 未挂载）返回 false */
export function insertInputReference(payload: ReferenceInsertPayload): boolean {
  if (!handler) return false
  return handler(payload)
}
