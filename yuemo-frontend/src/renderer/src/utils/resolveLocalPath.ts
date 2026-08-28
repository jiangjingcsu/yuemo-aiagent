// 本地文件路径解析工具：把"LLM 原始入参"（可能相对 cwd）归一化为绝对路径。
// 供文件变更列表/右侧栏 diff 等持有原始相对路径的场景在打开文件前使用。
// 语义对齐 MarkdownView 既有 resolveFilePath：绝对路径（Windows 盘符 / POSIX / 开头）原样返回，
// 相对路径结合工作区 cwd 拼接；无 cwd 时原样返回（由调用方决定是否可用）。

/** 判断是否绝对路径（Windows 盘符 D:\ 或 D:/，POSIX / 开头） */
export function isAbsolutePath(filePath: string): boolean {
  return /^[a-zA-Z]:[\\/]/.test(filePath) || filePath.startsWith('/')
}

/**
 * 归一化路径分隔符（反斜杠 → 正斜杠）。
 * 用于跨来源路径匹配：文档树走 Node path.join（Windows 反斜杠），工具入参/解析器拼正斜杠，
 * 归一化后同一文件只对应一个 key。
 */
export function normalizePath(p: string): string {
  return p.replace(/\\/g, '/')
}

/**
 * 将路径解析为绝对路径。
 * @param filePath 原始路径（LLM 入参，可能相对 cwd）
 * @param cwd 工作区主工作目录（可为空）
 * @returns 绝对路径（分隔符已归一化为正斜杠）；相对路径且无 cwd 时原样返回
 */
export function resolveLocalPath(filePath: string, cwd?: string | null): string {
  if (isAbsolutePath(filePath)) {
    return normalizePath(filePath)
  }
  if (!cwd) {
    return filePath
  }
  return normalizePath(cwd.replace(/[\\/]+$/, '') + '/' + filePath)
}
