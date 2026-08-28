package com.yuemo.ai.chat.domain.port.tts;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * TTS 合成上下文接口 -- 承载 {@code ProviderBackedTtsRequester} 写入音频文件所需的定位信息。
 * <p>
 * 通过 {@link com.yuemo.ai.chat.domain.model.session.TtsSegmentRequest#context()} 显式传递，
 * 不再依赖 ThreadLocal（异步线程边界会导致 InheritableThreadLocal 继承链断裂）。
 * </p>
 * <p>
 * 由 record 接口化为 sealed interface：文本模式（{@link SessionTtsSynthesisContext}）， 通过
 * {@code audioPathPrefix()} 抽象落盘路径、{@code aggregateId()} 抽象取消路由。
 * </p>
 * <p>
 * 音频文件已收敛到 session 独立目录（{@code <sessionDir>/tts-audio}），故额外暴露 {@code sessionId()} /
 * {@code parentSessionId()} 供 infra 层定位会话目录。
 * </p>
 */
public sealed interface TtsSynthesisContext permits SessionTtsSynthesisContext {

	/** 工作区 ID（用于 WorkspaceCwdResolver 反查 cwd 定位会话目录） */
	WorkspaceId workspaceId();

	/** 会话 ID（音频目录按 session 物理隔离） */
	SessionId sessionId();

	/** 父会话 ID（主 session 为 null，子 session 用于定位 subagents/ 子树） */
	SessionId parentSessionId();

	/** 音频存储目录前缀（相对会话 tts-audio 根目录的路径，如 "{turn}/{step}"） */
	String audioPathPrefix();

	/** 聚合根 ID 字符串（供 TtsRequester.cancelAllForAggregate 路由） */
	String aggregateId();

}