/**
 * Slash 菜单共享类型。
 *
 * 统一命令和技能为 SlashMenuItem，供 SlashMenu 展示和 InputBar 序列化使用。
 */
import type { ResourceScope } from '@renderer/types/api'
import type { ReferenceType } from './registry'

/** Slash 菜单项类型（兼容旧引用，等同 ReferenceType） */
export type SlashItemType = ReferenceType

/**
 * Slash 菜单条目 —— 命令和技能的统一展示模型。
 *
 * 命令和技能在前端 slash 菜单中混合展示，通过 type 字段区分。
 * 选中后根据 type 序列化为对应的 MessagePart。
 */
export interface SlashMenuItem {
  /** 条目类型：命令 / 技能 */
  type: ReferenceType
  /** 命令或技能名称 */
  name: string
  /** 描述（菜单展示文案） */
  description: string
  /** 来源标识 */
  source: ResourceScope
}

/** scope 标签映射 */
export const SCOPE_LABEL: Record<ResourceScope, string> = {
  embedded: '内置',
  global: '全局',
  project: '项目'
}

/** scope 对应的 NTag type */
export const SCOPE_TAG_TYPE: Record<ResourceScope, 'info' | 'success' | 'warning'> = {
  embedded: 'info',
  global: 'success',
  project: 'warning'
}
