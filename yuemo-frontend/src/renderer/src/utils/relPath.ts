/** 绝对路径相对化（统一 / 分隔符），不在 base 内返回 null */
export function toRelativePath(abs: string, base: string): string | null {
  const norm = (p: string): string => p.replace(/\\/g, '/').replace(/\/+$/, '')
  const a = norm(abs)
  const b = norm(base)
  if (a === b) return '.'
  if (!a.startsWith(b + '/')) return null
  return a.slice(b.length + 1)
}
