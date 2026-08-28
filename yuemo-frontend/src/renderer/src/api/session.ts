// 会话相关 REST API（对应后端 SessionController / PromptController / TurnController）
//
// 对齐 opencode 的 /api/session 端点设计：
//   POST   /api/session                       — 创建会话
//   GET    /api/session?workspaceId=          — 列出会话
//   GET    /api/session/:id?workspaceId=      — 查询会话详情
//   DELETE /api/session/:id?workspaceId=      — 删除会话
//   POST   /api/session/:id/archive           — 归档会话
//   POST   /api/session/:id/prompt            — admit prompt（202 Accepted）
//   POST   /api/session/:id/prompt/interrupt  — 中断当前 turn（无 workspaceId 参数）
//   GET    /api/session/:id/turn              — 按 turn 聚合分页查询历史对话
//   DELETE /api/session/:id/turn/:turnId      — 删除指定 turn（仅删对话记录，不回滚文件）
//   POST   /api/session/:id/turn/:turnId/rollback — 回退到指定 turn 之前（删该 turn 及之后所有 turn + 回滚文件）

import { request, resolveUrl, ApiError, TimeoutError, readRequestTimeoutMs } from './client'
import type {
  PermissionMode,
  SessionInfo,
  SessionSummary,
  ToolMode,
  TurnListResponse,
  TurnMutationResponse,
  UsageSnapshot
} from '@renderer/types/session'
import type { ChatContextInfo } from '@renderer/types/session-message'
import type { ChangedSection, PermissionAskedData } from '@renderer/types/events'
import type { EventEnvelope } from '@renderer/types/event-envelope'

// ============ 请求 / 响应类型 ============

/**
 * 创建会话请求（POST /api/session）。
 *
 * 承载 workspaceId + permissionMode + 可选 agent/provider/model/ttsEnabled。 agent/provider/model 非空时由后端直接固化为
 * session 属性，缺失时后端回落到 defaultAgent/defaultModel。 草稿态前端预选 agent/model 后，发送首条消息创建会话时
 * 通过本请求同步到后端 session.meta，避免修改全局 settings.json 的 defaultModel/defaultAgent。
 * ttsEnabled 为草稿态语音模式激活时透传的初始播报开关，避免首条 AI 回复丢失语音。
 */
export interface CreateSessionRequest {
  /** 工作区 ID（必填，前端必须先创建 Workspace 再创建 Session） */
  workspaceId: string
  /** 必填：草稿态当前生效的权限模式（无论是否修改过都发送），后端强制校验缺失返回 400 */
  permissionMode: PermissionMode
  /** 初始 agent 名称（草稿态前端预选，创建会话时同步后端），null 时后端回退 defaultAgent */
  agent?: string | null
  /** 初始模型提供商（草稿态前端预选，与 model 同时传或同时缺失），null 时后端回退 defaultModel.provider */
  provider?: string | null
  /** 初始模型标识（草稿态前端预选，与 provider 同时传或同时缺失），null 时后端回退 defaultModel.model */
  model?: string | null
  /** 初始会话 TTS 播报开关（草稿态语音模式激活时透传），缺省时后端默认 false */
  ttsEnabled?: boolean
  /** 初始工具管理模式 code（all/hidden/search，草稿态前端预选），缺省时后端回落全局默认 hiddenTools.mode */
  toolMode?: ToolMode | null
}

/**
 * 图片附件引用（与后端 MediaRef 对齐）。
 *
 * - delivery=url：type 为 "image_url"，url 为对象存储上传后的公网直链
 * - delivery=base64：type 为 "image_url"，base64Data 为 data URL，url 同步填充 data URL 供乐观显示
 */
export interface AttachmentRef {
  type: 'image_url'
  url: string
  /** base64 编码的图片数据（data URL 格式），仅 delivery=base64 时设置 */
  base64Data?: string
}

/** prompt admit 请求（POST /api/session/:id/prompt） */
export interface AdmitPromptRequest {
  prompt?: string
  /** 结构化输入部分数组（text/skill/command），非空时后端优先按 parts 解析 */
  parts?: import('@renderer/types/api').MessagePart[] | null
  /** 图片附件 URL 列表，后端转为 MediaRef 传给 LLM。无附件时传 null 或省略 */
  attachments?: AttachmentRef[] | null
  /** 用户输入来源：'text' 打字（默认）/ 'voice' 语音转写。语音来源的消息后端会注入语音上下文包装 */
  inputMode?: 'text' | 'voice'
}

