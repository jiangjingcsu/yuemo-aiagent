/**
 * 消息文本中引用标记（<yuemo_ref>）的解析与剥离。
 * 同时兼容旧格式 <yuemo_slash_lable name="x" />（历史消息兜底）。
 */

export type UserSegment =
  | { type: 'text'; content: string }
  | { type: 'skill'; name: string }
  | { type: 'command'; name: string }
  | { type: 'file'; kind: 'file'; path: string }
  | { type: 'directory'; kind: 'directory'; path: string }

/** 统一标记 + 旧格式标记；[1]=kind [2]=name [3]=path [4]=旧格式 name */
const MARKER_RE = /<yuemo_ref\s+kind="(skill|command|file|directory)"(?:\s+name="([^"]*)")?(?:\s+path="([^"]*)")?\s*\/>|<yuemo_slash_lable\s+name="([^"]+)"\s*\/>/g

export function parseUserMessageSegments(text: string): UserSegment[] {
  const segments: UserSegment[] = []
  let lastIndex = 0
  let m: RegExpExecArray | null
  MARKER_RE.lastIndex = 0
  while ((m = MARKER_RE.exec(text)) !== null) {
    if (m.index > lastIndex) {
      segments.push({ type: 'text', content: text.slice(lastIndex, m.index) })
    }
    const kind = m[1]
    if (kind === 'file') {
      segments.push({ type: 'file', kind, path: m[3] ?? '' })
    } else if (kind === 'directory') {
      segments.push({ type: 'directory', kind, path: m[3] ?? '' })
    } else if (kind === 'skill' || m[4] != null) {
      segments.push({ type: 'skill', name: m[2] ?? m[4] ?? '' })
    } else if (kind === 'command') {
      segments.push({ type: 'command', name: m[2] ?? '' })
    }
    lastIndex = MARKER_RE.lastIndex
  }
  if (lastIndex < text.length) {
    segments.push({ type: 'text', content: text.slice(lastIndex) })
  }
  return segments
}

/** 剥离引用标记，保留显示名（复制/导航用） */
export function stripReferenceMarkers(text: string): string {
  return text.replace(MARKER_RE, (_all, kind, name, path, legacyName) => {
    if (kind === 'file' || kind === 'directory') return path ?? ''
    return name ?? legacyName ?? ''
  })
}
