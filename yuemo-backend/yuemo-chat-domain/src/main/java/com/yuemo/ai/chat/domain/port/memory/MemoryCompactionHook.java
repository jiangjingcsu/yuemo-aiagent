package com.yuemo.ai.chat.domain.port.memory;

/**
 * 记忆压缩钩子端口 — 对话压缩后自动保存摘要为记忆。
 * <p>
 * 由 infrastructure 层实现，在 CompactionEngine 完成压缩后调用， 将压缩摘要保存为 SESSION_SUMMARY 类型记忆。
 * </p>
 */
public interface MemoryCompactionHook {

	/**
	 * 压缩完成后保存摘要。
	 * <p>
	 * 摘要为 SESSION_SUMMARY 类型（SESSION 作用域），作用域键为 sessionId，不绑定工作区，故不接收 workspaceId。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param summary 压缩摘要文本
	 * @param compactionId 压缩 ID
	 * @param turnId 轮次 ID
	 */
	void onCompacted(String sessionId, String summary, String compactionId, String turnId);

}