/** 图片上传响应（POST /api/images 返回体） */
export interface ImageUploadResponse {
  /** 图片公网直链 URL（对象存储上传后的可访问地址） */
  url: string
}

/** prompt admit 响应（202 Accepted） */
export interface AdmitPromptResponse {
  /** 分配的消息 ID（"msg_" 前缀） */
  messageId: string
}

// ============ 会话 CRUD ============

/** 创建会话（POST /api/session） */
export function createSession(body: CreateSessionRequest): Promise<SessionInfo> {
  return request<SessionInfo>('/api/session', {
    method: 'POST',
    body: JSON.stringify(body)
  })
}

/** 列出会话（GET /api/session?workspaceId=&includeArchived=） */
export function listSessions(workspaceId: string, includeArchived = false): Promise<SessionSummary[]> {
  const params = new URLSearchParams({ workspaceId, includeArchived: String(includeArchived) })
  return request<SessionSummary[]>(`/api/session?${params.toString()}`)
}

/** 查询会话详情（GET /api/session/:id?workspaceId=） */
export function getSession(id: string, workspaceId: string): Promise<SessionInfo> {
  const params = new URLSearchParams({ workspaceId })
  return request<SessionInfo>(`/api/session/${id}?${params.toString()}`)
}

/**
 * 查询当前 session 的上下文信息（GET /api/session/:id/context?workspaceId=&sections=）。
 *
 * 返回 ChatContext 的结构化信息：统计快照（始终返回）+ systemSections 元数据 + messages 摘要 + 工具白名单。
 * 供前端 ContextPanel 的"其他"tab 展示上下文组成。会话从未发起过 turn 时返回空快照。
 *
 * 按模块拉取：传入 sections 时仅返回对应模块，其他模块字段为 null（统计快照始终返回）。
 * 前端收到 ContextChangedSignal 后根据 changedSections 标记组装 sections 参数，
 * 仅拉取变化的模块以节省带宽；响应里非 null 字段合并到本地缓存，null 字段保留旧值。
 *
 * @param id 会话 ID
 * @param workspaceId 工作区 ID
 * @param sections 可选，指定拉取的模块（'system'/'messages'/'tools' 任意组合），缺省时全量拉取
 */
export function getContextInfo(
  id: string,
  workspaceId: string,
  sections?: ChangedSection[]
): Promise<ChatContextInfo> {
  const params = new URLSearchParams({ workspaceId })
  if (sections && sections.length > 0) {
    params.set('sections', sections.join(','))
  }
  return request<ChatContextInfo>(`/api/session/${id}/context?${params.toString()}`)
}

/**
 * 手动压缩上下文（POST /api/session/:id/compact?workspaceId=）。
 *
 * 同步阻塞直到压缩完成。压缩进度通过 SSE 事件流（CompactionStarted/CompactionEnded）
 * 实时推送，由 session store handleEvent 处理。session busy 时后端返回 409。
 */
export function compactSession(id: string, workspaceId: string): Promise<void> {
  const params = new URLSearchParams({ workspaceId })
  return request<void>(`/api/session/${id}/compact?${params.toString()}`, { method: 'POST' })
}

/**
 * 查询会话的 token 用量账本（GET /api/session/{id}/usage?workspaceId=）。
 *
 * 返回由 LLM 调用返回的真实 usage 累计的不可变快照（sessionTotals + 各 turn 明细含 step）。
 * turn 空闲时返回持久化基线；turn 执行中返回实时快照（含进行中 turn 已累计的 step 明细）。
 * 供前端 ContextPanel 用量区块展示真实 token 消耗。
 */
export function getSessionUsage(id: string, workspaceId: string): Promise<UsageSnapshot> {
  const params = new URLSearchParams({ workspaceId })
  return request<UsageSnapshot>(`/api/session/${id}/usage?${params.toString()}`)
}

/** 删除会话（DELETE /api/session/:id?workspaceId=） */
export function deleteSession(id: string, workspaceId: string): Promise<void> {
  const params = new URLSearchParams({ workspaceId })
  return request<void>(`/api/session/${id}?${params.toString()}`, { method: 'DELETE' })
}

