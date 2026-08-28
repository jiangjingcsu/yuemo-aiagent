// 沙箱状态 REST API（对应后端 SandboxController）
// - GET /api/sandbox/status 返回 { enabled, available, message?, checkedAt? }
import { request } from './client'
import type { SandboxStatus } from '@renderer/types/api'

/** 获取沙箱可用性状态（GET /api/sandbox/status） */
export async function getSandboxStatus(): Promise<SandboxStatus> {
  return await request<SandboxStatus>('/api/sandbox/status')
}