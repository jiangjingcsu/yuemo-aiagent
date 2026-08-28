// 全局轻量 Toast + Dialog 桥：在 Pinia store / composable 等非组件上下文中弹 naive-ui 消息。
//
// naive-ui 的 useMessage()/useDialog() 依赖组件注入（需在 setup 内调用），而 session/tts store 在
// 组件外使用，无法消费 n-message-provider/n-dialog-provider。这里用 createDiscreteApi 创建独立实例，
// 供「单一播放限制」「沙箱不可用」等跨 store 场景弹友好提示，无需改造成组件。
//
// ponytail: createDiscreteApi 会自建一个挂载到 body 的独立 provider，主题不跟随全局
// NConfigProvider 的切换；Toast/Dialog 仅用于短暂提示，视觉差异可接受，换代时为少维护成本。

import { createDiscreteApi } from 'naive-ui'

const { message, dialog } = createDiscreteApi(['message', 'dialog'])

/** 警告提示（用于单一播放限制等友好提示） */
export function toastWarning(content: string): void {
  message.warning(content)
}

/**
 * 沙箱不可用弹框（模态对话框，阻止后续操作直到用户确认）。
 *
 * 用户开启了沙箱但 Docker 不可达时，admitPrompt 返回 409 + app_sandbox_unavailable，
 * 前端用本函数弹模态框提示用户启动 Docker 后重试，消息不发送到后端。
 */
export function showSandboxError(errorMsg: string): void {
  dialog.warning({
    title: '沙箱不可用',
    content: () => `${errorMsg}\n\n请启动 Docker Desktop 后重试。`,
    positiveText: '我知道了',
    maskClosable: false,
    closeOnEsc: false
  })
}