/** 归档会话（POST /api/session/:id/archive?workspaceId=） */
export function archiveSession(id: string, workspaceId: string): Promise<SessionInfo> {
  const params = new URLSearchParams({ workspaceId })
  return request<SessionInfo>(`/api/session/${id}/archive?${params.toString()}`, { method: 'POST' })
}

/** 恢复归档会话（POST /api/session/:id/unarchive?workspaceId=） */
export function unarchiveSession(id: string, workspaceId: string): Promise<SessionInfo> {
  const params = new URLSearchParams({ workspaceId })
  return request<SessionInfo>(`/api/session/${id}/unarchive?${params.toString()}`, { method: 'POST' })
}

/**
 * 切换会话权限模式（PUT /api/session/:id/permission-mode?workspaceId=）。
 *
 * 持久化到 session.json，控制工具执行时的权限检查行为。仅已有会话调用；
 * 草稿态在 createSession 时传初始 permissionMode，无需调本端点。
 */
export function switchPermissionMode(
  id: string,
  workspaceId: string,
  permissionMode: PermissionMode
): Promise<SessionInfo> {
  const params = new URLSearchParams({ workspaceId })
  return request<SessionInfo>(`/api/session/${id}/permission-mode?${params.toString()}`, {
    method: 'PUT',
    body: JSON.stringify({ permissionMode })
  })
}

/**
 * 切换会话工具管理模式（PUT /api/session/:id/tool-mode?workspaceId=）。
 *
 * 持久化到 session.json，控制工具暴露给 LLM 的策略。已有会话中途切换经二次确认后调用；
 * 草稿态在 createSession 时传初始 toolMode，无需调本端点。切换清空搜索模式已装载的动态工具名单，
 * 使原工具 k-v 缓存失效、下一 turn 按新模式重装。
 */
export function switchToolMode(
  id: string,
  workspaceId: string,
  toolMode: ToolMode
): Promise<SessionInfo> {
  const params = new URLSearchParams({ workspaceId })
  return request<SessionInfo>(`/api/session/${id}/tool-mode?${params.toString()}`, {
    method: 'PUT',
    body: JSON.stringify({ toolMode })
  })
}

/**
 * 切换会话模型（PUT /api/session/:id/model?workspaceId=）。
 *
 * 模型是 session 属性，由前端修改 session meta 一次发送一次（不走 per-turn prompt 覆盖）。
 * session 进行中（busy）时后端返回 409。
 */
export function switchModel(
  id: string,
  workspaceId: string,
  provider: string,
  model: string
): Promise<SessionInfo> {
  const params = new URLSearchParams({ workspaceId })
  return request<SessionInfo>(`/api/session/${id}/model?${params.toString()}`, {
    method: 'PUT',
    body: JSON.stringify({ provider, model })
  })
}

/**
 * 切换会话 TTS 播报开关（PUT /api/session/:id/tts-enabled?workspaceId=）。
 *
 * TTS 是 session 级属性，由前端 InputBar 喇叭按钮 / 麦克风联动修改 session meta 持久化，
 * 不修改全局 settings.json。session 进行中（busy）时后端返回 409。
 */
export function switchTtsEnabled(
  id: string,
  workspaceId: string,
  enabled: boolean
): Promise<SessionInfo> {
  const params = new URLSearchParams({ workspaceId })
  return request<SessionInfo>(`/api/session/${id}/tts-enabled?${params.toString()}`, {
    method: 'PUT',
    body: JSON.stringify({ enabled })
  })
}

// ============ prompt admit ============

/** 提交 prompt（POST /api/session/:id/prompt），同步返回 Admitted，异步触发 chatStream */
export function admitPrompt(id: string, body: AdmitPromptRequest): Promise<AdmitPromptResponse> {
  return request<AdmitPromptResponse>(`/api/session/${id}/prompt`, {
    method: 'POST',
    body: JSON.stringify(body)
  })
}

