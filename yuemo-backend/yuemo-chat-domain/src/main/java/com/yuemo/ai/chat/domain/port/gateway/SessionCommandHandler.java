package com.yuemo.ai.chat.domain.port.gateway;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * 会话命令处理器端口。
 * <p>
 * 承载 turn 之间的用户主动命令入口。当前支持手动压缩-- 用户点击按钮触发，由 application 层校验 session 非 busy 后调用
 * {@link ContextCompactor} 内核。
 * </p>
 */
public interface SessionCommandHandler {

	/**
	 * 手动触发上下文压缩。
	 * <p>
	 * 仅在 session 非 busy（无 turn 进行中）时允许。压缩结果以 {@code CompactionStarted}/
	 * {@code CompactionEnded} 事件形式持久化并推送。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param workspace 工作区聚合根（cwd 通过 workspace.cwd() 派生，用于加载 session 元信息和规则文件）
	 * @throws IllegalStateException 当 session 处于 busy 状态时
	 */
	void compact(SessionId sessionId, Workspace workspace);

}
