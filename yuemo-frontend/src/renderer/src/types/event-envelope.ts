// EventEnvelope -- SSE 推送和事件流的统一信封格式。
//
// 与后端 EventEnvelope.java record 对齐。
// seq 字段存在（非 null）= 持久化到 jsonl，可重放；
// seq 字段为 null = live-only，仅 SSE 推送，不持久化。
//
// SSE wire 格式（后端 EventController）：
//   event: message
//   data: {"id":"evt_xxx","type":"session.next.text.delta","data":{...},"seq":1,"workspaceId":"ws_xxx"}
//
// subagent 父子关系由 TurnStarted/TurnEnded/TurnFailed 事件的 ParentInfo 自携带，
// 前端据此建立 childSessionId -> parentSessionId 映射，其余事件靠 data.sessionId 查映射路由。

import type { SessionEventData, SessionEventType } from './events'

/**
 * 事件信封 -- 所有 SSE 推送的统一格式。
 *
 * 全局 SSE 架构：envelope 顶层带 workspaceId，前端按 (workspaceId, sessionId) 路由到对应 store。
 * sessionId 在 data 内（SessionEvent 字段），workspaceId 在顶层（由后端 EventBus 推送前填充）。
 *
 * @param id 事件 ID，"evt_" + ascending
 * @param type 事件类型字符串，如 "session.next.text.delta"
 * @param data 事件特定数据（SessionEventData 联合类型，内含 sessionId）
 * @param seq 事件序号（由 EventStore 在 append 时分配，会话内单调递增）；null 表示 live-only 事件
 * @param workspaceId 工作区 ID，前端按此字段路由到对应 workspace 的 session store
 */
export interface EventEnvelope<T extends SessionEventData = SessionEventData> {
  id: string
  type: SessionEventType
  data: T
  seq: number | null
  workspaceId: string | null
}

/**
 * 是否为 durable 事件（持久化到 jsonl）。
 *
 * ponytail: 用 != null 宽松相等--后端 non_null 序列化会让 seq=null 的事件该字段整段缺失，
 * 此时 envelope.seq 为 undefined（而非 null），严格相等 !== null 会误判为 durable 事件。
 */
export function isDurable(envelope: EventEnvelope): boolean {
  return envelope.seq != null
}

/**
 * 是否为 live-only 事件（不持久化）。
 *
 * ponytail: 用 == null 宽松相等--同 isDurable 的理由，覆盖 seq 字段缺失（undefined）的情况。
 */
export function isLive(envelope: EventEnvelope): boolean {
  return envelope.seq == null
}