/**
 * 上传图片到对象存储（POST /api/images）。
 *
 * 后端代理对象存储（MinIO/OSS 等）上传，返回公网直链 URL。
 * 前端不接触存储凭证。上传不依赖 session——草稿态（尚未创建后端会话）也能上传，
 * 图片 URL 只是普通附件，在发送消息时随 attachments 传入。
 *
 * @param provider 对象存储 provider key（来自当前模型 delivery.provider，缺省时后端回退第一个已配置 provider）
 *
 * ponytail: 不复用通用 request 函数——它会强制设置 Content-Type: application/json，
 * 而 multipart/form-data 必须由浏览器自动添加 boundary。这里直接用 fetch，
 * 复用 resolveUrl/ApiError/TimeoutError/超时配置，保持错误模型一致。
 *
 * 错误响应：文件超限/类型非法 400、上传失败 500。
 * 后端错误体为 JSON 字符串，这里读取后透传给 ApiError.message。
 */
export async function uploadImage(file: File, provider?: string | null): Promise<ImageUploadResponse> {
  const url = resolveUrl('/api/images')
  const formData = new FormData()
  formData.append('file', file)
  if (provider) formData.append('provider', provider)

  const timeoutMs = readRequestTimeoutMs()
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)

  try {
    const resp = await fetch(url, {
      method: 'POST',
      body: formData,
      signal: controller.signal
    })
    if (!resp.ok) {
      let msg = `HTTP ${resp.status}`
      try {
        const text = await resp.text()
        if (text) msg = text
      } catch {
        // 忽略读取响应体失败
      }
      throw new ApiError(resp.status, msg)
    }
    return (await resp.json()) as ImageUploadResponse
  } catch (e) {
    if (e instanceof DOMException && e.name === 'AbortError') {
      throw new TimeoutError(timeoutMs)
    }
    throw e
  } finally {
    clearTimeout(timer)
  }
}

// ============ ASR 语音输入 ============

/** 音频上传响应（POST /api/audio 返回体） */
export interface AudioUploadResponse {
  /** 音频公网直链 URL（供 /api/asr/transcribe 下载转写） */
  url: string
}

/** ASR 转写响应（POST /api/asr/transcribe 返回体） */
export interface AsrTranscribeResponse {
  /** 转写后的完整文本 */
  text: string
}

/**
 * 上传音频到 MinIO（POST /api/audio）。
 *
 * 与 {@link uploadImage} 同模式：后端统一持有 MinIO 凭证，前端不接触 key。
 * 不依赖 session——草稿态也能上传，音频 URL 随即用于调用 {@link transcribeAudio}。
 *
 * ponytail: 不复用通用 request 函数——它会强制设置 Content-Type: application/json，
 * 而 multipart/form-data 必须由浏览器自动添加 boundary。直接用 fetch 复用 resolveUrl/ApiError/
 * TimeoutError/超时配置，保持错误模型一致。
 *
 * 错误响应：类型非法 400、超限 400、未配置/上传失败 500。
 */
export async function uploadAudio(file: Blob, filename = 'voice.wav'): Promise<AudioUploadResponse> {
  const url = resolveUrl('/api/audio')
  const formData = new FormData()
  formData.append('file', file, filename)

  const timeoutMs = readRequestTimeoutMs()
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)

  try {
    const resp = await fetch(url, {
      method: 'POST',
      body: formData,
      signal: controller.signal
    })
    if (!resp.ok) {
      let msg = `HTTP ${resp.status}`
      try {
        const text = await resp.text()
        if (text) msg = text
      } catch {
        // 忽略读取响应体失败
      }
      throw new ApiError(resp.status, msg)
    }
    return (await resp.json()) as AudioUploadResponse
  } catch (e) {
    if (e instanceof DOMException && e.name === 'AbortError') {
      throw new TimeoutError(timeoutMs)
    }
    throw e
  } finally {
    clearTimeout(timer)
  }
}

/**
 * 转写音频 URL 为文字（POST /api/asr/transcribe）。
 *
 * 入参 audioUrl 由 {@link uploadAudio} 上传得到。provider/model 可选，缺省时后端用配置默认值。
 * 转写是同步阻塞调用，超时由 {@link readRequestTimeoutMs} 控制（用户可在设置页调大）。
 * @param audioUrl 音频公网直链
 * @param provider 可选 provider（如 dashscope / volcengine / system），缺省用后端默认
 * @param model 可选模型标识，缺省用后端默认
 */
