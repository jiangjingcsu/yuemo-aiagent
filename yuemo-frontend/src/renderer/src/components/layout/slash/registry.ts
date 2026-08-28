/**
 * 引用类型注册表 —— skill/command/file/directory 统一展示与序列化元数据。
 * 后期新增引用类型（如 agent/rule）只在此追加一项。
 */
import { REFERENCE_ICONS } from './icons'

/** 引用类型：后期可扩展 */
export type ReferenceType = 'skill' | 'command' | 'file' | 'directory'

export interface ReferenceTypeMeta {
  /** 显示名 */
  label: string
  /** chip 主题色（对应 .command-chip[data-chip-type=...] 样式） */
  color: string
  /** LLM 短引用前缀（command 预留为空） */
  llmPrefix: string
  /** 是否路径类（file/directory 序列化为 FileMessagePart） */
  needsPath: boolean
  /** 内联 SVG 图标（Ionicons，stroke=currentColor 随 chip 主题色） */
  icon: string
}

export const REFERENCE_REGISTRY: Record<ReferenceType, ReferenceTypeMeta> = {
  skill: { label: '技能', color: 'skill', llmPrefix: '技能', needsPath: false, icon: REFERENCE_ICONS.skill },
  command: { label: '命令', color: 'command', llmPrefix: '', needsPath: false, icon: REFERENCE_ICONS.command },
  file: { label: '文件', color: 'file', llmPrefix: '文件', needsPath: true, icon: REFERENCE_ICONS.file },
  directory: { label: '目录', color: 'directory', llmPrefix: '目录', needsPath: true, icon: REFERENCE_ICONS.directory }
}
