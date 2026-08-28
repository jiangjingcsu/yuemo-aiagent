package com.yuemo.ai.chat.domain.port.executor;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 子 Agent 执行结果。
 *
 * @param text 子 Agent 最终文本（流中最后一个 TextEnded.text）；失败时为错误信息
 * @param childSessionId 子 session ID，供父 session 持久化到 ToolSuccess.result.structured，
 * 前端历史回放时据此异步加载子 session turns 补齐 SubagentPart children
 */
public record SubagentResult(String text, SessionId childSessionId) {
}