export function transcribeAudio(
  audioUrl: string,
  provider?: string | null,
  model?: string | null
): Promise<AsrTranscribeResponse> {
  const body: Record<string, string> = { audioUrl }
  if (provider) body.provider = provider
  if (model) body.model = model
  return request<AsrTranscribeResponse>('/api/asr/transcribe', {
    method: 'POST',
    body: JSON.stringify(body)
  })
}

/**
 * 将 Blob 读取为纯 base64 字符串（不含 data: URL 前缀）。
 *
 * 后端 AsrTranscribeController 直接 {@code Base64.decode(audioBase64)}，故不能带 "data:..." 前缀。
 */
export function blobToBase64(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => {
      const dataUrl = reader.result as string
      const comma = dataUrl.indexOf(',')
      resolve(comma >= 0 ? dataUrl.slice(comma + 1) : dataUrl)
    }
    reader.onerror = () => reject(reader.error ?? new Error('读取音频失败'))
    reader.readAsDataURL(blob)
  })
}

/**
 * 转写 base64 音频为文字（POST /api/asr/transcribe，delivery=base64 模式）。
 *
 * 不经对象存储，省去上传往返。入参 audioBase64 由 {@link blobToBase64} 得到（纯 base64）。
 * provider/model 可选，缺省时后端用配置默认值。
 */
export function transcribeAudioBase64(
  audioBase64: string,
  provider?: string | null,
  model?: string | null
): Promise<AsrTranscribeResponse> {
  const body: Record<string, string> = { audioBase64 }
  if (provider) body.provider = provider
  if (model) body.model = model
  return request<AsrTranscribeResponse>('/api/asr/transcribe', {
    method: 'POST',
    body: JSON.stringify(body)
  })
}

/** 中断当前 turn（POST /api/session/:id/prompt/interrupt） */
export function interruptPrompt(id: string): Promise<void> {
  return request<void>(`/api/session/${id}/prompt/interrupt`, { method: 'POST' })
}

// ============ 用户问题询问回复 ============

/** 用户问题回复请求体（POST /api/session/:id/questions/:askId/resolve） */
export interface UserQuestionResolveRequest {
  /** 问题文本 → 用户选择的 label（多选时多个 label 以逗号分隔） */
  answers: Record<string, string>
}

/** 用户问题回复响应 */
export interface UserQuestionResolveResponse {
  askId: string
  /** true 表示唤醒阻塞线程成功；false 表示 askId 不存在或已超时 */
  resolved: boolean
}

/**
 * 回复用户问题询问（POST /api/session/:id/questions/:askId/resolve）。
 *
 * 前端收到 session.next.user_question.asked SSE 事件后展示对话框， 用户选择后调用此端点提交答案，唤醒后端阻塞的工具执行线程。
 */
export function resolveUserQuestion(
  sessionId: string,
  askId: string,
  answers: Record<string, string>
): Promise<UserQuestionResolveResponse> {
  return request<UserQuestionResolveResponse>(`/api/session/${sessionId}/questions/${askId}/resolve`, {
    method: 'POST',
    body: JSON.stringify({ answers } satisfies UserQuestionResolveRequest)
  })
}

// ============ 权限询问回复 ============

/** 权限决策类型（与后端 PermissionEffect 枚举的 code 对齐，前端仅提交 allow/deny） */
export type PermissionDecision = 'allow' | 'deny'

/** 权限询问回复请求（对应后端 PermissionResolveRequest） */
export interface PermissionResolveRequest {
  /** 用户决策：allow=允许，deny=拒绝 */
  decision: PermissionDecision
  /** 是否记住决策（true=用户选择"始终允许/始终拒绝"，未来可用于更新权限规则缓存） */
  remember: boolean
}

/** 权限询问回复响应 */
export interface PermissionResolveResponse {
  askId: string
  /** true 表示唤醒阻塞线程成功；false 表示 askId 不存在或已超时 */
  resolved: boolean
}

/**
 * 回复权限询问（POST /api/session/:id/permission/:askId/resolve）。
 *
 * 前端收到 session.next.permission.asked SSE 事件后展示权限确认对话框，
 * 用户选择后调用此端点提交决策，唤醒后端阻塞的工具执行线程。
 */
