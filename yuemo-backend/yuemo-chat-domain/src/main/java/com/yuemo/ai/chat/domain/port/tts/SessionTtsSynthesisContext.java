package com.yuemo.ai.chat.domain.port.tts;

import java.util.Objects;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 文本模式 TTS 合成上下文（现役实现）。
 * <p>
 * 音频文件落盘于会话独立目录 {@code <sessionDir>/tts-audio} 下，{@code audioPathPrefix()} 返回
 * {@code "{turnId}/{stepId}"}（会话目录已按 session 物理隔离，无需再含 sessionId 前缀）， 即
 * {@code tts-audio/{turn}/{step}/seg_{n}.{format}}，与 session 目录结构一致。
 * </p>
 *
 * @param workspaceId 工作区 ID
 * @param sessionId 会话 ID（定位会话目录）
 * @param parentSessionId 父会话 ID（主 session 传 null，子 session 用于定位 subagents/ 子树）
 * @param turnId turn ID（音频目录结构第一层）
 * @param stepId step ID（音频目录结构第二层）
 */
public record SessionTtsSynthesisContext(WorkspaceId workspaceId, SessionId sessionId, SessionId parentSessionId,
		TurnId turnId, StepId stepId) implements TtsSynthesisContext {

	/** 紧凑构造器：所有非空字段校验（parentSessionId 允许为 null，主 session 无父侧）。 */
	public SessionTtsSynthesisContext {
		Objects.requireNonNull(workspaceId, "workspaceId 不能为空");
		Objects.requireNonNull(sessionId, "sessionId 不能为空");
		Objects.requireNonNull(turnId, "turnId 不能为空");
		Objects.requireNonNull(stepId, "stepId 不能为空");
	}

	@Override
	public String audioPathPrefix() {
		return turnId.value() + "/" + stepId.value();
	}

	@Override
	public String aggregateId() {
		return sessionId.value();
	}
}