export function resolvePermission(
  sessionId: string,
  askId: string,
  decision: PermissionDecision,
  remember: boolean
): Promise<PermissionResolveResponse> {
  return request<PermissionResolveResponse>(`/api/session/${sessionId}/permission/${askId}/resolve`, {
    method: 'POST',
    body: JSON.stringify({ decision, remember } satisfies PermissionResolveRequest)
  })
}

// ============ 权限询问 pending 拉取（双通道恢复） ============

/**
 * 拉取指定会话当前所有 pending 权限询问（GET /api/session/:id/permission）。
 *
 * 用于 SSE 重连/会话切换后恢复 UI 状态：live 事件 PermissionAsked 不持久化
 * （durable=false），用户刷新页面/切换会话/SSE 断线重连后通过此接口拉取当前 pending
 * 询问重建对话框。对齐 opencode forSession 模式（SSE 实时通知 + HTTP 状态查询双通道）。
 *
 * 返回类型复用 PermissionAskedData（字段与后端 PermissionAsked record 完全对齐）。
 */
export function listPendingPermissions(sessionId: string): Promise<PermissionAskedData[]> {
  return request<PermissionAskedData[]>(`/api/session/${sessionId}/permission`)
}

// ============ Turn 历史查询 ============

/**
 * 按 turn 聚合分页查询历史对话（GET /api/session/:id/turn?workspaceId=&before=&limit=）。
 *
 * 返回 TurnListResponse：turn 列表（按 lastSeq 升序）+ 下一页游标（null 表示已到最早）。
 * 前端首屏用此接口拉取历史 turn 初始化投影器，之后订阅 SSE 接收实时增量。
 *
 * @param id 会话 id
 * @param workspaceId 工作区 ID
 * @param before 游标 turnId（取此 turnId 之前的 turn），null 表示从最新开始
 * @param limit 单页最大 turn 数（默认 20，最大 50）
 */
export function listTurns(
  id: string,
  workspaceId: string,
  before?: string | null,
  limit = 20
): Promise<TurnListResponse> {
  const params = new URLSearchParams({ workspaceId, limit: String(limit) })
  if (before) params.set('before', before)
  return request<TurnListResponse>(`/api/session/${id}/turn?${params.toString()}`)
}

/**
 * 删除指定 turn（DELETE /api/session/:id/turn/:turnId?workspaceId=）。
 *
 * 仅删除该 turnId 对应的对话记录（用户消息 + 助手消息 + 工具调用），不回滚文件修改。
 * 删除后剩余事件的 version 重新连续编号，前端需重新拉 listTurns + 重新订阅 SSE。
 * 返回后端权威的剩余 turn 数，供前端判断会话是否已清空。
 *
 * @param id 会话 ID
 * @param turnId turn ID
 * @param workspaceId 工作区 ID
 */
export function deleteTurn(id: string, turnId: string, workspaceId: string): Promise<TurnMutationResponse> {
  const params = new URLSearchParams({ workspaceId })
  return request<TurnMutationResponse>(`/api/session/${id}/turn/${turnId}?${params.toString()}`, { method: 'DELETE' })
}

/**
 * 回退到指定 turn 之前（POST /api/session/:id/turn/:turnId/rollback?workspaceId=）。
 *
 * 时间倒流 + 文件回滚：删除该 turnId 及之后所有 turn 的事件行，并按 turnId 回滚这些 turn 修改的文件。
 * 前端需重新拉 listTurns + 重新订阅 SSE。返回后端权威的剩余 turn 数，供前端判断会话是否已清空。
 *
 * @param id 会话 ID
 * @param turnId turn ID
 * @param workspaceId 工作区 ID
 */
export function rollbackToTurn(id: string, turnId: string, workspaceId: string): Promise<TurnMutationResponse> {
  const params = new URLSearchParams({ workspaceId })
  return request<TurnMutationResponse>(`/api/session/${id}/turn/${turnId}/rollback?${params.toString()}`, { method: 'POST' })
}

// ============ durable 历史事件拉取（设计 X：与 workspace SSE 互补） ============

/**
 * 拉取指定 session 的 durable 历史事件（GET /api/session/:id/events?workspaceId=&after=）。
 *
 * 设计 X（纯 live 管道）：workspace SSE 只推 live 事件，durable 历史通过本 REST 端点按需拉取。
 * 前端切回 session 时调用本方法拉取 afterSeq 之后的 durable 事件，重建 turn/消息视图。
 * 客户端断线重连时传入最后看到的 seq 作为 after 游标。
 *
 * @param id 会话 ID
 * @param workspaceId 工作区 ID
 * @param afterSeq 游标 seq，null 表示从头读取，>0 表示跳过前 afterSeq 个 durable 事件
 * @returns durable 事件信封列表（按 version 升序）
 */
export function fetchSessionEvents(
  id: string,
  workspaceId: string,
  afterSeq?: number | null
): Promise<EventEnvelope[]> {
  const params = new URLSearchParams({ workspaceId })
  if (afterSeq != null && afterSeq > 0) {
    params.set('after', String(afterSeq))
  } else {
    // after=-1 视为从头读取（对齐 opencode 的 ?after=-1 语义）
    params.set('after', '-1')
  }
  return request<EventEnvelope[]>(`/api/session/${id}/events?${params.toString()}`)
}

// ============ 音频事件历史回放（独立音频事件流） ============

/**
 * 拉取指定 session 的音频事件历史（GET /api/session/:id/audio?workspaceId=&after=）。
 *
 * 音频事件（AudioStarted/AudioEnded/AudioFailed）持久化在独立的 <sessionId>.audio.jsonl，
 * 与主对话事件流解耦（见设计文档七）。前端重新打开会话时调用本方法重建每个 step 的音频播放器，
 * 回放完全基于音频事件流，不依赖主对话消息投影。
 *
 * @param id 会话 ID
 * @param workspaceId 工作区 ID
 * @param afterSeq 游标 seq，null 表示从头读取，>0 表示跳过前 afterSeq 个音频 durable 事件
 * @returns 音频事件信封列表（按 version 升序）
 */
export function fetchSessionAudioEvents(
  id: string,
  workspaceId: string,
  afterSeq?: number | null
): Promise<EventEnvelope[]> {
  const params = new URLSearchParams({ workspaceId })
  if (afterSeq != null && afterSeq > 0) {
    params.set('after', String(afterSeq))
  } else {
    params.set('after', '-1')
  }
  return request<EventEnvelope[]>(`/api/session/${id}/audio?${params.toString()}`)
}

/**
 * 构造历史音频文件字节的请求 URL（GET /api/session/:id/audio/file?workspaceId=&ref=）。
 *
 * 前端按 {@code AudioEnded.meta.audioRef} 拉取实际音频字节（AudioDelta 为 live 不落盘，
 * 回放只靠已持久化的音频文件）。audioRef 为相对该会话音频根目录（{@code <sessionDir>/tts-audio}）的相对路径，后端做路径穿越防护。
 *
 * @param id 会话 ID
 * @param workspaceId 工作区 ID
 * @param audioRef 音频文件相对路径（如 {turnId}/{stepId}/seg_1.mp3）
 * @returns 可直接 fetch 的完整 URL
 */
export function audioFileUrl(id: string, workspaceId: string, audioRef: string): string {
  const params = new URLSearchParams({ workspaceId, ref: audioRef })
  return resolveUrl(`/api/session/${id}/audio/file?${params.toString()}`)
}

/**
 * 拉取历史音频文件字节（用于历史回放解码播放）。
 *
 * 复用 resolveUrl/ApiError/超时配置，保持错误模型一致。返回 ArrayBuffer 供 Web Audio 解码。
 *
 * @param id 会话 ID
 * @param workspaceId 工作区 ID
 * @param audioRef 音频文件相对路径
 * @returns 音频文件原始字节
 */
export async function fetchAudioFileBytes(id: string, workspaceId: string, audioRef: string): Promise<ArrayBuffer> {
  const url = audioFileUrl(id, workspaceId, audioRef)
  const timeoutMs = readRequestTimeoutMs()
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)
  try {
    const resp = await fetch(url, { signal: controller.signal })
    if (!resp.ok) {
      let msg = `HTTP ${resp.status}`
      try {
        const text = await resp.text()
        if (text) msg = text
      } catch {
        // 忽略读取响应体失败
      }
      throw new ApiError(resp.status, msg)
    }
    return await resp.arrayBuffer()
  } catch (e) {
    if (e instanceof DOMException && e.name === 'AbortError') {
      throw new TimeoutError(timeoutMs)
    }
    throw e
  } finally {
    clearTimeout(timer)
  }
}
